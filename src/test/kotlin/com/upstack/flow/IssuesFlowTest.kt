package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.intellij.ui.SearchTextField
import com.upstack.UpstackBundle.message
import com.upstack.actions.Subject
import com.upstack.flow.IssueSamples.github
import com.upstack.flow.OverviewSamples.answerPage
import com.upstack.gh.CloseReason
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.gh.IssueCommands
import com.upstack.settings.UpstackSettings
import com.upstack.stack.Extended
import com.upstack.stack.GhCall
import com.upstack.stack.IssueReader
import com.upstack.stack.IssueView
import com.upstack.stack.Operation
import com.upstack.stack.Reference
import com.upstack.ui.GitHubLinks
import com.upstack.ui.IssueDetailPanel
import com.upstack.ui.IssueEditors
import com.upstack.ui.IssueTab
import com.upstack.ui.IssuesPanel
import com.upstack.ui.MarkdownView
import com.upstack.ui.componentsOf
import java.net.URI
import java.time.Instant
import javax.swing.AbstractButton
import javax.swing.JLabel
import javax.swing.event.HyperlinkEvent

/** The issues: their list, their page, the checks of their texts and where the numbers in them lead. */
class IssuesFlowTest : FlowTestCase() {
    private val issue = Subject(IssueSamples.URL, 7, github)
    private val body = "- [ ] one\n- [x] two\n- #5"
    private val names = IssueCommands.references("github.com", listOf(Reference(github, 5)))

    private fun list(view: IssueView = IssueView.OPEN, text: String = "", after: String? = null) =
        IssueReader(github, Extended()) { error("") }.pageArgs(view, text, after, UpstackSettings.DEFAULT_PAGE_SIZE)

    private fun panel(): IssuesPanel = onEdt { IssuesPanel(project).also { it.typingMs = 20; Disposer.register(testRootDisposable, it) } }
    private fun search(panel: IssuesPanel) = onEdt { componentsOf(panel).filterIsInstance<SearchTextField>().single() }
    private fun awaitShown(panel: IssuesPanel, vararg numbers: Int) =
        waitUntil({ "${numbers.toList()}, there are ${onEdt { panel.shownIssues to panel.statusText }}" }) { onEdt { panel.shownIssues == numbers.toList() } }

    private fun answerIssue(text: String = IssueSamples.issue()) {
        gh.respond(IssueCommands.issue(github, 7), stdout = text)
        gh.respond(names, stdout = IssueSamples.name(5, "Slow API"))
    }

    private fun loaded(): IssueDetailPanel = onEdt {
        IssueDetailPanel(project, issue, 600_000).also { it.now = { Instant.parse("2026-12-21T13:00:00Z") }; it.watched = { true }; Disposer.register(testRootDisposable, it) }
    }.also { page -> waitUntil({ "the issue is read: ${onEdt { page.statusText }}" }) { onEdt { page.isLoaded } } }

    private fun texts(page: java.awt.Component): List<String> = onEdt {
        componentsOf(page).mapNotNull { when (it) { is MarkdownView -> it.shownText; is JLabel -> it.text; is AbstractButton -> it.text; else -> null } }.toList()
    }

    private fun click(page: java.awt.Component, text: String) {
        fun button() = componentsOf(page).filterIsInstance<AbstractButton>().firstOrNull { it.text == text && it.isVisible }
        waitUntil("“$text” can be pressed") { onEdt { button()?.isEnabled == true } }
        onEdt { button()!!.doClick() }
    }

    private fun press(page: java.awt.Component, address: String) = onEdt {
        val view = componentsOf(page).filterIsInstance<MarkdownView>().first { "two" in it.shownText }
        view.fireHyperlinkUpdate(HyperlinkEvent(view, HyperlinkEvent.EventType.ACTIVATED, if (address.startsWith("http")) URI(address).toURL() else null, address))
    }

    // ---------------------------------------------------------------- the list

    fun `test the list shows a page at a time, the pinned ones first, and how many there are`() {
        gh.respond(list(), stdout = IssueSamples.list(emptyList(), "A", found = 3, rows = listOf(IssueSamples.row(9), IssueSamples.row(8, ""","isPinned":true"""))))
        gh.respond(list(after = "A"), stdout = IssueSamples.list(listOf(8, 6), null, found = 3))
        val panel = panel()
        assertEquals("nothing is asked until it is seen", emptyList<Any>(), gh.calls().filter { it == list() })
        onEdt { panel.read() }
        awaitShown(panel, 8, 9)
        assertEquals(message("issues.count.partial", 2, 3), onEdt { panel.statusText })
        assertTrue(texts(panel).containsAll(listOf("Open 5", "Closed 2")))
        click(panel, message("prs.load.more"))
        awaitShown(panel, 8, 9, 6)
        assertEquals(message("issues.count", 3), onEdt { panel.statusText })
        awaitQuiet()
    }

    fun `test the words are looked for on GitHub, and a view keeps them`() {
        gh.respond(list(), stdout = IssueSamples.list(listOf(9, 8), null))
        gh.respond(list(text = "slow"), stdout = IssueSamples.list(listOf(8), null))
        gh.respond(list(IssueView.CLOSED, "slow"), stdout = IssueSamples.list(listOf(3), null))
        val panel = panel()
        onEdt { panel.read() }
        awaitShown(panel, 9, 8)
        onEdt { search(panel).text = "slow" }
        awaitShown(panel, 8)
        click(panel, "Closed 2")
        awaitShown(panel, 3)
        assertEquals(IssueView.CLOSED, onEdt { panel.view })
        onEdt { panel.view = IssueView.OPEN }
        awaitShown(panel, 8)
        awaitQuiet()
    }

    fun `test a failed read keeps the list and says why`() {
        gh.respond(list(), stdout = IssueSamples.list(listOf(9), null), times = 1)
        gh.respond(list(), exit = 1, stderr = "HTTP 502")
        val panel = panel()
        onEdt { panel.read() }
        awaitShown(panel, 9)
        onEdt { panel.read() }
        waitUntil("it says why") { onEdt { "HTTP 502" in panel.statusText } }
        assertEquals(listOf(9), onEdt { panel.shownIssues })
    }

    fun `test a number opens its issue, or its pull request`() {
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 7))), stdout = IssueSamples.name(7, "Prices are slow"))
        answerIssue()
        val panel = panel()
        onEdt { search(panel).text = "#7"; panel.enter() }
        val editors = editorManager()
        waitUntil("its tab opens") { onEdt { editors.openFiles.any { it.name == "#7" } } }
        val file = onEdt { editors.openFiles.single { it.name == "#7" } }
        val page = onEdt { editors.getEditors(file).single().component as IssueDetailPanel }
        waitUntil("it is read") { onEdt { page.isLoaded } }
        onEdt { IssueEditors.show(project, issue) }
        assertEquals("it is the same tab", 1, onEdt { editors.openFiles.count { it.name == "#7" } })
        awaitQuiet()
        onEdt { editors.closeFile(file) }
        waitUntil("it is disposed with its tab") { onEdt { Disposer.isDisposed(page) } }

        gh.answerPage()
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 12))),
            stdout = """{"data":{"r0":{"issueOrPullRequest":{"__typename":"PullRequest","number":12,"title":"API","url":"${Samples.URL_B}","state":"OPEN","isDraft":false}}}}""")
        onEdt { GitHubLinks.open(project, "https://github.com/acme/shop/issues/12") }
        inItsPage { }
    }

    // ---------------------------------------------------------------- the page

    fun `test the page shows what the one of GitHub does`() {
        answerIssue()
        val page = loaded()
        waitUntil({ "a number says its title: ${texts(page)}" }) { texts(page).any { "Slow API #5 · Open" in it } }
        val shown = texts(page)
        for (text in listOf("In progress", "Bug", "opened 4 hours ago", "First comment", "Mine", "bug", "#12 Faster prices", "#8 Cache", "acme/api#2 API", "#9 Fix",
            message("issue.event.closed.by"), message("issue.action.close.completed"), message("issue.action.close.not_planned"))) assertTrue("“$text” in $shown", text in shown)
        assertEquals("the comments and the main events, by date", listOf("IC1", "IC2", "E2"), onEdt { page.shownItems })
        assertEquals("everything, the newest first", listOf("E4", "E2", "IC2", "IC1", "E1"), onEdt { page.shownActivity })
        assertEquals("${message("issue.tab.activity")} 5", onEdt { page.titleOf(IssueTab.ACTIVITY) })
        awaitQuiet()
    }

    fun `test while nothing changes only the short question is asked, and closing its tab keeps it`() {
        answerIssue()
        gh.respond(IssueCommands.pulse(github, 7), stdout = """{"data":{"repository":{"issue":{"updatedAt":"x"}}}}""")
        val page = onEdt { IssueDetailPanel(project, issue, 100).also { it.watched = { true }; Disposer.register(testRootDisposable, it) } }
        waitUntil("the short question is asked") { gh.calls().count { it == IssueCommands.pulse(github, 7) } >= 4 }
        assertEquals("the first one and the one that learns the answer", 2, gh.calls().count { it == IssueCommands.issue(github, 7) })
        onEdt { Disposer.dispose(page) }
        awaitQuiet()
        gh.respond(IssueCommands.issue(github, 7), stdout = IssueSamples.issue(), hold = true)
        val again = onEdt { IssueDetailPanel(project, issue, 600_000).also { Disposer.register(testRootDisposable, it) } }
        assertTrue("it is there before GitHub answers", onEdt { again.isLoaded })
    }

    fun `test what happened before is read when it is asked for`() {
        answerIssue(IssueSamples.issue(before = "C1"))
        gh.respond(IssueCommands.earlier(github, 7, "C1"), stdout = """{"data":{"repository":{"issue":{"timelineItems":{"totalCount":6,
            "pageInfo":{"hasPreviousPage":false,"startCursor":"C0"},"nodes":[${IssueSamples.comment("IC0", "bob", "The very first", "2026-12-21T09:00:30Z")}]}}}}}""")
        val page = loaded()
        click(page, message("issue.earlier", 1))
        waitUntil("it is there") { onEdt { page.shownItems == listOf("IC0", "IC1", "IC2", "E2") } }
        awaitQuiet()
    }

    fun `test commenting, closing with a comment and writing over the title`() {
        answerIssue()
        val comment = IssueCommands.comment(IssueSamples.URL, "Hello")
        val close = IssueCommands.close(IssueSamples.URL, CloseReason.COMPLETED, "Done")
        val edit = IssueCommands.edit(IssueSamples.URL, "Prices", null)
        listOf(comment, close, edit).forEach { gh.respond(it) }
        val page = loaded()
        onEdt { page.composerArea.text = "Hello" }
        click(page, message("page.comment"))
        waitUntil("the box is empty") { onEdt { page.composerArea.text.isEmpty() } }
        onEdt { page.composerArea.text = "Done" }
        click(page, message("page.close.comment"))
        waitUntil("it is closed") { close in gh.writes() }
        awaitIdle()
        onEdt { page.editDescription(); requireNotNull(page.descriptionEditor).titleField.text = "Prices" }
        click(page, message("page.edit.ok"))
        waitUntil("the text is not sent with the title") { edit in gh.writes() }
        assertEquals(listOf(comment, close, edit), gh.writes())
        awaitQuiet()
    }

    // ---------------------------------------------------------------- the checks

    private fun textAnswer(text: String) = """{"data":{"node":{"body":"${text.replace("\n", "\\n")}"}}}"""

    fun `test a tick is seen at once and changes only its mark of what there is now`() {
        answerIssue()
        val now = "Somebody wrote this\n\n$body"
        val ask = GhCommands.textOf(github, "I_7")
        val held = gh.respond(ask, stdout = textAnswer(now), hold = true)
        val set = GhCommands.editComment(github, CommentKind.ISSUE, "I_7", now.replace("[ ] one", "[x] one").replace("[x] two", "[ ] two"))
        gh.respond(set)
        val page = loaded()
        press(page, "task:0")
        waitUntil("it is seen") { texts(page).any { "☑ one" in it } }
        waitUntil("the text is asked for") { ask in gh.calls() }
        // Another one while it is asked for goes in the same write.
        press(page, "task:1")
        waitUntil("the other is seen") { texts(page).any { "☐ two" in it } }
        held.release()
        waitUntil({ "one write for both: ${gh.writes()}" }) { gh.writes() == listOf(set) }
        awaitQuiet()
    }

    fun `test a check that is not there any more is said, and nothing is written`() {
        answerIssue()
        gh.respond(GhCommands.textOf(github, "I_7"), stdout = textAnswer("- [ ] another"))
        val page = loaded()
        press(page, "task:0")
        waitUntil({ "it says so: ${onEdt { page.problem }}" }) { onEdt { page.problem?.contains(message("page.tick.lost", 1)) == true } }
        waitUntil("the text is as GitHub has it") { texts(page).any { "☐ one" in it } }
        assertEquals(emptyList<Any>(), gh.writes())
        awaitQuiet()
    }

    fun `test ticking a text that was deleted meanwhile says so`() {
        answerIssue()
        gh.respond(GhCommands.textOf(github, "I_7"), stdout = """{"data":{"node":null}}""")
        val page = loaded()
        press(page, "task:0")
        waitUntil({ "it says so: ${onEdt { page.problem }}" }) { onEdt { page.problem?.contains(message("page.tick.lost", 1)) == true } }
        assertEquals(emptyList<Any>(), gh.writes())
        awaitQuiet()
    }

    // ---------------------------------------------------------------- the queue

    fun `test a comment waits for the write that runs, and closing does not`() {
        answerIssue()
        val comment = IssueCommands.comment(IssueSamples.URL, "Hello")
        gh.respond(comment)
        val slow = gh.respond(listOf("pr", "ready", Samples.URL_A), hold = true)
        val page = loaded()
        service.execute(Operation("Something slow", listOf(GhCall(listOf("pr", "ready", Samples.URL_A)))))
        waitUntil("the other one runs") { service.running.value == "Something slow" }
        click(page, message("issue.action.close.not_planned"))
        awaitNotificationWith(message("operation.busy", "Something slow"))
        onEdt { page.composerArea.text = "Hello" }
        click(page, message("page.comment"))
        Thread.sleep(200)
        assertEquals("it has not been sent", 1, gh.writes().size)
        assertEquals("and it is still in its box", "Hello", onEdt { page.composerArea.text })
        slow.release()
        waitUntil("then it is") { gh.writes() == listOf(listOf("pr", "ready", Samples.URL_A), comment) }
        waitUntil("the box is empty") { onEdt { page.composerArea.text.isEmpty() } }
        awaitQuiet()
    }
}
