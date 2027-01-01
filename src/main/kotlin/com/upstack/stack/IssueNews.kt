package com.upstack.stack

import java.time.Instant
import kotlinx.serialization.json.JsonObject

/** An issue that whoever is logged in opened, has, was named in or commented, as it is now. [blockers]: the addresses of the open ones it waits for. */
data class WatchedIssue(val link: IssueLink, val happened: List<Happened>, val blockers: List<String>) {
    enum class Kind { COMMENTED, MENTIONED, ASSIGNED, CLOSED, BLOCKER_REMOVED }

    /** [own]: by whoever is logged in. */
    data class Happened(val at: Instant, val who: String, val own: Boolean, val what: Kind)

    companion object {
        /** null: it is not an answer to [com.upstack.gh.IssueCommands.watched]. */
        fun parse(text: String): List<WatchedIssue>? {
            val data = (parseJson(text) as? JsonObject)?.obj("data") ?: return null
            val me = data.obj("viewer")?.string("login") ?: return null
            if (data.obj("search") == null) return null
            return data.nodes("search").mapNotNull { parse(it, me) }
        }

        private fun parse(node: JsonObject, me: String): WatchedIssue? {
            val comments = node.nodes("comments").mapNotNull { one ->
                // What a robot says is not an answer.
                if (one.obj("author")?.string("__typename") == "Bot") return@mapNotNull null
                val text = one.string("bodyText").orEmpty()
                Happened(one.instant("createdAt") ?: return@mapNotNull null, one.obj("author")?.string("login") ?: NOBODY, one.bool("viewerDidAuthor") == true,
                    if (names(text, me)) Kind.MENTIONED else Kind.COMMENTED)
            }
            val events = node.nodes("timelineItems").mapNotNull { one ->
                val what = when (one.string("__typename")) {
                    "AssignedEvent" -> if (one.obj("assignee")?.string("login") == me) Kind.ASSIGNED else null
                    "ClosedEvent" -> Kind.CLOSED
                    "BlockedByRemovedEvent" -> Kind.BLOCKER_REMOVED
                    else -> null
                } ?: return@mapNotNull null
                val who = one.obj("actor")?.string("login") ?: NOBODY
                Happened(one.instant("createdAt") ?: return@mapNotNull null, who, who == me, what)
            }
            return WatchedIssue(IssueLink.parse(node) ?: return null, (comments + events).sortedBy { it.at },
                node.nodes("blockedBy").filter { it.string("state") == "OPEN" }.mapNotNull { it.string("url") })
        }

        private const val NOBODY = "ghost"

        /** Whether [text] names [me], and not somebody whose name starts the same. */
        internal fun names(text: String, me: String): Boolean = Regex("(?<![A-Za-z0-9-])@${Regex.escape(me)}(?![A-Za-z0-9-])", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }
}

/** What is new in an issue. [who]: those who did it. */
data class IssueNews(val issue: IssueLink, val what: What, val who: List<String>) {
    enum class What { ASSIGNED, MENTIONED, ANSWERED, CLOSED, UNBLOCKED }
}

/** What is known of the issues of one repository since the project is open. */
class IssueWatch {
    private val known = HashMap<String, WatchedIssue>()
    private var started: Instant? = null

    /** What is in [all] that was not there the last time, and was done by others. The first time there is no news. */
    fun look(all: List<WatchedIssue>, now: Instant): List<IssueNews> {
        val isFirst = started == null
        val start = started ?: now.also { started = it }
        // What whoever is logged in closed does not unblock others as news.
        val closed = all.filter { one -> !one.link.state.open && one.happened.lastOrNull { it.what == WatchedIssue.Kind.CLOSED }?.own == true }.map { it.link.url }.toSet()
        val told = all.flatMap { one ->
            val before = known[one.link.url]
            // One that was not among them: what was there when they did something in it, they saw.
            val since = maxOf(start, (if (before != null) before.happened.lastOrNull()?.at else one.happened.lastOrNull { it.own }?.at) ?: start)
            news(one, since) + listOfNotNull(if (before != null && isFree(one, before, since, closed)) IssueNews(one.link, IssueNews.What.UNBLOCKED, emptyList()) else null)
        }
        all.forEach { known[it.link.url] = it }
        return if (isFirst) emptyList() else told
    }

    private fun isFree(one: WatchedIssue, before: WatchedIssue, since: Instant, closed: Set<String>): Boolean {
        if (!one.link.state.open || one.blockers.isNotEmpty() || before.blockers.isEmpty()) return false
        val removed = one.happened.lastOrNull { it.what == WatchedIssue.Kind.BLOCKER_REMOVED }
        return !(removed != null && removed.own && removed.at > since) && !closed.containsAll(before.blockers)
    }

    private fun news(one: WatchedIssue, since: Instant): List<IssueNews> {
        fun who(what: WatchedIssue.Kind) = one.happened.filter { it.at > since && !it.own && it.what == what }.map { it.who }.distinct()
        val mentioned = who(WatchedIssue.Kind.MENTIONED)
        return listOf(
            IssueNews.What.ASSIGNED to who(WatchedIssue.Kind.ASSIGNED).takeLast(1), IssueNews.What.MENTIONED to mentioned,
            IssueNews.What.ANSWERED to who(WatchedIssue.Kind.COMMENTED) - mentioned.toSet(),
            IssueNews.What.CLOSED to if (one.link.state.open) emptyList() else who(WatchedIssue.Kind.CLOSED).takeLast(1),
        ).filter { it.second.isNotEmpty() }.map { (what, who) -> IssueNews(one.link, what, who) }
    }
}
