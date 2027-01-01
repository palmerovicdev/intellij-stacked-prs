package com.upstack.stack

import com.upstack.UpstackBundle.message
import kotlinx.serialization.json.JsonObject

/** What another issue is to one. */
enum class Relation {
    PARENT, CHILD,

    /** The other one has to be done first. */
    BLOCKED_BY, BLOCKING, RELATED;

    val key: String get() = name.lowercase().replace('_', '.')

    fun of(issue: Issue): List<IssueLink> = when (this) {
        PARENT -> listOfNotNull(issue.parent)
        CHILD -> issue.children
        BLOCKED_BY -> issue.blockedBy
        BLOCKING -> issue.blocking
        RELATED -> issue.related
    }

    /** [issue] as it is with [all] as this. */
    private fun with(issue: Issue, all: List<IssueLink>): Issue = when (this) {
        PARENT -> issue.copy(parent = all.lastOrNull())
        CHILD -> issue.copy(children = all, row = issue.row.copy(children = all.count { !it.state.open } to all.size))
        BLOCKED_BY -> issue.copy(blockedBy = all, row = issue.row.copy(blocked = all.any { it.state.open }))
        BLOCKING -> issue.copy(blocking = all)
        RELATED -> issue.copy(related = all)
    }

    /** [issue] as it is with [other], or without it. */
    fun change(issue: Issue, other: IssueLink, add: Boolean): Issue = with(issue, of(issue).filter { it.url != other.url } + if (add) listOf(other) else emptyList())

    /** [issue] with its sub-issues [child] and [other] in each other's place. */
    fun swap(issue: Issue, child: IssueLink, other: IssueLink): Issue =
        with(issue, of(issue).map { if (it.url == child.url) other else if (it.url == other.url) child else it })
}

object IssueRelations {
    /** GitHub takes these for each parent. */
    const val MOST: Int = 100

    /** What each of the [count] issues asked is part of, the nearest first. null: one of them is missing. */
    fun chains(text: String, count: Int): List<List<IssueLink>>? {
        val data = (parseJson(text) as? JsonObject)?.obj("data") ?: return null
        return List(count) { at ->
            val issue = data.obj("r$at")?.obj("issue") ?: return null
            generateSequence(issue.obj("parent")) { it.obj("parent") }.mapNotNull(IssueLink::parse).toList()
        }
    }

    /** Why [other] cannot be [relation] to [issue], known before GitHub refuses it. [own], [others]: what each one is part of. */
    fun problem(issue: Issue, relation: Relation, other: IssueLink, own: List<IssueLink>, others: List<IssueLink>): String? {
        val (number, that) = other.number.toString() to other.url
        fun List<IssueLink>.has(url: String) = any { it.url == url }
        fun circle(inner: Int, outer: Int) = message("issue.relate.circle", inner.toString(), outer.toString())
        return when {
            that == issue.row.url -> message("issue.relate.itself")
            relation.of(issue).has(that) -> message("issue.relate.already", number)
            relation == Relation.PARENT && others.has(issue.row.url) -> circle(other.number, issue.row.number)
            relation == Relation.CHILD && own.has(that) -> circle(issue.row.number, other.number)
            relation == Relation.CHILD && issue.children.size >= MOST -> message("issue.relate.most", MOST)
            relation == Relation.BLOCKED_BY && issue.blocking.has(that) || relation == Relation.BLOCKING && issue.blockedBy.has(that) -> message("issue.relate.both", number)
            else -> null
        }
    }
}
