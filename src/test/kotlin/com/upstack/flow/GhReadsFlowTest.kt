package com.upstack.flow

import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking

/** The reads of the screens: how many at once, and equal ones only once. */
class GhReadsFlowTest : FlowTestCase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reads get() = GhReads.getInstance(project)

    override fun tearDown() {
        try { scope.cancel() } finally { super.tearDown() }
    }

    private fun read(vararg args: String): Deferred<GhResult> = scope.async { reads.read(repoDir, args.toList()) }
    private fun started(prefix: String) = gh.calls().count { it.firstOrNull() == prefix }

    fun `test two equal reads at the same time are one`() {
        val held = gh.respond(listOf("api", "same"), stdout = "once", hold = true)
        val both = listOf(read("api", "same"), read("api", "same"))
        waitUntil("it starts") { started("api") == 1 }
        Thread.sleep(200)
        held.release()
        assertEquals(listOf("once", "once"), runBlocking { both.map { it.await().stdout } })
        assertEquals(1, started("api"))
        runBlocking { read("api", "same").await() }
        assertEquals("a later one asks again", 2, started("api"))
    }

    fun `test there are never more than four at once`() {
        val held = (1..6).map { gh.respond(listOf("api", "$it"), stdout = "$it", hold = true) }
        val all = (1..6).map { read("api", "$it") }
        waitUntil("four start") { started("api") == GhReads.MOST }
        Thread.sleep(300)
        assertEquals(GhReads.MOST, started("api"))
        held.forEach { it.release() }
        assertEquals((1..6).map { "$it" }, runBlocking { all.map { it.await().stdout } })
    }

    fun `test a read after a write does not take the answer of one from before`() {
        val held = gh.respond(listOf("api", "pr"), stdout = "before", hold = true, times = 1)
        gh.respond(listOf("api", "pr"), stdout = "after")
        val before = read("api", "pr")
        waitUntil("the first one starts") { started("api") == 1 }
        reads.written()
        assertEquals("after", runBlocking { read("api", "pr").await().stdout })
        held.release()
        assertEquals("before", runBlocking { before.await().stdout })
    }

    fun `test what hardly changes serves for a while, but not a failure nor after its time`() {
        fun kept() = runBlocking { reads.readKept(repoDir, listOf("api", "labels")) }
        gh.respond(listOf("api", "labels"), exit = 1, stderr = "no", times = 1)
        gh.respond(listOf("api", "labels"), stdout = "bug")
        assertFalse(kept().ok)
        assertEquals("bug", kept().stdout)
        assertEquals("bug", kept().stdout)
        assertEquals(2, started("api"))
        reads.forgetKept()
        kept()
        assertEquals("a label was made from here", 3, started("api"))
        reads.keptMs = 0
        try { kept() } finally { reads.keptMs = 300_000 }
        assertEquals(4, started("api"))
    }

    fun `test changing a label or a milestone forgets what was kept of them`() {
        val repo = com.upstack.stack.GitHubRepo("github.com", "acme", "shop")
        val memory = com.upstack.stack.IssueMemory.getInstance(project)
        for (write in listOf(com.upstack.gh.RepositoryCommands.openMilestone(repo, 1, false), com.upstack.gh.RepositoryCommands.deleteLabel(repo, "bug"))) {
            val args = listOf("api", write.first())
            gh.respond(args, stdout = "old", times = 1)
            gh.respond(args, stdout = "new")
            gh.respond(write, stdout = "{}")
            assertEquals("old", runBlocking { reads.readKept(repoDir, args).stdout })
            assertEquals("old", runBlocking { reads.readKept(repoDir, args).stdout })
            memory.keepChoices(repo, "milestone", emptyList())
            val done = java.util.concurrent.CountDownLatch(1)
            com.upstack.actions.PrFlows.writeOnGitHub(project, com.upstack.stack.Subject("", 1, repo), "Change", write, changes = false, waits = true) { done.countDown() }
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("new", runBlocking { reads.readKept(repoDir, args).stdout })
            assertNull(memory.choices(repo, "milestone"))
        }
    }

    fun `test one that nobody waits for is stopped, and one that takes too long says so`() {
        gh.respond(listOf("api", "slow"), stdout = "late", hold = true)
        val waiting = listOf(read("api", "slow"), read("api", "slow"))
        waitUntil("it starts") { started("api") == 1 }
        waiting.forEach { it.cancel(null) }
        // Until they are gone the next one would join them, with their limit.
        runBlocking { waiting.joinAll() }
        reads.limitMs = 300
        try {
            val result = runBlocking { read("api", "slow").await() }
            assertFalse(result.ok)
            assertTrue(result.errorText, result.errorText.contains("did not answer"))
            assertEquals("the stopped one was not shared", 2, started("api"))
        } finally { reads.limitMs = 60_000 }
    }
}
