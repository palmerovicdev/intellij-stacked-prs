package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.upstack.UpstackBundle.message
import com.upstack.settings.UpstackProjectSettings
import com.upstack.stack.GitHubRepo
import com.upstack.ui.pr.PullRequestList
import com.upstack.ui.pr.PullRequestsPanel
import java.awt.Component
import java.awt.Container
import javax.swing.JButton

class PullRequestsRefreshFlowTest : FlowTestCase() {
    private val origin = GitHubRepo("github.com", "acme", "shop")
    private val upstream = GitHubRepo("github.com", "acme-upstream", "shop")

    private fun response(number: Int) = """[{"data":{"repository":{"pullRequests":{"nodes":[
        {"number":$number,"title":"PR $number","url":"https://github.com/acme/shop/pull/$number",
         "headRefName":"feature","baseRefName":"main","isDraft":false,"labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false,"endCursor":null}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}}}
        ],"pageInfo":{"hasNextPage":false}}}}}]"""

    private fun descendants(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::descendants) ?: emptyList())

    fun `test refresh keeps rows and selection while loading and on failure`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12), times = 1)
        val held = gh.respond(args, exit = 1, stderr = "Access denied", hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { button.doClick() }
            waitUntil("initial PR loaded") { onEdt { list.model.size == 1 } }
            onEdt { list.selectedIndex = 0; button.doClick() }
            waitUntil("refresh starts") { gh.calls().count { it == args } >= 2 }
            assertEquals(12, onEdt { list.model.getElementAt(0).number })
            assertEquals(12, onEdt { list.selectedValue?.number })
            held.release()
            waitUntil("refresh error shown") { onEdt { descendants(panel).filterIsInstance<com.intellij.ui.components.JBLabel>().any { it.text.contains("Access denied") } } }
            assertEquals(12, onEdt { list.model.getElementAt(0).number })
        } finally { held.release() }
    }

    fun `test the ones that wait for my review are one filter, which stays and can be cleared`() {
        val one = response(12).replace("\"isDraft\":false,", "\"isDraft\":false,\"viewerLatestReviewRequest\":{\"id\":\"RR_1\"},")
        gh.respond(pullRequestsPage(origin), stdout = one, times = 1)
        gh.respond(pullRequestsPage(origin), stdout = response(13))
        fun open() = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.refresh() } }
        fun list(panel: PullRequestsPanel) = descendants(panel).filterIsInstance<PullRequestList>().single()
        fun review(panel: PullRequestsPanel) = descendants(panel).filterIsInstance<com.upstack.ui.kit.FilterChip<*>>()[5]
        try {
            val panel = open()
            waitUntil("it is read") { onEdt { list(panel).model.size } == 1 }
            onEdt { review(panel).selectedIndex = (0 until review(panel).itemCount).first { review(panel).getItemAt(it).toString() == message("prs.review.mine") } }
            assertEquals(1, onEdt { list(panel).model.size })
            awaitQuiet()
            val again = open()
            waitUntil("nobody asks for this one") { onEdt { list(again).emptyText.text } == message("prs.search.empty") }
            assertEquals(message("prs.review.mine"), onEdt { review(again).selectedItem.toString() })
            onEdt { again.clearFilters() }
            assertEquals(1, onEdt { list(again).model.size })
            awaitQuiet()
        } finally {
            val kept = com.intellij.ide.util.PropertiesComponent.getInstance(project)
            listOf("status", "sort", "review").forEach { kept.unsetValue("upstack.prs.$it") }
        }
    }

    fun `test a list that cannot be read says it where the rows go`() {
        gh.respond(pullRequestsPage(origin), exit = 1, stderr = "Access denied")
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it); it.refresh() } }
        waitUntil("it says so") { onEdt { descendants(panel).filterIsInstance<PullRequestList>().single().emptyText.text }.contains("Access denied") }
        awaitQuiet()
    }

    fun `test a pull request changed while the list is hidden is read again when it is back`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12), times = 1)
        gh.respond(args, stdout = response(13))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        onEdt { panel.refresh() }
        waitUntil("initial PR loaded") { onEdt { list.model.size == 1 } }
        awaitQuiet()
        onEdt { panel.comeBack() }
        assertEquals("it is recent", 1, gh.calls().count { it == args })
        com.upstack.stack.PullRequestChanges.tell(project, "https://github.com/acme/shop/pull/12")
        onEdt { panel.comeBack() }
        waitUntil("the new one is there") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 13 } }
        awaitQuiet()
    }

    fun `test changing remote clears previous rows while new remote loads`() {
        val oldArgs = pullRequestsPage(origin)
        val newArgs = pullRequestsPage(upstream)
        gh.respond(oldArgs, stdout = response(12))
        val held = gh.respond(newArgs, stdout = response(13), hold = true)
        val settings = UpstackProjectSettings.getInstance(project)
        val previous = settings.remote
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { settings.remote = "origin"; button.doClick() }
            waitUntil("initial PR loaded") { onEdt { list.model.size == 1 } }
            onEdt { settings.remote = "upstream"; button.doClick() }
            waitUntil("new remote starts") { newArgs in gh.calls() }
            assertEquals(0, onEdt { list.model.size })
            held.release()
            waitUntil("new remote PR loaded") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 13 } }
        } finally { held.release(); onEdt { settings.remote = previous } }
    }

    fun `test overlapping refresh ignores a cancelled older response`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12), times = 1)
        val older = gh.respond(args, stdout = response(13), hold = true, times = 1)
        gh.respond(args, stdout = response(14))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { button.doClick() }
            waitUntil("initial row") { onEdt { list.model.size == 1 } }
            onEdt { button.doClick() }
            waitUntil("older call started") { gh.calls().count { it == args } >= 2 }
            onEdt { button.doClick() }
            waitUntil("newer row") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 14 } }
            older.release()
            Thread.sleep(500)
            assertEquals(14, onEdt { list.model.getElementAt(0).number })
        } finally { older.release() }
    }

    fun `test disposal cancels outstanding load without replacing retained row`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12), times = 1)
        val held = gh.respond(args, stdout = response(13), hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { button.doClick() }
            waitUntil("initial row") { onEdt { list.model.size == 1 } }
            onEdt { button.doClick() }
            waitUntil("refresh started") { gh.calls().count { it == args } >= 2 }
            onEdt { Disposer.dispose(panel) }
            held.release()
            Thread.sleep(500)
            assertEquals(12, onEdt { list.model.getElementAt(0).number })
        } finally { held.release() }
    }

    fun `test invalid and ssh alias remotes clear retained rows`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        onEdt { button.doClick() }
        waitUntil("initial row") { onEdt { list.model.size == 1 } }
        git("remote", "remove", "upstream")
        git("remote", "set-url", "origin", "git@github-personal:acme/shop.git")
        repository.update()
        onEdt { button.doClick() }
        assertEquals(0, onEdt { list.model.size })
        git("remote", "set-url", "origin", "git@github.com:acme/shop.git")
        repository.update()
        onEdt { button.doClick() }
        waitUntil("reloaded row") { onEdt { list.model.size == 1 } }
        git("remote", "remove", "origin")
        repository.update()
        onEdt { button.doClick() }
        assertEquals(0, onEdt { list.model.size })
    }

    fun `test switching local root clears rows even for same GitHub remote`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12), times = 1)
        val held = gh.respond(args, stdout = response(13), hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        try {
            onEdt { button.doClick() }
            waitUntil("initial row") { onEdt { list.model.size == 1 } }
            val secondDir = repoDir.resolve("second")
            git("clone", repoDir.toString(), secondDir.toString())
            git("-C", secondDir.toString(), "remote", "set-url", "origin", "git@github.com:acme/shop.git")
            val secondRoot = requireNotNull(com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(secondDir))
            com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, secondRoot)
            com.intellij.openapi.vcs.ProjectLevelVcsManager.getInstance(project).directoryMappings = listOf(
                com.intellij.openapi.vcs.VcsDirectoryMapping(repository.root.path, "Git"),
                com.intellij.openapi.vcs.VcsDirectoryMapping(secondRoot.path, "Git"),
            )
            val manager = git4idea.repo.GitRepositoryManager.getInstance(project)
            waitUntil("second root registered") { manager.getRepositoryForRoot(secondRoot) != null }
            val second = requireNotNull(manager.getRepositoryForRoot(secondRoot))
            onEdt { service.selectRepository(second); button.doClick() }
            waitUntil("second call started") { gh.calls().count { it == args } >= 2 }
            assertEquals(0, onEdt { list.model.size })
            held.release()
            waitUntil("second root row loaded") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 13 } }
        } finally { held.release() }
    }

    fun `test with one repository there is nothing to choose, and without GitHub the list says it`() {
        gh.respond(pullRequestsPage(origin), stdout = response(12))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        onEdt { panel.refresh() }
        waitUntil("the row") { onEdt { list.model.size == 1 } }
        assertFalse("one repository: no chip", onEdt { chips(panel).last().isVisible })
        git("remote", "set-url", "origin", repoDir.toString())
        git("remote", "set-url", "upstream", repoDir.toString())
        repository.update()
        onEdt { panel.refresh() }
        waitUntil({ "it says why: ${onEdt { list.emptyText.text }}" }) { onEdt { list.model.size == 0 && list.emptyText.text == message("prs.no.remote") } }
        awaitQuiet()
    }

    fun `test successful refresh keeps selection only while PR remains open`() {
        val args = pullRequestsPage(origin)
        gh.respond(args, stdout = response(12), times = 2)
        gh.respond(args, stdout = response(13))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        onEdt { button.doClick() }
        waitUntil("initial row") { onEdt { list.model.size == 1 } }
        onEdt { list.selectedIndex = 0; button.doClick() }
        waitUntil("second response complete") { onEdt { descendants(panel).filterIsInstance<com.intellij.ui.components.JBLabel>().any { it.text == message("prs.count", 1) } } }
        assertEquals(12, onEdt { list.selectedValue?.number })
        onEdt { button.doClick() }
        waitUntil("replacement row loaded") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 13 } }
        assertNull(onEdt { list.selectedValue })
    }
}
