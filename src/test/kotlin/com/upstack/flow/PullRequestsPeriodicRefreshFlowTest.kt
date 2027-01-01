package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhAnswers
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GitHubRepo
import com.upstack.ui.pr.PullRequestList
import com.upstack.ui.pr.PullRequestsPanel
import java.awt.Component
import java.awt.Container
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JButton

class PullRequestsPeriodicRefreshFlowTest : FlowTestCase() {
    private fun descendants(c: Component): List<Component> =
        listOf(c) + ((c as? Container)?.components?.flatMap(::descendants) ?: emptyList())

    private fun response(number: Int, title: String, cursor: String? = null) = """{"data":{"repository":{"pullRequests":{"nodes":[{"number":$number,"title":"$title","url":"https://github.com/acme/shop/pull/$number","headRefName":"feature","baseRefName":"main","isDraft":false,"labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}}}],"pageInfo":{"hasNextPage":${cursor != null},"endCursor":${cursor?.let { "\"$it\"" } ?: "null"}}}}}}"""

    fun `test periodic refresh keeps all loaded pages until complete and skips busy loads`() {
        val repo = GitHubRepo("github.com", "acme", "shop")
        val first = pullRequestsPage(repo)
        val second = pullRequestsPage(repo, after = "next")
        gh.respond(first, stdout = response(12, "Old 12", "next"), times = 1)
        val loadingMore = gh.respond(second, stdout = response(13, "Old 13"), hold = true, times = 1)
        gh.respond(first, stdout = response(12, "New 12", "next"))
        val refreshingMore = gh.respond(second, stdout = response(13, "New 13"), hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.periodicSecondMs = 30; it.periodicVisible = { true } } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val more = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("prs.load.more") } }
        try {
            onEdt { refresh.doClick() }
            waitUntil("first page") { onEdt { list.model.size == 1 && more.isEnabled } }
            onEdt { more.doClick() }
            waitUntil("second page started") { second in gh.calls() }
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            Thread.sleep(800)
            assertEquals(1, gh.calls().count { it == first })
            loadingMore.release()
            waitUntil("second page loaded") { onEdt { list.model.size == 2 } }
            onEdt { list.selectedIndex = 1 }
            waitUntil("periodic second page started") { gh.calls().count { it == second } >= 2 }
            onEdt {
                assertEquals(listOf("Old 12", "Old 13"), (0 until list.model.size).map { list.model.getElementAt(it).title })
                assertEquals(13, list.selectedValue?.number)
            }
            refreshingMore.release()
            waitUntil("both pages updated") { onEdt { list.model.size == 2 && list.model.getElementAt(1).title == "New 13" } }
            onEdt { assertEquals(13, list.selectedValue?.number) }
        } finally {
            UpstackSettings.getInstance().refreshIntervalSeconds = 0
            loadingMore.release()
            refreshingMore.release()
        }
    }

    fun `test periodic refresh is disabled when hidden or interval is zero`() {
        val first = pullRequestsPage(GitHubRepo("github.com", "acme", "shop"))
        gh.respond(first, stdout = response(12, "PR"))
        val visible = AtomicBoolean(false)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.periodicSecondMs = 30; it.periodicVisible = visible::get } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { refresh.doClick() }
            waitUntil("initial load") { onEdt { list.model.size == 1 } }
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            Thread.sleep(700)
            assertEquals(1, gh.calls().count { it == first })
            UpstackSettings.getInstance().refreshIntervalSeconds = 0
            visible.set(true)
            Thread.sleep(700)
            assertEquals(1, gh.calls().count { it == first })
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            waitUntil("visible periodic refresh") { gh.calls().count { it == first } >= 2 }
        } finally { UpstackSettings.getInstance().refreshIntervalSeconds = 0 }
    }

    fun `test failure in later periodic page retains all rows`() {
        val repo = GitHubRepo("github.com", "acme", "shop")
        val first = pullRequestsPage(repo)
        val second = pullRequestsPage(repo, after = "next")
        gh.respond(first, stdout = response(12, "Old 12", "next"), times = 1)
        gh.respond(second, stdout = response(13, "Old 13"), times = 1)
        gh.respond(first, stdout = response(12, "New 12", "next"))
        val failed = gh.respond(second, exit = 1, stderr = "Page denied", hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.periodicSecondMs = 30; it.periodicVisible = { true } } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val more = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("prs.load.more") } }
        try {
            onEdt { refresh.doClick() }
            waitUntil("first page") { onEdt { list.model.size == 1 && more.isEnabled } }
            onEdt { more.doClick() }
            waitUntil("second page") { onEdt { list.model.size == 2 } }
            onEdt { list.selectedIndex = 1 }
            UpstackSettings.getInstance().refreshIntervalSeconds = 10
            waitUntil("refresh second page") { gh.calls().count { it == second } >= 2 }
            UpstackSettings.getInstance().refreshIntervalSeconds = 0
            failed.release()
            waitUntil("error") { onEdt { descendants(panel).filterIsInstance<com.intellij.ui.components.JBLabel>().any { it.text.contains("Page denied") } } }
            onEdt {
                assertEquals(listOf("Old 12", "Old 13"), (0 until list.model.size).map { list.model.getElementAt(it).title })
                assertEquals(13, list.selectedValue?.number)
            }
        } finally { UpstackSettings.getInstance().refreshIntervalSeconds = 0; failed.release() }
    }

    fun `test coming back to the list asks nothing while it is recent, and then keeps its pages and selection`() {
        val repo = GitHubRepo("github.com", "acme", "shop")
        val first = pullRequestsPage(repo)
        val second = pullRequestsPage(repo, after = "next")
        gh.respond(first, stdout = response(12, "Old 12", "next"), times = 1)
        gh.respond(second, stdout = response(13, "Old 13"), times = 1)
        gh.respond(first, stdout = response(12, "New 12", "next"))
        gh.respond(second, stdout = response(13, "New 13"))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val more = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("prs.load.more") } }
        onEdt { panel.comeBack() }
        waitUntil("the first time it reads") { onEdt { list.model.size == 1 && more.isEnabled } }
        onEdt { more.doClick() }
        waitUntil("second page") { onEdt { list.model.size == 2 } }
        onEdt { list.selectedIndex = 1; panel.comeBack() }
        Thread.sleep(300)
        assertEquals("recent: as it was", 1, gh.calls().count { it == first })
        onEdt { panel.recentMs = 0; panel.comeBack() }
        waitUntil("both pages are read again") { onEdt { list.model.size == 2 && list.model.getElementAt(1).title == "New 13" } }
        assertEquals(13, onEdt { list.selectedValue?.number })
        val before = gh.calls().count { it == second }
        onEdt { panel.refresh() }
        waitUntil("Refresh reads both too") { gh.calls().count { it == second } == before + 1 && onEdt { more.isEnabled } }
        assertEquals(2, onEdt { list.model.size })
    }

    fun `test a project that opens shows the last list while it is read`() {
        val first = pullRequestsPage(GitHubRepo("github.com", "acme", "shop"))
        val disk = GhAnswers().also { it.folder = repoDir.resolve("answers") }
        fun open() = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.answersOnDisk = disk } }
        fun listOf(panel: PullRequestsPanel) = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        fun titles(list: PullRequestList) = onEdt { (0 until list.model.size).map { list.model.getElementAt(it).title } }
        gh.respond(first, stdout = response(12, "Old"), times = 1)
        val before = open()
        onEdt { before.comeBack() }
        waitUntil("the first list") { titles(listOf(before)) == listOf("Old") }
        waitUntil("it is on disk") { disk.last(first) != null }

        val held = gh.respond(first, stdout = response(12, "New"), hold = true)
        val after = open()
        try {
            onEdt { after.comeBack() }
            waitUntil("the last one is shown before GitHub answers") { titles(listOf(after)) == listOf("Old") }
            assertTrue(onEdt { descendants(after).filterIsInstance<com.intellij.ui.components.JBLabel>().any { it.text == message("prs.loading.kept") } })
        } finally { held.release() }
        waitUntil("and then the one of GitHub") { titles(listOf(after)) == listOf("New") }

        assertTrue(disk.size() > 0)
        java.nio.file.Files.list(disk.folder).use { it.toList() }.forEach { java.nio.file.Files.writeString(it, "{ broken") }
        val broken = open()
        onEdt { broken.comeBack() }
        waitUntil("one that cannot be read is ignored") { titles(listOf(broken)) == listOf("New") }
        assertTrue(disk.forgetAll())
        assertEquals(0, disk.size())
        assertNull(disk.last(first))
    }
}
