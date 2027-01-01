package com.upstack.stack

import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import com.upstack.gh.IssueCommands
import kotlinx.serialization.json.JsonObject

/** What was read, or what gh said instead. */
sealed interface IssueRead<out T> {
    data class Success<T>(val value: T) : IssueRead<T>
    data class Failure(val message: String) : IssueRead<Nothing>
}

/** Whether the server knows statuses, types and sub-issues: once it says no, it is not asked for them again. */
class Extended {
    @Volatile
    var on: Boolean = true
}

/** Reads the issues of [repo]. Nothing of it writes. */
class IssueReader(private val repo: GitHubRepo, private val extended: Extended, private val run: suspend (List<String>) -> GhResult) {

    /**
     * gh fails, with a part of the answer, when the question names something that cannot be read: [parse] says whether what
     * there is will do.
     */
    private suspend fun <T : Any> ask(command: (extended: Boolean) -> List<String>, parse: (String) -> T?): IssueRead<T> {
        val all = extended.on
        var result = run(command(all))
        var read = parse(result.stdout)
        if (all && read == null && !result.ok && REFUSED.containsMatchIn(result.errorText)) {
            extended.on = false
            result = run(command(false))
            read = parse(result.stdout)
        }
        return read?.let { IssueRead.Success(it) } ?: IssueRead.Failure(if (result.ok) "Invalid issue response" else result.problem)
    }

    suspend fun issue(number: Int): IssueRead<Issue> = ask({ IssueCommands.issue(repo, number, it) }, Issue::parse)

    /** What happened before the cursor [before]. */
    suspend fun earlier(number: Int, before: String): IssueRead<IssueEvents> =
        ask({ IssueCommands.earlier(repo, number, before, it) }, IssueEvents::parse)

    /** What has happened in the issues of whoever is logged in. */
    suspend fun watched(): IssueRead<List<WatchedIssue>> = ask({ IssueCommands.watched(repo, it) }, WatchedIssue::parse)

    /** What each of [of] is part of, the nearest first. */
    suspend fun chains(of: List<Reference>): IssueRead<List<List<IssueLink>>> = ask({ IssueCommands.chains(repo.host, of) }) { IssueRelations.chains(it, of.size) }

    /** Two equal ones mean that nothing changed. null when there is no answer. */
    suspend fun pulse(number: Int): String? = (ask({ IssueCommands.pulse(repo, number, it) }) { text ->
        (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository")?.obj("issue")?.toString()
    } as? IssueRead.Success)?.value

    /** What one page of the list is asked with. */
    fun pageArgs(view: IssueView, text: String, after: String?, size: Int, all: Boolean = extended.on): List<String> = IssueView.base(repo).let { base ->
        IssueCommands.page(repo, IssueView.search(repo, view, text), "$base state:open", "$base state:closed", after, size, all)
    }

    /** [pages] pages of the list, from the first one or, with [before], only the one after it. */
    suspend fun list(view: IssueView, text: String, size: Int, pages: Int = 1, before: IssueList? = null): IssueRead<IssueList> {
        var list = before
        do {
            val after = list?.next
            when (val page = ask({ pageArgs(view, text, after, size, it) }, IssueList::parse)) {
                is IssueRead.Failure -> return page
                is IssueRead.Success -> list = list?.plus(page.value) ?: page.value
            }
        } while (before == null && list.pages < pages && list.next != null)
        return IssueRead.Success(list)
    }

    /** The values the filter [name] has in the repository; none for the ones that are the same everywhere. `field.` has the names of its fields. */
    suspend fun choices(name: String): IssueRead<List<FilterValue>> = when (name) {
        "label" -> read(GhCommands.repoLabels(repo)) { text -> StackJson.parseRepoLabels(text).map { FilterValue(it.name, it.description, it.color) } }
        "milestone" -> read(GhCommands.openMilestones(repo)) { RepositoryNames.parse(it, "milestones", "title")?.map(::FilterValue) }
        in IssueSearch.PEOPLE -> read(GhCommands.assignableUsers(repo)) { RepositoryNames.parse(it, "assignableUsers", "login")?.map(::FilterValue) }
        "team" -> read(IssueCommands.teams(repo)) { text -> repository(text)?.let { it.obj("owner")?.nodes("teams").orEmpty().mapNotNull(::team) } }
        "project" -> read(IssueCommands.projects(repo)) { text -> repository(text)?.nodes("projectsV2")?.mapNotNull(::project) }
        "type" -> offered { all -> all.types.map { it.name } }
        "status" -> offered { all -> all.statuses.map { it.name } }
        IssueSearch.FIELD -> offered { all -> all.fields.map { it.name } }
        else -> if (!name.startsWith(IssueSearch.FIELD)) IssueRead.Success(emptyList()) else offered { all ->
            all.fields.firstOrNull { it.name.equals(name.removePrefix(IssueSearch.FIELD), ignoreCase = true) }?.options.orEmpty().map { it.name }
        }
    }

    private fun repository(text: String): JsonObject? = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository")
    private fun team(node: JsonObject): FilterValue? = node.string("combinedSlug")?.let { FilterValue(it, node.string("name").orEmpty()) }
    private fun project(node: JsonObject): FilterValue? =
        node.obj("owner")?.string("login")?.let { FilterValue("$it/${node.int("number") ?: return null}", node.string("title").orEmpty()) }

    /** What [args] answers, as [parse] understands it. */
    suspend fun <T : Any> one(args: List<String>, parse: (String) -> T?): IssueRead<T> = ask({ args }, parse)

    /** What the repository offers for its issues. */
    suspend fun setup(): IssueRead<IssueSetup> = ask({ IssueCommands.setup(repo, it) }, IssueSetup::parse)

    private suspend fun offered(names: (IssueSetup) -> List<String>): IssueRead<List<FilterValue>> = when (val read = setup()) {
        is IssueRead.Failure -> read
        is IssueRead.Success -> IssueRead.Success(names(read.value).map(::FilterValue))
    }

    private suspend fun read(args: List<String>, parse: (String) -> List<FilterValue>?): IssueRead<List<FilterValue>> {
        val result = run(args)
        return (if (result.ok) parse(result.stdout) else null)?.let { IssueRead.Success(it) } ?: IssueRead.Failure(result.problem)
    }

    /** What each of [asked] is. null when GitHub did not answer. */
    suspend fun names(asked: List<Reference>): Map<Reference, Named>? {
        val names = HashMap<Reference, Named>()
        for (some in asked.distinct().chunked(AT_ONCE)) {
            val read = ask({ IssueCommands.references(repo.host, some, it) }) { (parseJson(it) as? JsonObject)?.obj("data") }
            val data = (read as? IssueRead.Success)?.value ?: return null
            some.forEachIndexed { at, one -> names[one] = data.obj("r$at")?.obj("issueOrPullRequest")?.let(Named::parse) ?: Named.Unreadable }
        }
        return names
    }

    private companion object {
        const val AT_ONCE = 50
        val REFUSED = Regex("doesn't exist on type|doesn't accept argument|isn't a defined|No such type|invalid value|required scopes", RegexOption.IGNORE_CASE)
    }
}
