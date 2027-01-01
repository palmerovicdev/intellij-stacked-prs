package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullRequestFilterTest {
    private fun pr(number: Int, title: String, author: String, at: String?, label: String? = null, review: ReviewDecision? = null, mine: Boolean = false) = OpenPullRequest(
        number, title, "https://github.com/a/b/pull/$number", "feat/$number", "main", false, author, at,
        PrDetails(number, title, "https://github.com/a/b/pull/$number", PrState.OPEN, false, review, null, listOfNotNull(label?.let { PrLabel(it, "ff0000") }), "main"),
        waitsForMe = mine,
    )

    private val all = listOf(
        pr(1, "Cart", "ana", "2026-12-01T10:00:00Z", label = "bug"),
        pr(2, "Prices", "Bob", "2026-12-03T10:00:00Z", review = ReviewDecision.APPROVED),
        pr(3, "Search", "ana", null, mine = true),
        pr(4, "Login", "eva", "2026-12-02T10:00:00Z"),
    )
    private val assignees = mapOf(1 to listOf("Eva"), 2 to listOf("bob", "ana"))

    private fun PullRequestFilter.numbers() = of(all, assignees).map { it.number }

    @Test
    fun `without anything asked they are all there, as GitHub gave them`() {
        assertEquals(listOf(1, 2, 3, 4), PullRequestFilter().numbers())
        assertFalse(PullRequestFilter().narrows)
        assertFalse("the order leaves nothing out", PullRequestFilter(order = PullRequestFilter.Order.NEWEST).narrows)
        assertTrue(PullRequestFilter(text = "#1").narrows)
    }

    @Test
    fun `a text is looked for in the number, the title, the branches and the author`() {
        assertEquals(listOf(2), PullRequestFilter(text = "#2").numbers())
        assertEquals(listOf(2), PullRequestFilter(text = " prices ").numbers())
        assertEquals(listOf(4), PullRequestFilter(text = "feat/4").numbers())
        assertEquals(listOf(1, 3), PullRequestFilter(text = "ANA").numbers())
    }

    @Test
    fun `each filter leaves its own, and together they all count`() {
        assertEquals(listOf(2), PullRequestFilter(author = "bob").numbers())
        assertEquals(listOf(1), PullRequestFilter(label = "bug").numbers())
        assertEquals(listOf(1), PullRequestFilter(assignee = "eva").numbers())
        assertEquals(listOf(3, 4), PullRequestFilter(unassigned = true).numbers())
        assertEquals(listOf(2), PullRequestFilter(review = ReviewDecision.APPROVED).numbers())
        assertEquals(listOf(3), PullRequestFilter(waitsForMe = true).numbers())
        assertEquals(emptyList<Int>(), PullRequestFilter(author = "ana", review = ReviewDecision.APPROVED).numbers())
    }

    @Test
    fun `by date, the ones without it go last`() {
        assertEquals(listOf(2, 4, 1, 3), PullRequestFilter(order = PullRequestFilter.Order.NEWEST).numbers())
        assertEquals(listOf(1, 4, 2, 3), PullRequestFilter(order = PullRequestFilter.Order.OLDEST).numbers())
    }
}
