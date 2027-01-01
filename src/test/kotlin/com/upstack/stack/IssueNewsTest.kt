package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** What others do in the issues of whoever is logged in, told once. */
class IssueNewsTest {
    private val watch = IssueWatch()

    private fun comment(at: String, who: String, text: String, kind: String = "User") =
        """{"viewerDidAuthor":${who == "me"},"createdAt":"2026-12-30T$at:00Z","bodyText":"$text","author":{"__typename":"$kind","login":"$who"}}"""
    private fun event(at: String, who: String, kind: String) =
        """{"__typename":"$kind","createdAt":"2026-12-30T$at:00Z","actor":{"login":"$who"},"assignee":{"login":"me"}}"""
    private fun issue(number: Int, state: String = "OPEN", blockers: List<Int> = emptyList(), comments: List<String> = emptyList(), events: List<String> = emptyList()) =
        """{"id":"I_$number","number":$number,"title":"Title $number","url":"https://github.com/acme/app/issues/$number","state":"$state",
           "blockedBy":{"nodes":[${blockers.joinToString(",") { """{"url":"https://github.com/acme/app/issues/$it","state":"OPEN"}""" }}]},
           "comments":{"nodes":[${comments.joinToString(",")}]},"timelineItems":{"nodes":[${events.joinToString(",")}]}}"""
    private fun told(vararg all: String): List<String> = watch.look(
        WatchedIssue.parse("""{"data":{"viewer":{"login":"me"},"search":{"nodes":[${all.joinToString(",")}]}}}""")!!, Instant.parse("2026-12-30T10:00:00Z"),
    ).map { "#${it.issue.number} ${it.what} ${it.who.joinToString(",")}".trim() }

    @Test
    fun `each thing is told once, and not what oneself did`() {
        val old = comment("08:00", "ana", "Old")
        val start = arrayOf(issue(1, blockers = listOf(2), comments = listOf(old)), issue(2))
        assertEquals(emptyList<String>(), told(*start))
        assertEquals(emptyList<String>(), told(*start))
        val comments = listOf(old, comment("10:01", "me", "Mine"), comment("10:02", "ana", "Yes"), comment("10:03", "ana", "And more"),
            comment("10:04", "bob", "What does @me say?"), comment("10:04", "ci", "Built", "Bot"))
        val now = arrayOf(issue(1, blockers = listOf(2), comments = comments, events = listOf(event("10:05", "eve", "AssignedEvent"))),
            issue(2, "CLOSED", events = listOf(event("10:05", "eve", "ClosedEvent"))))
        assertEquals(listOf("#1 ASSIGNED eve", "#1 MENTIONED bob", "#1 ANSWERED ana", "#2 CLOSED eve"), told(*now))
        assertEquals(emptyList<String>(), told(*now))
        assertEquals(listOf("#1 UNBLOCKED"), told(issue(1, comments = comments)))
    }

    @Test
    fun `what oneself closed unblocks without a word`() {
        told(issue(1, blockers = listOf(2)))
        assertEquals(emptyList<String>(), told(issue(1), issue(2, "CLOSED", events = listOf(event("10:05", "me", "ClosedEvent")))))
    }

    @Test
    fun `a new one tells what is after the start, and after one's own words`() {
        told()
        assertEquals(listOf("#3 ANSWERED ana"), told(issue(3, comments = listOf(comment("08:00", "ana", "Old"), comment("10:02", "ana", "New")))))
        assertEquals(emptyList<String>(), told(issue(4, comments = listOf(comment("10:06", "ana", "Read"), comment("10:07", "me", "Mine")))))
    }

    @Test
    fun `a name that starts the same is somebody else, and another answer is none`() {
        assertTrue(WatchedIssue.names("see @Me.", "me") && WatchedIssue.names("(@me)", "me"))
        assertFalse(WatchedIssue.names("@me-too and a@me", "me"))
        assertNull(WatchedIssue.parse("""{"data":{"viewer":{"login":"me"},"search":null}}"""))
        assertNull(WatchedIssue.parse("no"))
    }
}
