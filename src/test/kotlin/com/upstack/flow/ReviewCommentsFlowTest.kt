package com.upstack.flow

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.TestActionEvent
import com.intellij.ui.UiInterceptors
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.actions.PullRequestDataKeys
import com.upstack.gh.GhCommands
import com.upstack.stack.ReviewBlob
import com.upstack.stack.GhCall
import com.upstack.stack.GitHubRepo
import com.upstack.stack.Operation
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewSubject
import com.upstack.stack.ReviewThread
import com.upstack.stack.ReviewThreads
import com.upstack.ui.PrWindow
import com.upstack.ui.Chip
import com.upstack.ui.PullRequestDetailPanel
import com.upstack.ui.PullRequestList
import com.upstack.ui.PullRequestsPanel
import com.upstack.ui.PageTab
import com.upstack.ui.ReviewChangesPanel
import com.upstack.ui.ReviewCommentsPanel
import com.upstack.ui.StackToolWindow
import java.awt.Component
import java.awt.Container
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.SwingUtilities

/** *Copy Review Comments…*: the conversations one by one, the selected one on the right, and copied with their context. */
class ReviewCommentsFlowTest : FlowTestCase() {
    private val github = GitHubRepo("github.com", "acme", "shop")
    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val pr = OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false)
    private val subject = ReviewSubject(12, "API", "feat/b", "feat/a", Samples.URL_B)
    /** Every window opened, to close it at the end. */
    private val windows = mutableListOf<PrWindow>()

    private val threadsJson = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[
      {"id":"T1","path":"src/a.kt","line":4,"startLine":3,"originalLine":4,"originalStartLine":3,"diffSide":"RIGHT","isOutdated":false,"isResolved":false,
       "comments":{"totalCount":2,"nodes":[
         {"id":"C1","body":"Please rename this","url":"https://github.com/acme/shop/pull/12#discussion_r1","author":{"login":"alice"},
          "createdAt":"2026-11-28T10:00:00Z","diffHunk":"@@ -1,2 +1,4 @@\n one\n-two\n+two!\n+three\n+four"},
         {"id":"C2","body":"Like this?\n```suggestion\nval third = 3\n```","url":"https://github.com/acme/shop/pull/12#discussion_r2","author":{"login":"bob"},
          "createdAt":"2026-11-30T10:00:00Z","diffHunk":"@@ -1,2 +1,4 @@\n one\n-two\n+two!\n+three\n+four"}]}},
      {"id":"T2","path":"src/a.kt","line":10,"startLine":null,"originalLine":10,"originalStartLine":null,"diffSide":"RIGHT","isOutdated":false,"isResolved":false,
       "comments":{"totalCount":1,"nodes":[{"id":"C3","body":"Nit: spacing","url":"https://github.com/acme/shop/pull/12#discussion_r3","author":{"login":"carol"},
          "createdAt":"2026-11-29T10:00:00Z","diffHunk":"@@ -9,1 +9,2 @@\n nine\n+ten"}]}},
      {"id":"T3","path":"README.md","line":2,"startLine":null,"originalLine":2,"originalStartLine":null,"diffSide":"RIGHT","isOutdated":false,"isResolved":true,
       "comments":{"totalCount":1,"nodes":[{"id":"C4","body":"Typo","url":"https://github.com/acme/shop/pull/12#discussion_r4","author":{"login":"alice"},
          "createdAt":"2026-11-29T10:00:00Z","diffHunk":"@@ -1 +1,2 @@\n # Shop\n+Teh shop"}]}},
      {"id":"T4","path":"src/b.kt","line":null,"startLine":null,"originalLine":7,"originalStartLine":null,"diffSide":"RIGHT","isOutdated":true,"isResolved":false,
       "comments":{"totalCount":1,"nodes":[{"id":"C5","body":"Old note","url":"https://github.com/acme/shop/pull/12#discussion_r5","author":null,
          "createdAt":"2026-11-20T10:00:00Z","diffHunk":"@@ -6,1 +6,2 @@\n six\n+seven"}]}}
    ],"pageInfo":{"hasNextPage":false}}}}}}]"""

    private val threads: Map<String, ReviewThread> by lazy { ReviewThreads.parse(threadsJson)!!.associateBy { it.id } }

    override fun tearDown() {
        try {
            onEdt {
                windows.forEach { if (!it.isDisposed) it.close(DialogWrapper.CANCEL_EXIT_CODE) }
            }
        } finally {
            super.tearDown()
        }
    }

    private fun target(): PrTarget = inWindow(pr)

    private fun intercept(): AtomicReference<PrWindow> {
        val shown = AtomicReference<PrWindow>()
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<PrWindow>(PrWindow::class.java) {
            override fun doIntercept(component: PrWindow) { windows += component; shown.set(component) }
        })
        return shown
    }

    /** Opens the window from the action, as the pull request's right-click menu does, and waits for its read. */
    private fun open(respond: Boolean = true): ReviewCommentsPanel {
        if (respond) gh.respond(GhCommands.reviewThreads(github, 12), stdout = threadsJson)
        val shown = intercept()
        val action = ActionManager.getInstance().getAction("Upstack.ReviewComments")
        assertNotNull(action)
        val event = TestActionEvent.createTestEvent(
            action, SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target()).build(),
        )
        onEdt {
            action.update(event)
            assertTrue(event.presentation.isEnabledAndVisible)
            action.actionPerformed(event)
        }
        waitUntil("the review comments window opens") { shown.get() != null }
        val opened = shown.get().view as ReviewCommentsPanel
        onEdt { opened.now = { now } }
        waitUntil({ "the conversations are read, status: ${onEdt { opened.shownStatus }}" }) { onEdt { !opened.isReading } }
        return opened
    }

    private fun rows(dialog: ReviewCommentsPanel): List<String> = onEdt { dialog.shownConversations() }

    private fun texts(dialog: ReviewCommentsPanel): String = onEdt { dialog.detailTexts().joinToString("\n") }

    private fun click(dialog: ReviewCommentsPanel, text: String) = onEdt {
        assertTrue("“$text” while: ${dialog.shownStatus}", dialog.buttonTexts().contains(text))
        dialog.click(text)
    }

    private fun clipboard(): String = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor).orEmpty()

    private fun descendants(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::descendants) ?: emptyList())

    fun `test the action is in the pull request and layer menus and says what it reads`() {
        val manager = ActionManager.getInstance()
        for (group in listOf("Upstack.PullRequest.Popup", "Upstack.Layer.Popup")) {
            fun idsOf(menu: ActionGroup): List<String> =
                menu.getChildren(null).flatMap { if (it is ActionGroup) idsOf(it) else listOfNotNull(manager.getId(it)) }
            val ids = idsOf(manager.getAction(group) as ActionGroup)
            assertTrue("$group: $ids", "Upstack.ReviewComments" in ids)
        }
        val action = manager.getAction("Upstack.ReviewComments")
        val event = TestActionEvent.createTestEvent(
            action, SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target()).build(),
        )
        onEdt { action.update(event) }
        assertEquals("Copy Review Comments…", event.presentation.text)
        assertTrue(event.presentation.description, event.presentation.description.contains(GhCommands.display(GhCommands.reviewThreads(github, 12))))
    }

    fun `test opens with the unresolved conversations by file and the first one on the right`() {
        val dialog = open()
        assertEquals("Review Comments of #12", onEdt { windows.single().title })
        assertEquals("feat/b → feat/a · 4 conversations · 3 unresolved · 1 outdated", onEdt { dialog.shownStatus })
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(dialog))
        assertEquals("src/a.kt:3-4", onEdt { dialog.selected })
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), onEdt { dialog.checkedConversations() })
        val texts = texts(dialog)
        for (expected in listOf("src/a.kt:3–4", "Unresolved", "three", "four", "alice", "Please rename this", "bob", "Like this?", "val third = 3")) {
            assertTrue("“$expected” in:\n$texts", texts.contains(expected))
        }
        assertFalse(texts, texts.contains("```suggestion"))
        val links = onEdt { dialog.detailLinks() }
        assertTrue(links.toString(), links.containsAll(listOf("Open in editor", "Show in diff", "Open on GitHub", "Copy")))
        assertEquals(2, links.count { it == "Copy" })
        assertEquals("Copy Selected (3)", onEdt { dialog.copySelectedText })
        assertEquals("$ ${GhCommands.display(GhCommands.reviewThreads(github, 12))}", onEdt { dialog.shownCommand })
        assertEquals(emptyList<List<String>>(), gh.writes())
    }

    fun `test filters by state, outdated and text`() {
        val dialog = open()
        click(dialog, "Resolved 1")
        assertEquals(listOf("README.md:2"), rows(dialog))
        assertEquals("README.md:2", onEdt { dialog.selected })
        assertTrue(texts(dialog).contains("Resolved"))
        click(dialog, "All 4")
        assertEquals(listOf("README.md:2", "src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(dialog))

        click(dialog, "Show outdated")
        assertEquals(listOf("README.md:2", "src/a.kt:3-4", "src/a.kt:10"), rows(dialog))
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf("Unresolved 2", "Resolved 1", "All 3")))
        click(dialog, "Show outdated")
        assertEquals(4, rows(dialog).size)

        onEdt { dialog.search("SPACING") }
        assertEquals(listOf("src/a.kt:10"), rows(dialog))
        assertEquals("src/a.kt:10", onEdt { dialog.selected })
        onEdt { dialog.search("readme") }
        assertEquals(listOf("README.md:2"), rows(dialog))
        onEdt { dialog.search("nothing like this") }
        assertEquals(emptyList<String>(), rows(dialog))
        assertNull(onEdt { dialog.selected })
        assertEquals("No conversations match these filters.", onEdt { dialog.emptyText })
    }

    fun `test copies a conversation, all of its file, a comment and the checked ones with their context`() {
        val dialog = open()
        val (t1, t2, t4) = listOf("T1", "T2", "T4").map { threads.getValue(it) }

        click(dialog, "Copy conversation")
        assertEquals(ReviewReport.conversations(subject, listOf(t1), now), clipboard())
        assertTrue(clipboard().contains("### src/a.kt:3-4 (unresolved)\n\n```diff\n one\n-two\n+two!\n+three\n+four\n```"))
        assertEquals("Copied 1 conversation to the clipboard, with the file, lines and code of each one.", onEdt { dialog.shownBanner })

        click(dialog, "Copy all in this file")
        assertEquals(ReviewReport.conversations(subject, listOf(t1, t2), now), clipboard())
        assertEquals("Copied 2 conversations of a.kt to the clipboard, with the file, lines and code of each one.", onEdt { dialog.shownBanner })

        click(dialog, "Copy")
        assertEquals(ReviewReport.comment(t1, t1.comments.first(), now), clipboard())

        onEdt { dialog.copySelected() }
        assertEquals(ReviewReport.conversations(subject, listOf(t1, t2, t4), now), clipboard())

        onEdt { dialog.toggle("src/a.kt:10") }
        assertEquals("Copy Selected (2)", onEdt { dialog.copySelectedText })
        onEdt { dialog.copySelected() }
        assertEquals(ReviewReport.conversations(subject, listOf(t1, t4), now), clipboard())

        click(dialog, "None")
        assertEquals("Copy Selected (0)", onEdt { dialog.copySelectedText })
        assertFalse(onEdt { dialog.canCopySelected })
        click(dialog, "Unresolved")
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), onEdt { dialog.checkedConversations() })
        click(dialog, "All 4")
        click(dialog, "All")
        assertEquals("Copy Selected (4)", onEdt { dialog.copySelectedText })
        assertEquals(emptyList<List<String>>(), gh.writes())
    }

    fun `test a failed read says why and Refresh reads again`() {
        gh.respond(GhCommands.reviewThreads(github, 12), exit = 1, stderr = "HTTP 502: Bad Gateway", times = 1)
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = threadsJson)
        val dialog = open(respond = false)
        assertEquals("Could not read the review conversations: HTTP 502: Bad Gateway", onEdt { dialog.shownStatus })
        assertEquals(emptyList<String>(), rows(dialog))
        onEdt { dialog.refresh() }
        waitUntil({ "read again: ${onEdt { dialog.shownStatus }}" }) { onEdt { dialog.isLoaded } }
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(dialog))
        assertEquals(2, gh.calls().count { it == GhCommands.reviewThreads(github, 12) })
    }

    fun `test Show in diff opens the changes of the pull request on that file`() {
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val mergeBase = "c".repeat(40)
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":2}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"README.md","status":"modified"},{"filename":"src/a.kt","status":"modified"}]]""")
        fun contents(path: String) = GhCommands.prFileContents(github, listOf(ReviewBlob(path, mergeBase), ReviewBlob(path, head)))
        gh.respond(contents("src/a.kt"), stdout = blobs("one\\ntwo\\n", "one\\ntwo!\\nthree\\nfour\\n"))
        val dialog = open()
        val shown = intercept()
        click(dialog, "Show in diff")
        waitUntil("the changes window opens") { shown.get() != null }
        val changes = shown.get().view as ReviewChangesPanel
        waitUntil({ "src/a.kt is shown, not the first file: ${onEdt { changes.loadedFile }}" }) { onEdt { changes.loadedFile } == "src/a.kt" }
        gh.respond(contents("README.md"), stdout = blobs("# Shop\\n", "# Shop\\nTeh shop\\n"))
        // Its own Refresh stays on the file that is open.
        onEdt { changes.refreshAction.actionPerformed(ActionEvent(changes, ActionEvent.ACTION_PERFORMED, "refresh")) }
        waitUntil("the files are read again") { gh.calls().count { it == GhCommands.prFiles(github, 12) } == 2 }
        waitUntil({ "it says so: ${onEdt { changes.statusText }}" }) { onEdt { changes.statusText } == "Showing src/a.kt" }
        assertEquals("src/a.kt", onEdt { changes.loadedFile })
        onEdt { changes.showFile("README.md") }
        waitUntil({ "the other file is shown: ${onEdt { changes.loadedFile }}" }) { onEdt { changes.loadedFile } == "README.md" }
    }

    fun `test resolving one in its tab changes the count of the page`() {
        with(OverviewSamples) { gh.answerPage(threads = threadsJson) }
        val changes = java.util.concurrent.atomic.AtomicInteger()
        val target = com.upstack.actions.PrTarget.fromPullRequest(pr)!!
        com.upstack.stack.PullRequestChanges.listen(project, testRootDisposable) { if (it == pr.url) changes.incrementAndGet() }
        val panel = onEdt { ReviewCommentsPanel(project, target).also { Disposer.register(testRootDisposable, it) } }
        waitUntil("they are read") { onEdt { panel.buttonTexts() }.contains(message("page.resolve")) }
        val command = GhCommands.setThreadResolved(github, "T1", true)
        gh.respond(command, stdout = resolvedJson("T1", true))
        click(panel, message("page.resolve"))
        waitUntil("who shows the pull request is told") { changes.get() == 1 }
        awaitQuiet()
    }

    fun `test the pull request detail opens its conversations in its own tab`() {
        with(OverviewSamples) { gh.answerPage(threads = threadsJson) }
        val panel = onEdt { PullRequestDetailPanel(project, pr, target()).also { Disposer.register(testRootDisposable, it) } }
        waitUntil("the page is read") { onEdt { panel.isLoaded } }
        val button = onEdt { descendants(panel).filterIsInstance<JButton>().firstOrNull { it.text == "Copy Review Comments…" } }
        assertNotNull(button)
        assertEquals("Threads 4", onEdt { panel.titleOf(PageTab.THREADS) })
        val reads = gh.calls()
        onEdt { button!!.doClick() }
        assertEquals(PageTab.THREADS, onEdt { panel.tab })
        val view = onEdt { panel.viewOf(PageTab.THREADS) as ReviewCommentsPanel }
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(view))
        assertFalse("the page had already read them", GhCommands.reviewThreads(github, 12) in gh.calls().drop(reads.size))
    }

    fun `test the review conversations icon of a pull request row opens its page on them`() {
        val list = listedPullRequest()
        val icon = centerOf(list) { Chip.isReviewComments(it) }
        onEdt {
            assertTrue(list.getToolTipText(MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, icon.x, icon.y, 0, false))!!.contains("4 review conversations"))
            click(list, icon, clicks = 1)
        }
        inItsPage { panel ->
            assertEquals(PageTab.THREADS, onEdt { panel.tab })
            val view = onEdt { panel.viewOf(PageTab.THREADS) as ReviewCommentsPanel }
            waitUntil("its conversations are read") { onEdt { view.isLoaded } }
            assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(view))
        }
    }

    fun `test a double click on the icon opens one page, and on the title stays in it`() {
        val list = listedPullRequest()
        val manager = ToolWindowManager.getInstance(project)
        onEdt { if (manager.getToolWindow(StackToolWindow.ID) == null) manager.registerToolWindow(RegisterToolWindowTask.notClosable(StackToolWindow.ID)) }
        fun tabs(): Int = onEdt { manager.getToolWindow(StackToolWindow.ID)!!.contentManager.contentCount }
        val beforeTabs = tabs()
        val icon = centerOf(list) { Chip.isReviewComments(it) }
        val title = centerOf(list) { it is JLabel && it.text == "API" }
        onEdt { click(list, icon, clicks = 2) }
        inItsPage { panel ->
            onEdt { click(list, title, clicks = 2) }
            assertEquals(1, onEdt { editorManager().openFiles.size })
            assertEquals("the title leaves it in the tab it was", PageTab.THREADS, onEdt { panel.tab })
            assertEquals("the tool window does not get a detail tab", beforeTabs, tabs())
        }
    }

    fun `test the checks chip of a row with the icon still opens the checks`() {
        val list = listedPullRequest()
        val chip = centerOf(list) { Chip.isChecks(it) }
        onEdt { click(list, chip, clicks = 1) }
        inItsPage { panel -> assertEquals(PageTab.CHECKS, onEdt { panel.tab }) }
    }

    /** Waits for the page of #12 in the editor, and closes it at the end. */
    private fun inItsPage(check: (PullRequestDetailPanel) -> Unit) {
        val editors = editorManager()
        waitUntil({ "its page opens: ${onEdt { editors.openFiles.map { it.name } }}" }) { onEdt { editors.openFiles.any { it.name == "#12" } } }
        val file = onEdt { editors.openFiles.single { it.name == "#12" } }
        val panel = onEdt { editors.getEditors(file).single().component as PullRequestDetailPanel }
        waitUntil("the page is read") { onEdt { panel.isLoaded } }
        assertEquals("its tab is selected", file, onEdt { editors.selectedFiles.single() })
        check(panel)
        awaitQuiet()
        onEdt { editors.closeFile(file) }
        waitUntil("the page is disposed with its tab") { onEdt { Disposer.isDisposed(panel) } }
    }

    /** The Pull Requests tab with #12, which has 4 review conversations and failed checks. */
    private fun listedPullRequest(): PullRequestList {
        val node = """{"number":12,"title":"API","url":"${Samples.URL_B}","headRefName":"feat/b","baseRefName":"feat/a","isDraft":false,"state":"OPEN",
          "author":{"login":"alice"},"reviewThreads":{"totalCount":4},
          "labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}},
          "commits":{"nodes":[{"commit":{"statusCheckRollup":{"state":"FAILURE"}}}]}}"""
        gh.respond(pullRequestsPage(github), stdout = """[{"data":{"repository":{"pullRequests":{"nodes":[$node],"pageInfo":{"hasNextPage":false}}}}}]""")
        with(OverviewSamples) { gh.answerPage(threads = threadsJson) }
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.toolTipText == message("prs.refresh") } }
        onEdt { refresh.doClick() }
        waitUntil("the pull request is listed") { onEdt { list.model.size == 1 } }
        return list
    }

    /** The middle of the first part of row 0 that [pick] chooses, laid out as the row is painted. */
    private fun centerOf(list: PullRequestList, pick: (Component) -> Boolean): Point = onEdt {
        list.setSize(360, 400)
        val bounds = requireNotNull(list.getCellBounds(0, 0))
        val cell = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(0), 0, false, false)
        cell.setBounds(0, 0, bounds.width, bounds.height)
        fun layout(component: Component) {
            if (component is Container) { component.doLayout(); component.components.forEach(::layout) }
        }
        layout(cell)
        val part = descendants(cell).first(pick)
        val center = SwingUtilities.convertPoint(part, part.width / 2, part.height / 2, cell)
        Point(bounds.x + center.x, bounds.y + center.y)
    }

    /** Presses, releases and clicks the left button [clicks] times at [point], as a real click does. */
    private fun click(list: Component, point: Point, clicks: Int) {
        val time = System.currentTimeMillis()
        for (count in 1..clicks) {
            list.dispatchEvent(MouseEvent(list, MouseEvent.MOUSE_PRESSED, time, InputEvent.BUTTON1_DOWN_MASK, point.x, point.y, count, false, MouseEvent.BUTTON1))
            list.dispatchEvent(MouseEvent(list, MouseEvent.MOUSE_RELEASED, time, 0, point.x, point.y, count, false, MouseEvent.BUTTON1))
            list.dispatchEvent(MouseEvent(list, MouseEvent.MOUSE_CLICKED, time, 0, point.x, point.y, count, false, MouseEvent.BUTTON1))
        }
    }

    fun `test a failed Refresh keeps the conversations, the selection and the checks`() {
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = threadsJson, times = 1)
        gh.respond(GhCommands.reviewThreads(github, 12), exit = 1, stderr = "HTTP 502: Bad Gateway")
        val dialog = open(respond = false)
        onEdt { dialog.select("src/a.kt:10"); dialog.toggle("src/a.kt:3-4") }
        assertEquals("Copy Selected (2)", onEdt { dialog.copySelectedText })
        onEdt { dialog.refresh() }
        waitUntil({ "the refresh fails: ${onEdt { dialog.shownStatus }}" }) { onEdt { dialog.shownStatus }.startsWith("Could not") }
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(dialog))
        assertEquals("src/a.kt:10", onEdt { dialog.selected })
        assertEquals("Copy Selected (2)", onEdt { dialog.copySelectedText })
    }

    fun `test the comments read from a second page are shown and copied`() {
        val first = threadsJson.replace(""""totalCount":1,"nodes":[{"id":"C3",""", """"totalCount":3,"nodes":[{"id":"C3",""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = first)
        gh.respond(GhCommands.reviewThreadComments(github, "T2"), stdout = """[{"data":{"node":{"id":"T2","comments":{"nodes":[
          {"id":"C3","body":"Nit: spacing","url":"https://github.com/acme/shop/pull/12#discussion_r3","author":{"login":"carol"},"createdAt":"2026-11-29T10:00:00Z","diffHunk":"@@ -9,1 +9,2 @@\n nine\n+ten"},
          {"id":"C10","body":"second","url":"u10","author":{"login":"dan"},"createdAt":"2026-11-30T10:00:00Z","diffHunk":"@@ -9,1 +9,2 @@\n nine\n+ten"},
          {"id":"C11","body":"third\r\n```suggestion\r\nlet x\r\n```","url":"u11","author":null,"createdAt":"2026-11-30T11:00:00Z","diffHunk":"@@ -9,1 +9,2 @@\n nine\n+ten"}],
          "pageInfo":{"hasNextPage":false}}}}}]""")
        val dialog = open(respond = false)
        onEdt { dialog.select("src/a.kt:10") }
        val texts = texts(dialog)
        for (expected in listOf("carol", "second", "dan", "third", "Deleted user", "let x", "ten")) assertTrue("“$expected” in\n$texts", texts.contains(expected))
        assertFalse(texts.contains('\r'))
        click(dialog, "Copy conversation")
        assertFalse(clipboard().contains('\r'))
        assertTrue(clipboard().contains("**@dan** (1 day ago):\nsecond"))
        assertTrue(clipboard().contains("**@ghost** (23 hours ago):\nthird\n```suggestion\nlet x\n```"))
    }

    fun `test a comment shows its Markdown as GitHub does, with its image as a chip`() {
        val icon = "https://github.com/acme/shop/blob/61efd63/.github/review/icons/light/pills/media.svg?raw=true"
        val body = """Sugerencia: <picture><img src=\"$icon\" align=\"absmiddle\"></picture> Conviene `tryGet(name) != null`.\n\n**Falla cuando:** abres `Arial`"""
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = threadsJson.replace("\"body\":\"Please rename this\"", "\"body\":\"$body\""))
        val dialog = open(respond = false)

        val texts = texts(dialog)
        for (expected in listOf("Sugerencia:", "Media", "Conviene tryGet(name) != null.", "Falla cuando: abres Arial")) {
            assertTrue("“$expected” in:\n$texts", texts.contains(expected))
        }
        for (raw in listOf("**", "`", "<picture", "<img", "media.svg")) assertFalse("“$raw” in:\n$texts", texts.contains(raw))
        // The row on the left starts with the same words, without the Markdown.
        assertEquals("Sugerencia: Media Conviene tryGet(name) != null.", onEdt { dialog.openings() }.first())
        // What is copied is what GitHub has, as written.
        click(dialog, "Copy conversation")
        assertTrue(clipboard(), clipboard().contains("**Falla cuando:** abres `Arial`"))
    }

    private fun resolve(id: String) = GhCommands.setThreadResolved(github, id, resolved = true)

    private fun unresolve(id: String) = GhCommands.setThreadResolved(github, id, resolved = false)

    private fun resolvedJson(id: String, resolved: Boolean): String {
        val field = if (resolved) "resolveReviewThread" else "unresolveReviewThread"
        return """{"data":{"$field":{"thread":{"id":"$id","isResolved":$resolved}}}}"""
    }

    fun `test Resolve conversation resolves it on GitHub and it stays listed until the filter changes`() {
        gh.respond(resolve("T1"), stdout = resolvedJson("T1", true))
        val dialog = open()
        val help = onEdt { dialog.helpOf(message("page.resolve")) }
        assertTrue(help, help.contains("resolveReviewThread"))
        assertTrue(help, help.contains("threadId=T1"))

        click(dialog, message("page.resolve"))
        waitUntil({ "it is resolved: ${onEdt { dialog.shownBanner }}" }) {
            onEdt { dialog.shownBanner } == message("comments.banner.resolved", "src/a.kt:3–4")
        }
        awaitIdle()
        awaitQuiet()

        assertEquals(listOf(resolve("T1")), gh.writes())
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(dialog))
        assertEquals("src/a.kt:3-4", onEdt { dialog.selected })
        assertTrue(texts(dialog), texts(dialog).contains(message("comments.state.resolved")))
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf(message("page.unresolve"), "Unresolved 2", "Resolved 2", "All 4")))
        assertFalse(onEdt { dialog.buttonTexts() }.contains(message("page.resolve")))
        assertEquals("feat/b → feat/a · 4 conversations · 2 unresolved · 1 outdated", onEdt { dialog.shownStatus })
        assertEquals("$ ${GhCommands.display(resolve("T1"))}", onEdt { dialog.shownCommand })

        click(dialog, "Unresolved 2")
        assertEquals(listOf("src/a.kt:10", "src/b.kt:7"), rows(dialog))
        click(dialog, "Resolved 2")
        assertEquals(listOf("README.md:2", "src/a.kt:3-4"), rows(dialog))
    }

    fun `test Unresolve conversation opens a resolved one again`() {
        gh.respond(unresolve("T3"), stdout = resolvedJson("T3", false))
        val dialog = open()
        click(dialog, "Resolved 1")
        assertTrue(onEdt { dialog.helpOf(message("page.unresolve")) }.contains("unresolveReviewThread"))

        click(dialog, message("page.unresolve"))
        waitUntil({ "it is unresolved: ${onEdt { dialog.shownBanner }}" }) {
            onEdt { dialog.shownBanner } == message("comments.banner.unresolved", "README.md:2")
        }
        awaitIdle()
        awaitQuiet()

        assertEquals(listOf(unresolve("T3")), gh.writes())
        assertEquals(listOf("README.md:2"), rows(dialog))
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf(message("page.resolve"), "Unresolved 4", "Resolved 0")))
        assertTrue(texts(dialog), texts(dialog).contains(message("comments.state.unresolved")))
    }

    fun `test a refused Resolve keeps the conversation as it was, says why and can be tried again`() {
        val refusal = "GraphQL: Resource not accessible by integration (resolveReviewThread)"
        gh.respond(resolve("T1"), exit = 1, stderr = "$refusal\n", times = 1)
        gh.respond(resolve("T1"), stdout = resolvedJson("T1", true))
        val dialog = open()

        click(dialog, message("page.resolve"))
        waitUntil({ "the error is shown: ${onEdt { dialog.shownBanner }}" }) { onEdt { dialog.shownBanner }?.contains(refusal) == true }
        awaitIdle()
        awaitQuiet()

        assertEquals(message("page.write.failed", message("op.resolve.thread", "src/a.kt:3-4"), refusal), onEdt { dialog.shownBanner })
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf(message("page.resolve"), "Unresolved 3", "Resolved 1")))
        assertTrue(texts(dialog), texts(dialog).contains(message("comments.state.unresolved")))

        click(dialog, message("page.resolve"))
        waitUntil({ "resolved on the second try: ${onEdt { dialog.shownBanner }}" }) {
            onEdt { dialog.shownBanner } == message("comments.banner.resolved", "src/a.kt:3–4")
        }
        awaitIdle()
        assertEquals(listOf(resolve("T1"), resolve("T1")), gh.writes())
    }

    fun `test a Resolve changes nothing until GitHub answers and a second click asks once`() {
        val held = gh.respond(resolve("T1"), stdout = resolvedJson("T1", true), hold = true)
        val dialog = open()
        val button = onEdt { dialog.buttonOf(message("page.resolve")) }
        onEdt {
            button.doClick()
            button.doClick()
        }
        waitUntil("the write reaches gh") { resolve("T1") in gh.writes() }
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf(message("page.resolve.running"), "Unresolved 3", "Resolved 1")))
        assertFalse(onEdt { dialog.buttonTexts() }.contains(message("page.resolve")))
        assertTrue(texts(dialog), texts(dialog).contains(message("comments.state.unresolved")))
        assertEquals("$ ${GhCommands.display(resolve("T1"))}", onEdt { dialog.shownCommand })

        held.release()
        waitUntil({ "it is resolved: ${onEdt { dialog.shownBanner }}" }) {
            onEdt { dialog.shownBanner } == message("comments.banner.resolved", "src/a.kt:3–4")
        }
        awaitIdle()
        awaitQuiet()
        assertEquals(listOf(resolve("T1")), gh.writes())
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf("Unresolved 2", "Resolved 2")))
    }

    fun `test a Resolve while another write runs does nothing and gives the button back`() {
        val first = gh.respond(listOf("pr", "ready", "1"), hold = true)
        val running = service.execute(Operation("First", listOf(GhCall(listOf("pr", "ready", "1")))))
        waitUntil("the first write reaches gh") { listOf("pr", "ready", "1") in gh.writes() }
        gh.respond(resolve("T1"), stdout = resolvedJson("T1", true))
        val dialog = open()

        click(dialog, message("page.resolve"))
        waitUntil({ "the button is back: ${onEdt { dialog.buttonTexts() }}" }) {
            onEdt { dialog.buttonTexts() }.let { message("page.resolve") in it && message("page.resolve.running") !in it }
        }
        assertNull(onEdt { dialog.shownBanner })
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf("Unresolved 3", "Resolved 1")))
        assertFalse(gh.writes().contains(resolve("T1")))
        first.release()
        awaitIdle(running)
    }

    private fun resolved(respond: Boolean = true): ReviewCommentsPanel {
        gh.respond(resolve("T1"), stdout = resolvedJson("T1", true))
        val dialog = open(respond)
        click(dialog, message("page.resolve"))
        waitUntil({ "it is resolved: ${onEdt { dialog.shownBanner }}" }) { onEdt { dialog.shownBanner } != null }
        awaitIdle()
        awaitQuiet()
        assertEquals(listOf("src/a.kt:3-4", "src/a.kt:10", "src/b.kt:7"), rows(dialog))
        return dialog
    }

    fun `test a resolved conversation leaves the Unresolved list once Show outdated changes`() {
        val dialog = resolved()
        click(dialog, "Show outdated")
        assertEquals(listOf("src/a.kt:10"), rows(dialog))
    }

    fun `test a resolved conversation leaves the Unresolved list once the text filter changes`() {
        val dialog = resolved()
        onEdt { dialog.search("src") }
        assertEquals(listOf("src/a.kt:10", "src/b.kt:7"), rows(dialog))
    }

    fun `test after Refresh the conversations show what GitHub says`() {
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = threadsJson, times = 1)
        val dialog = resolved(respond = false)
        val resolvedOnGitHub = threadsJson.replace(
            "\"id\":\"T1\",\"path\":\"src/a.kt\",\"line\":4,\"startLine\":3,\"originalLine\":4,\"originalStartLine\":3,\"diffSide\":\"RIGHT\",\"isOutdated\":false,\"isResolved\":false",
            "\"id\":\"T1\",\"path\":\"src/a.kt\",\"line\":4,\"startLine\":3,\"originalLine\":4,\"originalStartLine\":3,\"diffSide\":\"RIGHT\",\"isOutdated\":false,\"isResolved\":true",
        )
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = resolvedOnGitHub)
        onEdt { dialog.refresh() }
        waitUntil({ "read again: ${onEdt { dialog.shownStatus }}" }) { onEdt { dialog.isLoaded } }
        assertEquals(listOf("src/a.kt:10", "src/b.kt:7"), rows(dialog))
        assertTrue(onEdt { dialog.buttonTexts() }.containsAll(listOf("Unresolved 2", "Resolved 2")))
    }

    fun `test a conversation can be unresolved and resolved again, and is copied with its state`() {
        gh.respond(unresolve("T3"), stdout = resolvedJson("T3", false))
        gh.respond(resolve("T3"), stdout = resolvedJson("T3", true))
        val dialog = open()
        click(dialog, "Resolved 1")
        click(dialog, message("page.unresolve"))
        waitUntil("unresolved") { onEdt { dialog.shownBanner } == message("comments.banner.unresolved", "README.md:2") }
        awaitIdle()
        click(dialog, message("page.resolve"))
        waitUntil("resolved again") { onEdt { dialog.shownBanner } == message("comments.banner.resolved", "README.md:2") }
        awaitIdle()
        awaitQuiet()

        assertEquals(listOf(unresolve("T3"), resolve("T3")), gh.writes())
        assertEquals(listOf("README.md:2"), rows(dialog))
        click(dialog, "Copy conversation")
        assertTrue(clipboard(), clipboard().contains("### README.md:2 (resolved)"))
    }

    fun `test a comment that starts with html shows as text in its row`() {
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = threadsJson.replace("\"body\":\"Please rename this\"", "\"body\":\"&lt;html&gt;&lt;b&gt;bold&lt;/b&gt;\""))
        val dialog = open(respond = false)

        assertEquals("<html><b>bold</b>", onEdt { dialog.openings() }.first())
        val label = onEdt { descendants(dialog.rowComponent(0)).filterIsInstance<JLabel>().single { it.text == "<html><b>bold</b>" } }
        assertEquals(true, label.getClientProperty("html.disable"))
    }

}
