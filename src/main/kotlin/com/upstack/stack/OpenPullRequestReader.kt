package com.upstack.stack

import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

sealed interface OpenPullRequestRead {
    /** [nextCursor] is only set for a cursor-paged read that has more pull requests after this page. */
    data class Success(
        val pullRequests: List<OpenPullRequest>, val assignees: Map<Int, List<String>>, val nextCursor: String? = null,
    ) : OpenPullRequestRead
    data class Failure(val message: String, val invalid: Boolean = false) : OpenPullRequestRead
}

/** Asks for one page of pull requests instead of all of them; [after] is the cursor a previous page returned. */
data class PullRequestPage(val after: String? = null, val size: Int = 20)

/** Reads every PR, label and assignee before exposing a complete list to the UI (or one page of it when [PullRequestPage] is given). */
object OpenPullRequestReader {
    suspend fun read(
        repo: GitHubRepo, states: Set<PullRequestState> = setOf(PullRequestState.OPEN), page: PullRequestPage? = null,
        run: suspend (List<String>) -> GhResult,
    ): OpenPullRequestRead {
        var result = run(if (page == null) GhCommands.openPullRequests(repo, states) else GhCommands.pullRequestsPage(repo, states, page.after, page.size))
        if (page != null && !result.ok && NO_STACKS.containsMatchIn(result.errorText)) {
            result = run(GhCommands.pullRequestsPage(repo, states, page.after, page.size, stacks = false))
        }
        if (!result.ok) return OpenPullRequestRead.Failure(result.errorText)
        // Without --paginate/--slurp gh prints the single response object; the parsers expect the slurped array.
        val text = if (page == null || result.stdout.trimStart().startsWith("[")) result.stdout else "[${result.stdout.trim()}]"
        val parsed = if (page == null) OpenPullRequests.parse(text)?.let { OpenPullRequests.Page(it, null) } else OpenPullRequests.parsePage(text)
        val prs = parsed?.pullRequests
            ?: return OpenPullRequestRead.Failure("Invalid or incomplete pull request response", invalid = true)
        val states = initialStates(text)
            ?: return OpenPullRequestRead.Failure("Invalid or incomplete pull request metadata", invalid = true)
        if (states.size != prs.size || prs.map { it.number }.toSet().size != prs.size) {
            return OpenPullRequestRead.Failure("Invalid or incomplete pull request metadata", invalid = true)
        }
        val completed = mutableListOf<OpenPullRequest>()
        val allAssignees = mutableMapOf<Int, List<String>>()
        for ((pr, state) in prs.zip(states)) {
            var complete = pr
            if (state.labelsMore) {
                val labels = run(GhCommands.pullRequestLabels(repo, pr.number))
                if (!labels.ok) return OpenPullRequestRead.Failure(labels.errorText)
                val allLabels = parseLabelPages(labels.stdout, pr.number)
                    ?: return OpenPullRequestRead.Failure("Invalid or incomplete pull request labels", invalid = true)
                val details = pr.details ?: return OpenPullRequestRead.Failure("Invalid pull request details", invalid = true)
                complete = pr.copy(details = details.copy(labels = allLabels))
            }
            val assigned = if (state.assigneesMore) {
                val response = run(GhCommands.pullRequestAssignees(repo, pr.number))
                if (!response.ok) return OpenPullRequestRead.Failure(response.errorText)
                parseAssigneePages(response.stdout, pr.number)
                    ?: return OpenPullRequestRead.Failure("Invalid or incomplete pull request assignees", invalid = true)
            } else state.assignees
            allAssignees[pr.number] = assigned
            completed += complete
        }
        return OpenPullRequestRead.Success(completed, allAssignees, parsed.nextCursor)
    }

    /** [read] is whole or a failure; [count]: the pages that were read before it. */
    data class Pages(val read: OpenPullRequestRead, val count: Int)

    /** Up to [count] pages of [size] from [after] (null: the first one), one after another. [run] knows the page that asks, from 0. */
    suspend fun pages(
        repo: GitHubRepo, states: Set<PullRequestState>, after: String?, size: Int, count: Int, run: suspend (Int, List<String>) -> GhResult,
    ): Pages {
        // One that is opened meanwhile moves the pages: what is already there is skipped.
        val all = LinkedHashMap<Int, OpenPullRequest>()
        val assignees = HashMap<Int, List<String>>()
        val cursors = HashSet<String>()
        var cursor = after
        var done = 0
        do {
            val page = when (val read = read(repo, states, PullRequestPage(cursor, size)) { run(done, it) }) {
                is OpenPullRequestRead.Failure -> return Pages(read, done)
                is OpenPullRequestRead.Success -> read
            }
            page.pullRequests.forEach { all.putIfAbsent(it.number, it) }
            assignees += page.assignees
            done++
            cursor = page.nextCursor
            if (cursor != null && !cursors.add(cursor)) return Pages(OpenPullRequestRead.Failure("Repeated pull request page cursor", invalid = true), done)
        } while (cursor != null && done < count)
        return Pages(OpenPullRequestRead.Success(all.values.toList(), assignees, cursor), done)
    }

    /** What a GitHub without stacked pull requests answers to the fields of [StackPosition]. */
    private val NO_STACKS = Regex("Field '(stack|stackEntry)' doesn't exist on type 'PullRequest'")

    private data class InitialState(val labelsMore: Boolean, val assignees: List<String>, val assigneesMore: Boolean)

    private fun initialStates(text: String): List<InitialState>? {
        val pages = graphQlPages(text) ?: return null
        val states = mutableListOf<InitialState>()
        for (page in pages) {
            val nodes = page.obj("data")?.obj("repository")?.obj("pullRequests")?.get("nodes") as? JsonArray ?: return null
            for (node in nodes) {
                val connection = (node as? JsonObject)?.obj("labels") ?: return null
                labels(connection) ?: return null
                val info = connection.obj("labelPageInfo") ?: return null
                val hasNext = info.bool("hasNextPage") ?: return null
                if (hasNext && info.string("endCursor").isNullOrBlank()) return null
                val assigned = node.obj("assignees") ?: return null
                val users = assignees(assigned) ?: return null
                val userInfo = assigned.obj("assigneePageInfo") ?: return null
                val usersMore = userInfo.bool("hasNextPage") ?: return null
                if (usersMore && userInfo.string("endCursor").isNullOrBlank()) return null
                states += InitialState(hasNext, users, usersMore)
            }
        }
        return states
    }

    /** What the connection [key] of pull request [number] has in all its pages; null when one is missing or repeated. */
    private fun <T> parsePages(text: String, number: Int, key: String, read: (JsonObject) -> List<T>?, name: (T) -> String): List<T>? {
        val pages = graphQlPages(text) ?: return null
        val names = mutableSetOf<String>()
        return pages.flatMapIndexed { index, page ->
            val pr = page.pullRequest?.takeIf { it.int("number") == number } ?: return null
            val connection = pr.obj(key)?.takeIf { it.isPage(index, pages.lastIndex) } ?: return null
            if (index < pages.lastIndex && connection.obj("pageInfo")?.string("endCursor").isNullOrBlank()) return null
            val items = read(connection) ?: return null
            if (items.any { !names.add(name(it).lowercase()) }) return null
            items
        }
    }

    private fun parseAssigneePages(text: String, number: Int): List<String>? = parsePages(text, number, "assignees", ::assignees) { it }

    private fun parseLabelPages(text: String, number: Int): List<PrLabel>? = parsePages(text, number, "labels", ::labels) { it.name }

    private fun assignees(connection: JsonObject): List<String>? = named(connection, { it.string("login") }) { _, login -> login }

    private fun labels(connection: JsonObject): List<PrLabel>? =
        named(connection, { it.string("name") }) { node, name -> node.string("color")?.let { PrLabel(name, it) } }

    /** null when a node has no name, or one that is already there. */
    private fun <T> named(connection: JsonObject, nameOf: (JsonObject) -> String?, item: (JsonObject, String) -> T?): List<T>? {
        val names = mutableSetOf<String>()
        return (connection["nodes"] as? JsonArray ?: return null).map { element ->
            val node = element as? JsonObject ?: return null
            val name = nameOf(node)?.takeIf(String::isNotBlank) ?: return null
            if (!names.add(name.lowercase())) return null
            item(node, name) ?: return null
        }
    }
}
