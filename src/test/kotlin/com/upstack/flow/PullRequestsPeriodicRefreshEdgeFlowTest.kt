package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.upstack.UpstackBundle.message
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GhCall
import com.upstack.stack.GitHubRepo
import com.upstack.stack.Operation
import com.upstack.stack.PullRequestState
import com.upstack.ui.pr.PullRequestList
import com.upstack.ui.pr.PullRequestsPanel
import java.awt.Component
import java.awt.Container
import javax.swing.JButton

class PullRequestsPeriodicRefreshEdgeFlowTest : FlowTestCase() {
    private fun descendants(c: Component): List<Component> =
        listOf(c) + ((c as? Container)?.components?.flatMap(::descendants) ?: emptyList())

    private fun response(number: Int, title: String, cursor: String? = null) = """{"data":{"repository":{"pullRequests":{"nodes":[{"number":$number,"title":"$title","url":"https://github.com/acme/shop/pull/$number","headRefName":"feature","baseRefName":"main","isDraft":false,"labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}}}],"pageInfo":{"hasNextPage":${cursor != null},"endCursor":${cursor?.let { "\"$it\"" } ?: "null"}}}}}}"""

    fun `test active write blocks polling and disposing stops future polls`() {
        val first = pullRequestsPage(GitHubRepo("github.com", "acme", "shop"))
        gh.respond(first, stdout = response(12, "PR"))
        val writeArgs = listOf("pr", "edit", "12", "--title", "Changed")
        val write = gh.respond(writeArgs, hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.periodicSecondMs = 30; it.periodicVisible = { true } } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { refresh.doClick() }
            waitUntil("initial") { onEdt { list.model.size == 1 } }
            service.execute(Operation("Test title edit", listOf(GhCall(writeArgs))))
            waitUntil("write active") { service.running.value != null && writeArgs in gh.calls() }
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            Thread.sleep(750)
            assertEquals(1, gh.calls().count { it == first })
            write.release()
            waitUntil("write done") { service.running.value == null }
            waitUntil("poll resumes") { gh.calls().count { it == first } >= 2 }
            onEdt { Disposer.dispose(panel) }
            val count = gh.calls().count { it == first }
            Thread.sleep(750)
            assertEquals(count, gh.calls().count { it == first })
        } finally { UpstackSettings.getInstance().refreshIntervalSeconds = 0; write.release() }
    }

    fun `test status change cancels held multi page poll without stale publication`() {
        val repo = GitHubRepo("github.com", "acme", "shop")
        val first = pullRequestsPage(repo)
        val second = pullRequestsPage(repo, after = "next")
        gh.respond(first, stdout = response(12, "Old12", "next"), times = 1)
        gh.respond(second, stdout = response(13, "Old13"), times = 1)
        gh.respond(first, stdout = response(12, "New12", "next"))
        val held = gh.respond(second, stdout = response(13, "New13"), hold = true)
        val closed = pullRequestsPage(repo, setOf(PullRequestState.CLOSED))
        gh.respond(closed, stdout = response(20, "Closed20"))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.periodicSecondMs = 30; it.periodicVisible = { true } } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val more = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("prs.load.more") } }
        try {
            onEdt { refresh.doClick() }
            waitUntil("first") { onEdt { list.model.size == 1 && more.isEnabled } }
            onEdt { more.doClick() }
            waitUntil("second") { onEdt { list.model.size == 2 } }
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            waitUntil("poll second") { gh.calls().count { it == second } == 2 }
            UpstackSettings.getInstance().refreshIntervalSeconds = 0
            onEdt { chips(panel)[0].selectedIndex = 1 }
            waitUntil("closed loaded") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 20 } }
            held.release()
            Thread.sleep(500)
            onEdt { assertEquals(1, list.model.size); assertEquals(20, list.model.getElementAt(0).number) }
            assertTrue(gh.writes().isEmpty())
        } finally { UpstackSettings.getInstance().refreshIntervalSeconds = 0; held.release() }
    }

    fun `test repeated cursor rejects whole poll and preserves old selection`() {
        val repo = GitHubRepo("github.com", "acme", "shop")
        val first = pullRequestsPage(repo)
        val second = pullRequestsPage(repo, after = "next")
        gh.respond(first, stdout = response(12, "Old12", "next"), times = 1)
        gh.respond(second, stdout = response(13, "Old13"), times = 1)
        gh.respond(first, stdout = response(12, "New12", "next"))
        val held = gh.respond(second, stdout = response(13, "New13", "next"), hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.periodicSecondMs = 30; it.periodicVisible = { true } } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val more = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("prs.load.more") } }
        try {
            onEdt { refresh.doClick() }
            waitUntil("first") { onEdt { list.model.size == 1 && more.isEnabled } }
            onEdt { more.doClick() }
            waitUntil("second") { onEdt { list.model.size == 2 } }
            onEdt { list.selectedIndex = 1 }
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            waitUntil("poll second") { gh.calls().count { it == second } == 2 }
            UpstackSettings.getInstance().refreshIntervalSeconds = 0
            held.release()
            waitUntil("invalid shown") { onEdt { descendants(panel).filterIsInstance<com.intellij.ui.components.JBLabel>().any { it.text == message("prs.invalid") } } }
            onEdt { assertEquals(listOf("Old12", "Old13"), (0 until list.model.size).map { list.model.getElementAt(it).title }); assertEquals(13, list.selectedValue?.number) }
            assertEquals(2, gh.calls().count { it == second })
        } finally { UpstackSettings.getInstance().refreshIntervalSeconds = 0; held.release() }
    }
}
