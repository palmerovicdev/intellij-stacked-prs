package com.upstack.stack

import java.time.DateTimeException
import java.time.Instant

/** What the list of pull requests is narrowed to, among the ones that are loaded: GitHub is asked nothing. */
data class PullRequestFilter(
    val text: String = "", val author: String? = null, val label: String? = null,
    val assignee: String? = null, val unassigned: Boolean = false,
    val review: ReviewDecision? = null, val waitsForMe: Boolean = false, val order: Order = Order.DEFAULT,
) {
    enum class Order { DEFAULT, NEWEST, OLDEST }

    private val words = text.trim().removePrefix("#")

    /** It leaves something out; the order does not. */
    val narrows: Boolean
        get() = words.isNotEmpty() || author != null || label != null || assignee != null || unassigned || review != null || waitsForMe

    /** The ones of [all] that it lets through, in its order. [assignees]: who has each one, by its number. */
    fun of(all: List<OpenPullRequest>, assignees: Map<Int, List<String>>): List<OpenPullRequest> {
        val left = all.filter { pr ->
            val people = assignees[pr.number].orEmpty()
            (author == null || pr.author.equals(author, ignoreCase = true)) &&
                (label == null || pr.details?.hasLabel(label) == true) &&
                (!waitsForMe || pr.waitsForMe) && (review == null || pr.details?.review == review) &&
                (!unassigned || people.isEmpty()) && (assignee == null || people.any { it.equals(assignee, ignoreCase = true) }) &&
                (words.isEmpty() || listOf(pr.number.toString(), pr.title, pr.head, pr.base, pr.author.orEmpty()).any { it.contains(words, ignoreCase = true) })
        }
        return when (order) {
            Order.DEFAULT -> left
            Order.NEWEST -> left.sortedWith(compareBy(nullsLast(reverseOrder<Instant>()), ::createdAt))
            Order.OLDEST -> left.sortedWith(compareBy(nullsLast(naturalOrder<Instant>()), ::createdAt))
        }
    }

    private fun createdAt(pr: OpenPullRequest): Instant? = try { pr.createdAt?.let(Instant::parse) } catch (_: DateTimeException) { null }
}
