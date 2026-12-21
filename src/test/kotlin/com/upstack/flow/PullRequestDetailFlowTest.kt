package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.upstack.actions.PrTarget
import com.upstack.gh.GhCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.StackPosition
import com.upstack.ui.PullRequestDetailPanel
import com.upstack.ui.StackToolWindow
import com.upstack.UpstackBundle.message
import java.awt.Component
import java.awt.Container
import javax.swing.JButton

class PullRequestDetailFlowTest : FlowTestCase() {
    private fun descendants(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::descendants) ?: emptyList())
    fun `test detail loads the selected PR files and keeps unplaced review conversations`() {
        val github = GitHubRepo("github.com", "acme", "shop")
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val mergeBase = "c".repeat(40)
        val pr = OpenPullRequest(12, "API changes", Samples.URL_B, "feature/api", "main", false)
        gh.respond(GhCommands.prRevisions(pr.url), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"src/api.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[
          {"id":"T1","path":"src/api.kt","line":null,"originalLine":2,"diffSide":"RIGHT","isOutdated":true,"isResolved":false,
           "comments":{"totalCount":1,"nodes":[{"id":"C1","body":"Old discussion","url":"https://github.com/acme/shop/pull/12#discussion_r1","author":{"login":"alice"}}]}}
        ],"pageInfo":{"hasNextPage":false}}}}}}]""")
        val panel = onEdt {
            PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr) {})).also {
                Disposer.register(testRootDisposable, it)
            }
        }
        waitUntil("detail loads files") { onEdt { panel.filePaths == listOf("src/api.kt") } }
        assertEquals("API changes", onEdt { panel.titleText })
        assertEquals("main ← feature/api", onEdt { panel.branchesText })
        assertTrue(onEdt { panel.conversationsText.contains("Old discussion") })
        assertTrue(onEdt { panel.conversationsText.contains("alice") })
        assertTrue(gh.calls().contains(GhCommands.prFiles(github, 12)))
        assertFalse(gh.calls().any { it.take(2) == listOf("stack", "merge") })
    }

    fun `test failed detail read can retry the same selected PR`() {
        val pr = OpenPullRequest(12, "API changes", Samples.URL_B, "feature/api", "main", false)
        val github = GitHubRepo("github.com", "acme", "shop")
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val mergeBase = "c".repeat(40)
        gh.respond(GhCommands.prRevisions(pr.url), exit = 1, stderr = "Access denied", times = 1)
        gh.respond(GhCommands.prRevisions(pr.url), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":0}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = "[[]]")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        val panel = onEdt {
            PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr) {})).also {
                Disposer.register(testRootDisposable, it)
            }
        }
        waitUntil("error is shown") { onEdt { panel.statusText.contains("Access denied") } }
        onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("checks.refresh") }.doClick() }
        waitUntil("retry loads empty PR") { onEdt { panel.statusText == message("review.changes.no.files") } }
        assertTrue(gh.calls().count { it == GhCommands.prRevisions(pr.url) } >= 3)
    }
    fun `test cancelling detail read cannot publish after disposal`() {
        val pr = OpenPullRequest(12, "API changes", Samples.URL_B, "feature/api", "main", false)
        val held = gh.respond(GhCommands.prRevisions(pr.url), stdout = "{}", hold = true)
        val panel = onEdt { PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr) {})) }
        waitUntil("detail starts read") { gh.calls().contains(GhCommands.prRevisions(pr.url)) }
        onEdt { Disposer.dispose(panel) }
        held.release()
        Thread.sleep(300)
        assertEquals(emptyList<String>(), onEdt { panel.filePaths })
        assertEquals(message("review.changes.loading"), onEdt { panel.statusText })
    }

    fun `test refresh cancels older detail and new result wins`() {
        val pr = OpenPullRequest(12, "API changes", Samples.URL_B, "feature/api", "main", false)
        val github = GitHubRepo("github.com", "acme", "shop")
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val mergeBase = "c".repeat(40)
        val held = gh.respond(GhCommands.prRevisions(pr.url), stdout = "{}", times = 1, hold = true)
        gh.respond(GhCommands.prRevisions(pr.url), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":0}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = "[[]]")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        val panel = onEdt { PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr) {})).also { Disposer.register(testRootDisposable, it) } }
        waitUntil("detail starts held read") { gh.calls().contains(GhCommands.prRevisions(pr.url)) }
        onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("checks.refresh") }.doClick() }
        waitUntil("new detail wins") { onEdt { panel.statusText == message("review.changes.no.files") } }
        held.release()
        Thread.sleep(300)
        assertEquals(message("review.changes.no.files"), onEdt { panel.statusText })
    }

    fun `test detail content is closeable while persistent content is protected`() {
        onEdt {
            val factory = com.intellij.ui.content.ContentFactory.getInstance()
            val detail = factory.createContent(javax.swing.JPanel(), "#12", true)
            val persistent = factory.createContent(javax.swing.JPanel(), "Stack", false)
            persistent.isCloseable = false
            assertTrue(detail.isCloseable)
            assertFalse(persistent.isCloseable)
            Disposer.dispose(detail)
            Disposer.dispose(persistent)
        }
    }

    private fun layer(number: Int, position: Int) = OpenPullRequest(
        number, "PR $number", "https://github.com/acme/shop/pull/$number", "feat/$number", "main", false, stack = StackPosition(40, 3, position),
    )

    fun `test going through the stack asks for the layer above or below and stops at both ends`() {
        val github = GitHubRepo("github.com", "acme", "shop")
        for (number in 12..14) gh.respond(GhCommands.pullRequestStack(github, number), stdout = Samples.stack(12, 13, 14))
        val visited = java.util.concurrent.CopyOnWriteArrayList<Int>()
        fun panel(pr: OpenPullRequest) = onEdt {
            PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr) {})) { visited += it.number }
                .also { Disposer.register(testRootDisposable, it) }
        }
        val middle = panel(layer(13, 2))
        onEdt { middle.goTo(1) }
        waitUntil("one up") { visited == listOf(14) }
        // The first read is over: the next key is not ignored.
        waitUntil("one down") { onEdt { if (visited.size == 1) middle.goTo(-1) }; visited == listOf(14, 12) }
        val top = panel(layer(14, 3))
        waitUntil("top reached") { onEdt { top.goTo(1); top.statusText == message("prs.stack.top") } }
        val bottom = panel(layer(12, 1))
        waitUntil("bottom reached") { onEdt { bottom.goTo(-1); bottom.statusText == message("prs.stack.bottom") } }
        assertEquals(listOf(14, 12), visited)
    }

    fun `test a layer takes the place of the tab it is opened from and reuses the one it already has`() {
        val factory = com.intellij.ui.content.ContentFactory.getInstance()
        val contents = onEdt { factory.createContentManager(true, project).also { Disposer.register(testRootDisposable, it) } }
        fun open(pr: OpenPullRequest, replacing: com.intellij.ui.content.Content? = null) = onEdt {
            StackToolWindow.openPullRequest(project, contents, pr, requireNotNull(PrTarget.fromPullRequest(pr) {}), replacing)
        }
        fun tabs() = onEdt { contents.contents.map { it.displayName } }
        open(layer(12, 1))
        open(OpenPullRequest(20, "Other", "https://github.com/acme/shop/pull/20", "other", "main", false))
        val first = onEdt { requireNotNull(contents.getContent(0)) }
        open(layer(13, 2), first)
        assertEquals(listOf("#13", "#20"), tabs())
        assertEquals("#13", onEdt { contents.selectedContent?.displayName })
        assertTrue(onEdt { Disposer.isDisposed(first) })
        open(layer(13, 2), onEdt { contents.getContent(1) })
        assertEquals(listOf("#13"), tabs())
        open(layer(13, 2), onEdt { contents.getContent(0) })
        assertEquals(listOf("#13"), tabs())
    }

    fun `test only a stacked pull request has the pill in its detail`() {
        fun pills(pr: OpenPullRequest) = onEdt {
            val panel = PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr) {}))
            Disposer.register(testRootDisposable, panel)
            descendants(panel).filterIsInstance<javax.swing.JLabel>().count { it.text == "2/3" && it.toolTipText.contains("Shift+K") }
        }
        assertEquals(1, pills(layer(13, 2)))
        assertEquals(0, pills(layer(13, 2).copy(stack = null)))
    }
}
