package com.upstack.stack

import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PullRequestStackTest {
    private val repo = GitHubRepo("github.com", "acme", "shop")

    private fun node(number: Int, extra: String = "") = """{$extra"number":$number,"title":"PR $number",
        "url":"https://github.com/acme/shop/pull/$number","state":"OPEN","headRefName":"feat/$number","baseRefName":"main","isDraft":false,
        "labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}}}"""

    private fun page(vararg nodes: String) =
        """{"data":{"repository":{"pullRequests":{"nodes":[${nodes.joinToString(",")}],"pageInfo":{"hasNextPage":false}}}}}"""

    private fun stack(stack: String) = """{"data":{"repository":{"pullRequest":{"stack":$stack}}}}"""

    @Test
    fun `the list reads where each pull request is in its stack`() = runBlocking {
        val text = page(node(12, """"stack":{"number":40,"size":4},"stackEntry":{"position":2},"""), node(13, """"stack":null,"stackEntry":null,"""), node(14))
        val read = OpenPullRequestReader.read(repo, page = PullRequestPage()) { GhResult(emptyList(), 0, text, "") } as OpenPullRequestRead.Success
        assertEquals(listOf(StackPosition(40, 4, 2), null, null), read.pullRequests.map { it.stack })
    }

    @Test
    fun `a GitHub without stacks still lists its pull requests`() = runBlocking {
        val calls = mutableListOf<List<String>>()
        val read = OpenPullRequestReader.read(repo, page = PullRequestPage()) { args ->
            calls += args
            if (calls.size == 1) GhResult(emptyList(), 1, "", "gh: Field 'stack' doesn't exist on type 'PullRequest'") else GhResult(emptyList(), 0, page(node(12)), "")
        }
        assertEquals(listOf(12), (read as OpenPullRequestRead.Success).pullRequests.map { it.number })
        val states = setOf(PullRequestState.OPEN)
        assertEquals(listOf(true, false).map { GhCommands.pullRequestsPage(repo, states, null, 20, it) }, calls)
        assertTrue(calls[0].last().contains("stackEntry"))
        assertTrue(!calls[1].last().contains("stack"))
    }

    @Test
    fun `any other failure is not asked again`() = runBlocking {
        var calls = 0
        val read = OpenPullRequestReader.read(repo, page = PullRequestPage()) { calls++; GhResult(emptyList(), 1, "", "Access denied") }
        assertEquals(OpenPullRequestRead.Failure("Access denied"), read)
        assertEquals(1, calls)
    }

    @Test
    fun `the layers come from the base up without the ones GitHub hides`() {
        val read = PullRequestStackReader.parse(
            stack("""{"number":40,"size":3,"baseRefName":"develop","entries":{"nodes":[
                {"position":3,"pullRequest":${node(14)}},{"position":2,"pullRequest":null},{"position":1,"pullRequest":${node(12)}}]}}"""),
        )
        val stack = requireNotNull(read?.stack)
        assertEquals("develop", stack.base)
        assertEquals(listOf(12, 14), stack.layers.map { it.number })
        assertEquals(StackPosition(40, 3, 3), stack.layers.last().stack)
        assertEquals(14, stack.neighbor(12, 1)?.number)
        assertEquals(12, stack.neighbor(14, -1)?.number)
        assertNull(stack.neighbor(14, 1))
        assertNull(stack.neighbor(12, -1))
        assertNull(stack.neighbor(99, 1))
    }

    @Test
    fun `no stack is not an error and an incomplete answer is`() {
        assertEquals(PullRequestStackRead.Success(null), PullRequestStackReader.parse(stack("null")))
        for (bad in listOf("", "[]", "{}", stack("{}"), stack("""{"number":1,"size":1,"baseRefName":"main"}"""))) {
            assertNull(bad, PullRequestStackReader.parse(bad))
        }
    }
}
