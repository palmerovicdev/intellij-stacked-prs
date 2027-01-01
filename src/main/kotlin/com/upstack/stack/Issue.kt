package com.upstack.stack

import com.upstack.UpstackBundle.message
import com.upstack.gh.CommentKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/** What a status means, whatever its name: each owner has its own list of them. */
enum class IssueCategory {
    BACKLOG, PLANNED, STARTED, COMPLETED, NOT_PLANNED, DUPLICATE, OTHER;

    companion object {
        internal fun of(key: String?): IssueCategory = entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: OTHER
    }
}

/** How an issue is. [reason]: GitHub's word for why it is closed. [status]: null where the server has none. */
data class IssueState(val open: Boolean, val reason: String?, val status: String?, private val statusCategory: IssueCategory?) {
    val category: IssueCategory get() = when {
        statusCategory != null && statusCategory != IssueCategory.OTHER -> statusCategory
        open -> IssueCategory.PLANNED
        reason == "NOT_PLANNED" -> IssueCategory.NOT_PLANNED
        reason == "DUPLICATE" -> IssueCategory.DUPLICATE
        else -> IssueCategory.COMPLETED
    }

    /** `In progress`; without statuses, `Open` or why it was closed. */
    val text: String get() = status ?: message(when {
        open -> "issue.open"
        category == IssueCategory.NOT_PLANNED -> "issue.closed.not.planned"
        category == IssueCategory.DUPLICATE -> "issue.closed.duplicate"
        else -> "issue.closed"
    })

    companion object {
        internal fun parse(node: JsonObject): IssueState {
            val status = node.obj("status")
            return IssueState(node.string("state") != "CLOSED", node.string("stateReason"), status?.string("name"),
                status?.let { IssueCategory.of(it.obj("category")?.string("key")) })
        }
    }
}

/** Another issue, as its line in this one says it. [repository]: `owner/name`, when it was asked. */
data class IssueLink(val number: Int, val title: String, val url: String, val repository: String?, val state: IssueState, val id: String = "",
    /** The open pull requests that close it, when they were asked. */
    val pulls: List<Int> = emptyList(),
) {
    /** `#12 The title`. */
    val named: String get() = "#$number $title"

    companion object {
        internal fun parse(node: JsonObject): IssueLink? = IssueLink(
            node.int("number") ?: return null, node.string("title") ?: return null, node.string("url") ?: return null,
            node.obj("repository")?.string("nameWithOwner"), IssueState.parse(node), node.string("id").orEmpty(),
            node.nodes("closedByPullRequestsReferences").filter { it.string("state") == "OPEN" }.mapNotNull { it.int("number") },
        )
    }
}

/** What a card of the list says. [children]: how many of its sub-issues are done, and all of them. */
data class IssueRow(
    val id: String, val number: Int, val title: String, val url: String, val state: IssueState, val author: String?,
    val createdAt: Instant?, val updatedAt: Instant?, val labels: List<PrLabel>, val assignees: List<String>, val milestone: PrLink?,
    val comments: Int, val pinned: Boolean, val type: PrLabel?, val children: Pair<Int, Int>, val blocked: Boolean,
    /** The pull requests that close it. */
    val pulls: List<OpenPullRequest>,
    /** The fields of its organization that it has, and what they say. */
    val parent: IssueLink? = null, val fields: Map<String, String> = emptyMap(),
) {
    companion object {
        internal fun parse(node: JsonObject): IssueRow? = IssueRow(
            node.string("id") ?: return null, node.int("number") ?: return null, node.string("title") ?: return null,
            node.string("url") ?: return null, IssueState.parse(node), node.login("author"),
            node.instant("createdAt"), node.instant("updatedAt"), node.nodes("labels").mapNotNull(::label),
            // An agent is only among the second ones.
            (node.nodes("assignees") + node.nodes("assignedActors")).mapNotNull { it.string("login") }.distinct(), node.obj("milestone")?.let(PullRequestOverview::link),
            node.obj("comments")?.int("totalCount") ?: 0, node.bool("isPinned") == true, node.obj("issueType")?.let(::label),
            node.obj("subIssuesSummary").let { (it?.int("completed") ?: 0) to (it?.int("total") ?: 0) },
            (node.obj("issueDependenciesSummary")?.int("blockedBy") ?: 0) > 0,
            node.nodes("closedByPullRequestsReferences").mapNotNull(::pull),
            node.obj("parent")?.let(IssueLink::parse), node.nodes("issueFieldValues").mapNotNull(::field).toMap(),
        )

        internal fun pull(node: JsonObject): OpenPullRequest? = OpenPullRequests.parseNode(node, OpenPullRequests.position(node))

        /** `Priority` and `High`. */
        private fun field(node: JsonObject): Pair<String, String>? {
            val name = node.obj("field")?.string("name") ?: return null
            val value = (node["text"] as? JsonPrimitive ?: node["number"] as? JsonPrimitive ?: node["date"] as? JsonPrimitive)?.content
                ?: (node["options"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("name") }?.joinToString()
            return value?.takeIf { it.isNotEmpty() && it != "null" }?.let { name to it }
        }

        internal fun label(node: JsonObject): PrLabel? = node.string("name")?.let { PrLabel(it, node.string("color").orEmpty()) }
    }
}

private fun JsonObject.login(key: String): String? = obj(key)?.string("login")

/** What whoever looks can change. The server says it of each thing, or only whether it can be written. */
data class IssueRights(
    val edit: Boolean, val close: Boolean, val reopen: Boolean, val labels: Boolean, val assign: Boolean, val milestone: Boolean,
    val status: Boolean, val type: Boolean, val fields: Boolean, val delete: Boolean,
) {
    companion object {
        internal fun parse(issue: JsonObject): IssueRights {
            fun can(what: String) = issue.bool("viewerCan$what")
            val edit = can("Update") == true
            return IssueRights(edit, can("Close") == true, can("Reopen") == true, can("Label") ?: edit, can("Assign") ?: edit, can("SetMilestone") ?: edit,
                can("SetStatus") == true, can("Type") == true, can("SetFields") == true, can("Delete") == true)
        }
    }
}

/** An issue with all its page has. */
data class Issue(
    val row: IssueRow, val viewer: String?, val body: String, val editor: String?, val editedAt: Instant?, val locked: Boolean,
    val reactions: List<Reaction>, val participants: List<String>, val participantCount: Int,
    val can: IssueRights,
    val parent: IssueLink?, val children: List<IssueLink>, val blockedBy: List<IssueLink>, val blocking: List<IssueLink>,
    val related: List<IssueLink>, val duplicateOf: IssueLink?,
    /** `SUBSCRIBED`, `UNSUBSCRIBED` or `IGNORED`; null where it is not known. */
    val subscription: String?,
    /** The comment that is over the others. */
    val pinnedComment: String?,
    val events: IssueEvents,
    /** The ones GitHub has tied to it, before there is a pull request. */
    val branches: List<String> = emptyList(),
    /** What agents propose and nobody answered yet. */
    val suggestions: List<Suggestion> = emptyList(),
) {
    val comments: List<PrComment> get() = events.all.mapNotNull { it.comment }

    companion object {
        /** null when [text] has no whole issue. gh prints what it got also when some field was refused. */
        fun parse(text: String): Issue? {
            val data = (parseJson(text) as? JsonObject)?.obj("data") ?: return null
            val issue = data.obj("repository")?.obj("issue") ?: return null
            fun links(key: String) = issue.nodes(key).mapNotNull(IssueLink::parse)
            val blockedBy = links("blockedBy")
            return Issue(
                // The one that is closed blocks no more.
                (IssueRow.parse(issue) ?: return null).copy(blocked = blockedBy.any { it.state.open }),
                data.login("viewer"), issue.string("body").orEmpty(), issue.login("editor"), issue.instant("lastEditedAt"),
                issue.bool("locked") == true, Reaction.parse(issue["reactionGroups"]),
                issue.nodes("participants").mapNotNull { it.string("login") }, issue.obj("participants")?.int("totalCount") ?: 0,
                IssueRights.parse(issue),
                issue.obj("parent")?.let(IssueLink::parse), links("subIssues"), blockedBy, links("blocking"),
                links("relatesTo"), issue.obj("duplicateOf")?.let(IssueLink::parse), issue.string("viewerSubscription"),
                issue.obj("pinnedIssueComment")?.obj("issueComment")?.string("id"),
                issue.obj("timelineItems")?.let(IssueEvents::parse) ?: return null,
                issue.nodes("linkedBranches").mapNotNull { it.obj("ref")?.string("name") },
                issue.objects("pendingSuggestions").mapNotNull(Suggestion::parse),
            )
        }
    }
}

/** Where the text of an event leads: `#12 The title`. */
data class EventLink(val text: String, val url: String)

/**
 * Something that happened in an issue. [text]: `closed this as completed`, after who did it. [main]: it is among the
 * comments; the others are only in *Activity*.
 */
data class IssueEvent(
    val id: String, val at: Instant?, val who: String?, val text: String, val main: Boolean,
    val label: PrLabel? = null, val link: EventLink? = null, val comment: PrComment? = null,
    /** The pull request that names it or is linked to it. */
    val pull: OpenPullRequest? = null,
)

/** The oldest first. [total]: also the ones that are not here; [before]: where those are. */
data class IssueEvents(val all: List<IssueEvent>, val total: Int, val before: String?) {
    /** These, with the ones that were read before them. One that is not here but is newer than the first was taken out. */
    fun after(earlier: IssueEvents): IssueEvents {
        val first = all.firstOrNull() ?: return this
        val known = all.mapTo(HashSet()) { it.id }
        return IssueEvents(earlier.all.filter { it.id !in known && (it.at ?: Instant.MIN) <= (first.at ?: Instant.MAX) } + all, total, earlier.before)
    }

    companion object {
        internal fun parse(connection: JsonObject): IssueEvents? {
            val info = connection.obj("pageInfo") ?: return null
            return IssueEvents(connection.nodesOf().mapNotNull(::event), connection.int("totalCount") ?: return null,
                info.string("startCursor").takeIf { info.bool("hasPreviousPage") == true })
        }

        /** What `data.repository.issue.timelineItems` of an answer has. */
        fun parse(text: String): IssueEvents? =
            (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository")?.obj("issue")?.obj("timelineItems")?.let(::parse)

        private fun link(node: JsonObject?): EventLink? {
            val title = node?.string("title") ?: return null
            return EventLink(listOfNotNull(node.int("number")?.let { "#$it" }, title).joinToString(" "), node.string("url") ?: return null)
        }

        private fun commit(node: JsonObject?): EventLink? =
            EventLink("${node?.string("abbreviatedOid") ?: return null} ${node.string("messageHeadline").orEmpty()}".trim(), node.string("url") ?: return null)

        /** null for what nobody needs to know: who is mentioned or subscribed, and what is not known here. */
        private fun event(node: JsonObject): IssueEvent? {
            val type = node.string("__typename")?.removeSuffix("Event") ?: return null
            if (type == "IssueComment") return PullRequestOverview.comment(node, CommentKind.COMMENT)?.let {
                IssueEvent(it.id, it.createdAt, it.author, "", main = true, comment = it)
            }
            val who = node.login("actor")
            fun named(of: String) = node.obj(of)?.string("name").orEmpty()
            fun event(text: String, main: Boolean = false, label: PrLabel? = null, link: EventLink? = null, pull: OpenPullRequest? = null) =
                IssueEvent(node.string("id").orEmpty(), node.instant("createdAt"), who, text, main, label, link, null, pull)
            val other = link(node.obj("other"))
            return when (type) {
                "Labeled" -> event(message("issue.event.labeled"), label = node.obj("label")?.let(IssueRow::label))
                "Unlabeled" -> event(message("issue.event.unlabeled"), label = node.obj("label")?.let(IssueRow::label))
                "Assigned", "Unassigned" -> {
                    val person = node.login("assignee").orEmpty()
                    val key = "issue.event.${type.lowercase()}"
                    event(if (person == who) message("$key.self") else message(key, person))
                }
                "Closed" -> {
                    val by = link(node.obj("closer")) ?: commit(node.obj("closer"))
                    event(message("issue.event.closed." + when {
                        by != null -> "by"
                        node.string("stateReason") == "NOT_PLANNED" -> "not.planned"
                        node.string("stateReason") == "DUPLICATE" -> "duplicate"
                        else -> "completed"
                    }), main = true, link = by)
                }
                "Reopened" -> event(message("issue.event.reopened"), main = true)
                "RenamedTitle" -> event(message("issue.event.renamed", node.string("previousTitle").orEmpty(), node.string("currentTitle").orEmpty()))
                "Milestoned" -> event(message("issue.event.milestone", node.string("milestoneTitle").orEmpty()))
                "Demilestoned" -> event(message("issue.event.milestone.out", node.string("milestoneTitle").orEmpty()))
                "CrossReferenced" -> {
                    val closes = node.bool("willCloseTarget") == true
                    event(message(if (closes) "issue.event.will.close" else "issue.event.mentioned"), closes, link = link(node.obj("source")), pull = node.obj("source")?.let(IssueRow::pull))
                }
                "Referenced" -> event(message("issue.event.commit"), link = commit(node.obj("commit")) ?: return null)
                "Connected" -> event(message("issue.event.linked"), main = true, link = link(node.obj("source")), pull = node.obj("source")?.let(IssueRow::pull))
                "Disconnected" -> event(message("issue.event.unlinked"), link = link(node.obj("source")))
                "MarkedAsDuplicate" -> event(message("issue.event.duplicate"), main = true, link = link(node.obj("canonical")))
                "UnmarkedAsDuplicate" -> event(message("issue.event.duplicate.not"))
                "SubIssueAdded" -> event(message("issue.event.child"), link = other)
                "SubIssueRemoved" -> event(message("issue.event.child.out"), link = other)
                "ParentIssueAdded" -> event(message("issue.event.parent"), link = other)
                "ParentIssueRemoved" -> event(message("issue.event.parent.out"), link = other)
                "BlockedByAdded" -> event(message("issue.event.blocked"), link = other)
                "BlockedByRemoved" -> event(message("issue.event.blocked.out"), link = other)
                "BlockingAdded" -> event(message("issue.event.blocking"), link = other)
                "BlockingRemoved" -> event(message("issue.event.blocking.out"), link = other)
                "IssueTypeAdded", "IssueTypeChanged" -> event(message("issue.event.type", named("issueType")))
                "IssueTypeRemoved" -> event(message("issue.event.type.out", named("issueType")))
                "IssueFieldAdded", "IssueFieldChanged" -> event(message("issue.event.field", named("issueField"), value(node, "value") ?: value(node, "newValue") ?: ""))
                "IssueFieldRemoved" -> event(message("issue.event.field.out", named("issueField")))
                "Locked" -> event(message("issue.event.locked"), main = true)
                "Unlocked" -> event(message("issue.event.unlocked"), main = true)
                "Pinned" -> event(message("issue.event.pinned"))
                "Unpinned" -> event(message("issue.event.unpinned"))
                "Transferred" -> event(message("issue.event.transferred", node.obj("fromRepository")?.string("nameWithOwner").orEmpty()), main = true)
                else -> null
            }
        }

        private fun value(node: JsonObject, key: String): String? = (node[key] as? JsonPrimitive)?.content?.takeIf { it != "null" }
    }
}

/** Which issues are listed: a search of GitHub with a name. What one writes is added to it. */
enum class IssueView(val words: String, val needsStatuses: Boolean = false) {
    OPEN("state:open"),
    ACTIVE("state:open (category:planned OR category:started)", needsStatuses = true),
    BACKLOG("state:open category:backlog", needsStatuses = true),
    ASSIGNED("state:open assignee:@me"),
    CREATED("state:open author:@me"),
    MENTIONS("state:open mentions:@me"),
    UNASSIGNED("state:open no:assignee"),
    NO_PULL("state:open -linked:pr"),
    RECENT("sort:updated-desc"),
    CLOSED("state:closed");

    companion object {
        fun base(repo: GitHubRepo): String = "repo:${repo.owner}/${repo.name} is:issue"

        /** What GitHub is asked for in [view], with the words [text]. */
        fun search(repo: GitHubRepo, view: IssueView, text: String): String {
            // Whoever writes a state wants that one, in any view.
            val states = IssueSearch.has(text, "state") || IssueSearch.has(text, "reason") || IssueSearch.words(text).any { it.lowercase() in setOf("is:open", "is:closed") }
            val own = (if (states) view.words.replace(Regex("state:(open|closed)"), "") else view.words)
                .let { if (IssueSearch.has(text, "sort")) IssueSearch.with(it, "sort", null) else it }
            val order = if (IssueSearch.has("$own $text", "sort")) "" else "sort:created-desc"
            return listOf(base(repo), own, IssueSearch.within(text), order).joinToString(" ").trim().replace(Regex("\\s+"), " ")
        }

        fun of(name: String?): IssueView? = entries.firstOrNull { it.name == name }
    }
}

/** As much of the list as was asked for. [found]: how many the search finds; [open], [closed]: in the whole repository. */
data class IssueList(val all: List<IssueRow>, val found: Int, val open: Int?, val closed: Int?, val next: String?, val pages: Int) {
    /** The page after this one. One opened meanwhile moves the others to the next page: nobody is twice. */
    fun plus(page: IssueList): IssueList {
        val known = all.mapTo(HashSet()) { it.id }
        return IssueList(all + page.all.filter { it.id !in known }, page.found, open, closed, page.next, pages + 1)
    }

    companion object {
        fun parse(text: String): IssueList? {
            val data = (parseJson(text) as? JsonObject)?.obj("data") ?: return null
            val search = data.obj("search") ?: return null
            val info = search.obj("pageInfo") ?: return null
            // One that cannot be read whole is left out: the rest is worth more than an error.
            return IssueList((search["nodes"] as? JsonArray ?: return null).filterIsInstance<JsonObject>().mapNotNull(IssueRow::parse), search.int("issueCount") ?: return null,
                data.obj("open")?.int("issueCount"), data.obj("closed")?.int("issueCount"),
                info.string("endCursor").takeIf { info.bool("hasNextPage") == true }, 1)
        }
    }
}
