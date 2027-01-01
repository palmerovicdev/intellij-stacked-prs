package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.testFramework.TestActionEvent
import com.intellij.ui.UiInterceptors
import com.upstack.actions.PrTarget
import com.upstack.actions.PullRequestDataKeys
import com.upstack.gh.GhCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.ui.PrWindow
import com.upstack.ui.ReviewChangesPanel
import java.util.concurrent.atomic.AtomicReference
import java.awt.event.ActionEvent

class ReviewChangesFlowTest : FlowTestCase() {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val mergeBase = "c".repeat(40)
    private val github = GitHubRepo("github.com", "acme", "shop")
    private var window: PrWindow? = null

    override fun tearDown() {
        try { window?.let { shown -> onEdt { if (!shown.isDisposed) shown.close(DialogWrapper.CANCEL_EXIT_CODE) } } }
        finally { super.tearDown() }
    }

    fun `test opens PR changes with all review comments without modifying the stack`() {
        val revisions = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}"""
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = revisions)
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[
          {"id":"T1","path":"a.kt","line":2,"diffSide":"RIGHT","isOutdated":false,"isResolved":false,
           "comments":{"totalCount":1,"nodes":[{"id":"C1","body":"Please fix","url":"https://github.com/acme/shop/pull/12#discussion_r1","author":{"login":"alice"}}]}}
        ],"pageInfo":{"hasNextPage":false}}}}}}]""")
        gh.respond(GhCommands.prFileContent(github, "a.kt", mergeBase), stdout = blob("first\\nold\\n"))
        gh.respond(GhCommands.prFileContent(github, "a.kt", head), stdout = blob("first\\nnew\\n"))
        val shown = AtomicReference<PrWindow>()
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<PrWindow>(PrWindow::class.java) {
            override fun doIntercept(component: PrWindow) { shown.set(component) }
        })
        val pr = OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false)
        val target = inWindow(pr)
        val action = ActionManager.getInstance().getAction("Upstack.ReviewChanges")
        assertNotNull(action)
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target).build()
        val event = TestActionEvent.createTestEvent(action, context)
        onEdt {
            action.update(event)
            assertTrue(event.presentation.description.contains("gh pr view"))
            action.actionPerformed(event)
        }
        waitUntil("review dialog opens") { shown.get() != null }
        window = shown.get()
        val opened = shown.get().view as ReviewChangesPanel
        waitUntil("files and comments load") { onEdt { opened.loadedFile == "a.kt" } }
        assertEquals(listOf("Please fix"), onEdt { opened.threadsHere.flatMap { it.comments }.map { it.body } })
        assertTrue(gh.calls().contains(GhCommands.prFileContent(github, "a.kt", mergeBase)))
        assertTrue(gh.calls().contains(GhCommands.prFileContent(github, "a.kt", head)))
        assertFalse(gh.calls().any { it.take(2) == listOf("stack", "merge") })
    }

    fun `test failed read can be retried without losing the requested pull request`() {
        val revisionsArgs = GhCommands.prRevisions(Samples.URL_B)
        gh.respond(revisionsArgs, exit = 1, stderr = "Access denied", times = 1)
        gh.respond(revisionsArgs, stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        gh.respond(GhCommands.prFileContent(github, "a.kt", mergeBase), stdout = blob("old\\n"))
        gh.respond(GhCommands.prFileContent(github, "a.kt", head), stdout = blob("new\\n"))
        val shown = AtomicReference<PrWindow>()
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<PrWindow>(PrWindow::class.java) {
            override fun doIntercept(component: PrWindow) { shown.set(component) }
        })
        val target = inWindow(OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false))
        val action = ActionManager.getInstance().getAction("Upstack.ReviewChanges")
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target).build()
        onEdt { action.actionPerformed(TestActionEvent.createTestEvent(action, context)) }
        waitUntil("review dialog opens") { shown.get() != null }
        window = shown.get()
        val opened = shown.get().view as ReviewChangesPanel
        waitUntil("error is shown") { onEdt { opened.statusText.contains("Access denied") } }
        onEdt { opened.refreshAction.actionPerformed(ActionEvent(opened, ActionEvent.ACTION_PERFORMED, "refresh")) }
        waitUntil("retry loads the file") { onEdt { opened.loadedFile == "a.kt" } }
        assertTrue(gh.calls().count { it == revisionsArgs } >= 3)
    }

    fun `test refresh cancels old file request without replacing the newer error`() {
        val revisionsArgs = GhCommands.prRevisions(Samples.URL_B)
        gh.respond(revisionsArgs, stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}""", times = 2)
        gh.respond(revisionsArgs, exit = 1, stderr = "New refresh failure")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        val left = gh.respond(GhCommands.prFileContent(github, "a.kt", mergeBase), stdout = blob("old\\n"), hold = true)
        val right = gh.respond(GhCommands.prFileContent(github, "a.kt", head), stdout = blob("new\\n"), hold = true)
        val shown = AtomicReference<PrWindow>()
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<PrWindow>(PrWindow::class.java) {
            override fun doIntercept(component: PrWindow) { shown.set(component) }
        })
        val target = inWindow(OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false))
        val action = ActionManager.getInstance().getAction("Upstack.ReviewChanges")
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target).build()
        onEdt { action.actionPerformed(TestActionEvent.createTestEvent(action, context)) }
        waitUntil("dialog opens") { shown.get() != null }
        window = shown.get()
        val opened = shown.get().view as ReviewChangesPanel
        try {
            waitUntil("both file reads start") {
                val calls = gh.calls()
                calls.contains(GhCommands.prFileContent(github, "a.kt", mergeBase)) && calls.contains(GhCommands.prFileContent(github, "a.kt", head))
            }
            onEdt { opened.refreshAction.actionPerformed(ActionEvent(opened, ActionEvent.ACTION_PERFORMED, "refresh")) }
            waitUntil("new refresh error") { onEdt { opened.statusText.contains("New refresh failure") } }
            waitUntil("previous file read cancels") { onEdt { opened.fileLoadCompleted } }
            left.release()
            right.release()
            assertNull(onEdt { opened.loadedFile })
            assertTrue(onEdt { opened.statusText.contains("New refresh failure") })
        } finally { left.release(); right.release() }
    }

    /** The changes of #12: three files, none viewed yet. */
    private fun threeFiles(): ReviewChangesPanel {
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":3}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"src/a.kt","status":"modified","additions":2,"deletions":1},
          {"filename":"src/b.kt","status":"added","additions":4,"deletions":0},{"filename":"docs/c.md","status":"removed","additions":0,"deletions":3}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        gh.respond(GhCommands.viewedFiles(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"id":"PR_12","files":{"nodes":[
          {"path":"src/a.kt","viewerViewedState":"UNVIEWED"},{"path":"src/b.kt","viewerViewedState":"UNVIEWED"},{"path":"docs/c.md","viewerViewedState":"UNVIEWED"}
        ],"pageInfo":{"hasNextPage":false}}}}}}]""")
        for ((path, commit) in listOf("src/a.kt" to mergeBase, "src/a.kt" to head, "src/b.kt" to head, "docs/c.md" to mergeBase)) {
            gh.respond(GhCommands.prFileContent(github, path, commit), stdout = blob("$path at ${commit.take(1)}\\n"))
        }
        val pr = OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false)
        val panel = onEdt { ReviewChangesPanel(project, inWindow(pr), inPage = true).also { Disposer.register(testRootDisposable, it) } }
        waitUntil({ "the first file and the marks are read: ${onEdt { panel.statusText }}" }) { onEdt { panel.loadedFile == "src/a.kt" && panel.canMark } }
        return panel
    }

    fun `test marking a file as viewed tells GitHub and goes to the next one`() {
        val panel = threeFiles()
        assertEquals("Files 3", onEdt { panel.headText })
        assertEquals("Next: src/b.kt", onEdt { panel.nextText })
        val mark = GhCommands.markViewed(github, "PR_12", "src/a.kt", true)
        gh.respond(mark, stdout = "{}")
        onEdt { panel.toggleViewed() }
        waitUntil("the next file is shown") { onEdt { panel.loadedFile } == "src/b.kt" }
        waitUntil("GitHub is told") { mark in gh.calls() }
        awaitIdle()
        assertEquals("Files 3 · 1 viewed", onEdt { panel.headText })
        assertEquals(listOf(mark), gh.calls().filter { call -> call.any { "mutation(" in it } })
        awaitQuiet()
    }

    fun `test a comment on lines is sent by itself and the changes are read again`() {
        val panel = threeFiles()
        val lines = ReviewChangesPanel.LineRange("src/a.kt", new = true, from = 1, to = 1)
        val sent = GhCommands.commentOnLines(github, 12, head, "src/a.kt", true, 1, 1, "Why?")
        gh.respond(sent, stdout = "{}")
        onEdt { panel.send(lines, head, "Why?") }
        waitUntil("the comment is sent and the conversations are read again") {
            sent in gh.calls() && gh.calls().count { it == GhCommands.reviewThreads(github, 12) } == 2
        }
        waitUntil("the file stays") { onEdt { panel.statusText == "Showing src/a.kt" && panel.loadedFile == "src/a.kt" } }
        awaitQuiet()
    }

    fun `test a mark that GitHub refuses is taken back`() {
        val panel = threeFiles()
        gh.respond(GhCommands.markViewed(github, "PR_12", "src/a.kt", true), exit = 1, stderr = "HTTP 403: Forbidden")
        onEdt { panel.toggleViewed() }
        awaitNotificationWith("HTTP 403: Forbidden")
        waitUntil("the mark is taken back") { onEdt { panel.viewedFiles.isEmpty() } }
        assertEquals("Files 3", onEdt { panel.headText })
        awaitQuiet()
    }

    fun `test the files are filtered by their path, and one asked for is shown anyway`() {
        val panel = threeFiles()
        onEdt { panel.filterBy("SRC b") }
        assertEquals(listOf("src/b.kt"), onEdt { panel.shownFiles })
        waitUntil("the one left is shown") { onEdt { panel.loadedFile } == "src/b.kt" }
        onEdt { panel.showFile("docs/c.md") }
        assertEquals(3, onEdt { panel.shownFiles.size })
        waitUntil("the one asked for is shown") { onEdt { panel.loadedFile } == "docs/c.md" }
        fun reads() = gh.calls().count { it == GhCommands.prFileContent(github, "src/b.kt", head) }
        assertEquals(1, reads())
        onEdt { panel.showFile("src/b.kt") }
        waitUntil("a file already read is shown again") { onEdt { panel.loadedFile } == "src/b.kt" }
        assertEquals("without reading it again", 1, reads())
        awaitQuiet()
    }

    private fun blob(text: String): String = """{"data":{"repository":{"object":{"__typename":"Blob","isBinary":false,"isTruncated":false,"text":"$text"}}}}"""
}
