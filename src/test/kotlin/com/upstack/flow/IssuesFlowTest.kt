package com.upstack.flow

import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.SearchTextField
import com.intellij.ui.UiInterceptors
import com.intellij.util.ui.UIUtil
import com.upstack.UpstackBundle.message
import com.upstack.actions.Subject
import com.upstack.flow.IssueSamples.github
import com.upstack.flow.OverviewSamples.answerPage
import com.upstack.gh.CloseReason
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.settings.UpstackSettings
import com.upstack.stack.Extended
import com.upstack.stack.GhCall
import com.upstack.stack.IssueGroup
import com.upstack.stack.IssueReader
import com.upstack.stack.IssueSearch
import com.upstack.stack.IssueView
import com.upstack.stack.ContactLink
import com.upstack.stack.FieldKind
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueField
import com.upstack.stack.IssueSetup
import com.upstack.stack.IssueStatus
import com.upstack.stack.IssueTemplate
import com.upstack.stack.PrLabel
import com.upstack.stack.Operation
import com.upstack.stack.Reference
import com.upstack.ui.FieldDialog
import com.upstack.ui.FilterChip
import com.upstack.ui.IssueDrafts
import com.upstack.ui.NewIssue
import com.upstack.ui.NewIssueDialog
import com.upstack.ui.PickDialog
import com.upstack.ui.GitHubLinks
import com.upstack.ui.IssueDetailPanel
import com.upstack.ui.IssueEditors
import com.upstack.ui.IssueTab
import com.upstack.ui.IssuesPanel
import com.upstack.ui.MarkdownView
import com.upstack.ui.MenuItem
import com.upstack.ui.componentsOf
import java.awt.event.KeyEvent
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
        click(panel, "Open 5")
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

    private fun chip(panel: IssuesPanel, text: String): FilterChip<*> = componentsOf(panel).filterIsInstance<FilterChip<*>>().first { it.shownText == text }
    private fun suggested(panel: IssuesPanel) = onEdt { panel.suggestions.shown.map { it.shown } }
    private fun key(panel: IssuesPanel, code: Int) = onEdt {
        panel.suggestions.key(KeyEvent(search(panel).textEditor, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED))
    }

    private fun write(panel: IssuesPanel, text: String) = onEdt { panel.write(text); panel.suggestions.showAll() }

    fun `test a filter is chosen from its values, and it is written in the search`() {
        gh.respond(list(), stdout = IssueSamples.list(listOf(9, 8), null))
        gh.respond(list(text = "label:\"good first\""), stdout = IssueSamples.list(listOf(8), null))
        gh.respond(GhCommands.repoLabels(github), stdout = """[{"name":"bug","color":"ff0000","description":"It fails"},{"name":"good first","color":"00ff00","description":""}]""")
        val panel = panel()
        onEdt { panel.read() }
        awaitShown(panel, 9, 8)
        assertFalse("nothing is asked until the filter is pressed", GhCommands.repoLabels(github) in gh.calls())
        val label = onEdt { chip(panel, message("issues.filter.label")) }
        onEdt { label.press() }
        waitUntil("the labels of the repository are there") { onEdt { label.itemCount == 4 } }
        onEdt { label.selectedIndex = 3 }
        awaitShown(panel, 8)
        assertEquals("label:\"good first\"" to "good first", onEdt { panel.text to label.shownText })
        onEdt { label.selectedIndex = 0 }
        awaitShown(panel, 9, 8)
        assertEquals("" to message("issues.filter.label"), onEdt { panel.text to label.shownText })
        onEdt { search(panel).text = "no:label" }
        assertEquals("what is written by hand is seen too", message("issues.filter.no.label"), onEdt { label.shownText })
        awaitQuiet()
    }

    fun `test the search is completed with the names and the values there are`() {
        gh.respond(list(), stdout = IssueSamples.list(listOf(9), null))
        gh.respond(GhCommands.assignableUsers(github), stdout = """[{"data":{"repository":{"assignableUsers":{"nodes":[{"login":"bob"},{"login":"ana"}]}}}}]""")
        val panel = panel().also { it.typingMs = 60_000 }
        onEdt { panel.read() }
        awaitShown(panel, 9)
        write(panel, "slow assi")
        assertEquals(listOf("assignee:"), suggested(panel))
        assertTrue("Tab takes it", key(panel, KeyEvent.VK_TAB))
        waitUntil({ "and then its values: ${suggested(panel)}" }) { suggested(panel) == listOf("@me", "bob", "ana") }
        key(panel, KeyEvent.VK_DOWN)
        key(panel, KeyEvent.VK_DOWN)
        assertTrue("Enter takes the chosen one", key(panel, KeyEvent.VK_ENTER))
        assertEquals("slow assignee:bob " to emptyList<String>(), onEdt { panel.text } to suggested(panel))
        assertFalse("with none chosen, Enter is to search", key(panel, KeyEvent.VK_ENTER))
        write(panel, "blocked-by:9")
        assertEquals("the issues in sight", listOf("acme/shop#9"), suggested(panel))
        awaitQuiet()
    }

    fun `test a filter that does not exist is said, and a half one waits`() {
        gh.respond(list(), stdout = IssueSamples.list(listOf(9), null))
        gh.respond(list(text = "\"lable:bug\""), stdout = IssueSamples.list(listOf(5), null))
        val panel = panel()
        onEdt { panel.read() }
        awaitShown(panel, 9)
        onEdt { search(panel).text = "label:" }
        Thread.sleep(200)
        assertEquals("nothing is looked for yet", listOf(9), onEdt { panel.shownIssues })
        assertNotNull("and the filter still has its name", onEdt { chip(panel, message("issues.filter.label")) })
        onEdt { search(panel).text = "lable:bug" }
        waitUntil({ "it says so: ${onEdt { panel.statusText }}" }) { onEdt { panel.statusText == message("issues.unknown", "lable:") } }
        onEdt { panel.look(IssueSearch.quoted(panel.text)) }
        awaitShown(panel, 5)
        awaitQuiet()
    }

    fun `test a view with a name brings its search and its groups, and it can be deleted`() {
        val typed = IssueSamples.list(emptyList(), null, found = 3, rows = listOf(IssueSamples.row(9), IssueSamples.row(8, ""","issueType":{"name":"Bug"}"""), IssueSamples.row(7)))
        gh.respond(list(), stdout = typed)
        gh.respond(list(IssueView.CLOSED, "slow"), stdout = typed)
        val panel = panel()
        onEdt { panel.look("slow", IssueView.CLOSED) }
        awaitShown(panel, 9, 8, 7)
        val asked = gh.calls().size
        onEdt { panel.look("slow", group = IssueGroup.TYPE) }
        assertEquals("the ones without a type are the last", listOf(8, 9, 7), onEdt { panel.shownIssues })
        assertEquals(listOf("Bug  1", message("issues.group.none", message("issues.group.type")) + "  2"), onEdt { panel.headings })
        assertEquals("grouping asks for nothing", asked, gh.calls().size)
        onEdt { panel.saveAs("Slow ones"); panel.look("", IssueView.OPEN, IssueGroup.OFF) }
        awaitShown(panel, 9, 8, 7)
        onEdt { panel.filters.viewItems().single { it.text == "Slow ones" }.run() }
        awaitShown(panel, 8, 9, 7)
        assertEquals(Triple("slow", IssueView.CLOSED, IssueGroup.TYPE), onEdt { Triple(panel.text, panel.view, panel.group) })
        assertNotNull("its name is on the chip", onEdt { chip(panel, "Slow ones") })
        val other = panel()
        waitUntil("it is kept in the project") { onEdt { other.saved.map { it.name } == listOf("Slow ones") } }
        onEdt { panel.filters.viewItems().single { it.text == message("issues.view.forget") }.children.single().run() }
        assertEquals(emptyList<Any>(), onEdt { panel.saved })
        onEdt { panel.look("", IssueView.OPEN, IssueGroup.OFF) }
        awaitShown(panel, 9, 8, 7)
        awaitQuiet()
    }

    fun `test every option of the menus says what it does`() {
        val panel = panel()
        fun all(items: List<MenuItem>): List<MenuItem> = items.flatMap { listOf(it) + all(it.children) }
        onEdt {
            val items = all(panel.filters.moreItems() + panel.filters.viewItems())
            assertEquals(emptyList<String>(), items.filter { it.help.plain.isBlank() || "!" in it.text || "!" in it.help.plain }.map { it.text })
            panel.write("")
            panel.suggestions.showAll()
            assertEquals("and every filter that is offered", emptyList<String>(), panel.suggestions.shown.filter { it.about.isBlank() || "!" in it.about }.map { it.shown })
            assertTrue(panel.suggestions.shown.size >= IssueSearch.FILTERS.size)
        }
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
        gh.respond(GhCommands.textOf(github, "I_7"), stdout = OverviewSamples.text(body, "Prices are slow"))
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

    fun `test what somebody wrote meanwhile is seen before writing over it`() {
        answerIssue()
        val edit = IssueCommands.edit(IssueSamples.URL, "Prices are slow", "Mine")
        gh.respond(edit)
        gh.respond(GhCommands.textOf(github, "I_7"), stdout = OverviewSamples.text("Theirs", "Prices are slow"))
        val page = loaded()
        onEdt { page.editDescription(); requireNotNull(page.descriptionEditor).composer.text = "Mine" }
        click(page, message("page.edit.ok"))
        waitUntil("it says that there is another text") { onEdt { page.descriptionEditor?.isStale == true } }
        awaitIdle()
        assertEquals("nothing was written", emptyList<Any>(), gh.writes())
        assertEquals("and nothing was lost", "Mine", onEdt { page.descriptionEditor?.newBody })
        // The page reads the text the samples have; what was seen last is what GitHub says.
        onEdt { page.descriptionEditor!!.onGitHub(com.upstack.ui.InlineEditor.Text("Prices are slow", "Theirs")) }
        click(page, message("page.edit.ok"))
        waitUntil("saving again does it") { gh.writes() == listOf(edit) }
        awaitQuiet()
    }

    // ---------------------------------------------------------------- what is changed of it

    private fun answerWith(args: List<String>, refused: Boolean = false, hold: Boolean = true) =
        gh.respond(args, exit = if (refused) 1 else 0, stderr = if (refused) "HTTP 403" else "", hold = hold)

    private val setup = IssueSetup(true, true, listOf(IssueStatus("S1", "In progress", IssueCategory.STARTED), IssueStatus("S2", "Done", IssueCategory.COMPLETED),
        IssueStatus("S3", "Duplicate", IssueCategory.DUPLICATE)), listOf(PrLabel("Bug", "RED"), PrLabel("Task", "BLUE")),
        listOf(IssueField("F1", "Effort", FieldKind.NUMBER, emptyList())), emptyList(), emptyList(), emptyList())

    fun `test a comment is hidden, shown and deleted, seen at once and back if it is refused`() {
        answerIssue(IssueSamples.issue(comments = listOf(IssueSamples.comment("IC1", "me", "First comment", "2026-12-21T10:00:00Z", ""","viewerCanDelete":true,"viewerCanMinimize":true"""))))
        val hide = answerWith(GhCommands.hideComment(github, "IC1", "OUTDATED"), refused = true)
        val delete = answerWith(GhCommands.deleteComment(github, CommentKind.COMMENT, "IC1"))
        val page = loaded()
        onEdt { page.hide("IC1", "OUTDATED") }
        waitUntil("it is folded") { texts(page).let { message("page.comment.hidden", "outdated") in it && "First comment" !in it } }
        click(page, message("page.comment.hidden.show"))
        assertTrue("it can be read", "First comment" in texts(page))
        hide.release()
        waitUntil("it says why it was refused") { onEdt { page.problem }?.contains("HTTP 403") == true }
        waitUntil("and it is as it was") { message("page.comment.hidden", "outdated") !in texts(page) }
        awaitIdle()
        onEdt { page.delete(CommentKind.COMMENT, "IC1") }
        waitUntil("it is not there") { onEdt { page.shownItems == listOf("E2") } }
        delete.release()
        awaitQuiet()
    }

    fun `test a reaction counts at once, and only once`() {
        answerIssue()
        val react = answerWith(GhCommands.react(github, "IC1", "HEART", true))
        val page = loaded()
        onEdt { page.react("IC1", "HEART", true) }
        waitUntil("it is there") { "❤️ 1" in texts(page) }
        onEdt { page.react("IC1", "HEART", true) }
        react.release()
        waitUntil("it is as GitHub says") { "❤️ 1" !in texts(page) }
        awaitQuiet()
        assertEquals(1, gh.writes().size)
    }

    fun `test only what changes of its labels is written, and it is seen at once`() {
        answerIssue()
        gh.respond(GhCommands.repoLabels(github), stdout = """[{"name":"bug","color":"ff0000","description":""},{"name":"slow","color":"00ff00","description":"Takes long"}]""")
        val args = IssueCommands.edit(IssueSamples.URL, IssueChange(addLabels = listOf("slow"), removeLabels = listOf("bug")))
        val edit = answerWith(args, refused = true)
        val page = loaded()
        answer(PickDialog::class.java) { it.pick("bug", false); it.pick("slow", true); it.close(DialogWrapper.OK_EXIT_CODE) }
        onEdt { page.editLabels() }
        waitUntil("it is seen") { onEdt { page.current?.row?.labels } == listOf(PrLabel("slow", "00ff00")) }
        edit.release()
        waitUntil("refused, it goes back") { onEdt { page.current?.row?.labels } == listOf(PrLabel("bug", "ff0000")) }
        assertEquals(listOf(args), gh.writes().filter { it[0] == "issue" })
        awaitQuiet()
    }

    fun `test a status is set, one of them closes it, and a duplicate asks of which`() {
        answerIssue()
        val done = answerWith(IssueCommands.setStatus(github, "I_7", "S2"))
        val page = loaded()
        fun items() = onEdt { page.statusItems(setup, page.current!!) }
        assertEquals(listOf("In progress", "Done", "Duplicate"), items().map { it.text })
        onEdt { items().first { it.text == "Done" }.run() }
        waitUntil("it is seen") { onEdt { page.current?.row?.state?.let { !it.open && it.text == "Done" } == true } }
        done.release()
        awaitQuiet()

        gh.respond(names, stdout = IssueSamples.name(5, "Slow API"))
        val twice = IssueCommands.closeAsDuplicate(IssueSamples.URL, "https://github.com/acme/shop/issues/5")
        gh.respond(twice)
        gh.respond(list(IssueView.RECENT).map { it.replace("first: ${UpstackSettings.DEFAULT_PAGE_SIZE}", "first: 30") }, stdout = IssueSamples.list(listOf(7, 9), null))
        answer(PickDialog::class.java) { dialog ->
            dialog.typingMs = 10
            dialog.search.text = "#5"
            fun found() = (0 until dialog.list.model.size).map { dialog.list.model.getElementAt(it).name }
            val end = System.currentTimeMillis() + 5_000
            while (found() != listOf("#5") && System.currentTimeMillis() < end) UIUtil.dispatchAllInvocationEvents()
            assertEquals("it is found by its number", listOf("#5"), found())
            dialog.pick("#5", true)
            dialog.close(DialogWrapper.OK_EXIT_CODE)
        }
        onEdt { items().first { it.text == "Duplicate" }.run() }
        waitUntil({ "it is closed: ${gh.writes()}" }) { twice in gh.writes() }
        awaitQuiet()
    }

    fun `test a type, a field and its notifications`() {
        answerIssue()
        val type = IssueCommands.edit(IssueSamples.URL, IssueChange(type = "Task"))
        val field = IssueCommands.setField(github, "I_7", "F1", FieldKind.NUMBER, listOf("2.5"))
        val quiet = IssueCommands.subscribe(github, "I_7", "IGNORED")
        listOf(type, field, quiet).forEach { gh.respond(it) }
        val page = loaded()
        onEdt { page.typeItems(setup, page.current!!).first { it.text == "Task" }.run() }
        answer(FieldDialog::class.java) { it.input.text = "much"; assertNotNull(it.doValidate()); it.input.text = "2.5"; assertNull(it.doValidate()); it.close(DialogWrapper.OK_EXIT_CODE) }
        onEdt { page.chooseField(page, setup.fields.single()) }
        waitUntil("both are written") { gh.writes().toSet() == setOf(type, field) }
        awaitIdle()
        onEdt { page.subscribe("IGNORED") }
        waitUntil("and the last one") { quiet in gh.writes() }
        awaitQuiet()
    }

    // ---------------------------------------------------------------- a new one

    private fun <T : DialogWrapper> answer(type: Class<T>, act: (T) -> Unit) = UiInterceptors.register(object : UiInterceptors.UiInterceptor<T>(type) {
        override fun doIntercept(component: T) { Disposer.register(testRootDisposable, component.disposable); act(component) }
    })

    fun `test a new issue stays written until GitHub has it, and then it opens`() {
        answerIssue()
        val draft = IssueDraft("Prices are slow", "Very", labels = listOf("bug"))
        val create = IssueCommands.create(github, draft)
        gh.respond(create, exit = 1, stderr = "HTTP 502", times = 1)
        gh.respond(create, stdout = "${IssueSamples.URL}\n")
        val dialog = onEdt { NewIssueDialog(project, github, IssueDraft()).also { Disposer.register(testRootDisposable, it.disposable) } }
        onEdt { assertFalse("it needs a title", dialog.isOKActionEnabled); dialog.take(draft.copy(title = "", body = "")); dialog.titleField.text = draft.title; dialog.composer.text = draft.body }
        assertEquals("closing the window does not lose it", draft, onEdt { IssueDrafts.of(project, github) })
        onEdt { dialog.send() }
        waitUntil("it says why") { onEdt { dialog.problem }?.contains("HTTP 502") == true }
        awaitIdle()
        assertEquals("and it is still written", draft.title, onEdt { dialog.titleField.text })
        onEdt { dialog.send() }
        waitUntil("its page opens") { onEdt { editorManager().openFiles.any { it.name == "#7" } } }
        assertNull("there is nothing to keep", onEdt { IssueDrafts.of(project, github) })
        awaitQuiet()
        onEdt { editorManager().openFiles.forEach(editorManager()::closeFile) }
    }

    fun `test another one of the same kind, and what the repository starts them from`() {
        val draft = IssueDraft("One", "", people = listOf("ana"))
        gh.respond(IssueCommands.create(github, draft), stdout = "${IssueSamples.URL}\n")
        val dialog = onEdt { NewIssueDialog(project, github, draft).also { Disposer.register(testRootDisposable, it.disposable); it.more.isSelected = true } }
        onEdt { dialog.send() }
        waitUntil("it says that it is created") { onEdt { dialog.problem } == message("issue.new.done", "7") }
        assertEquals("" to true, onEdt { dialog.titleField.text to !dialog.isDisposed })
        awaitIdle()
        val starts = onEdt { NewIssue.starts(project, github, setup.copy(blank = false, templates = listOf(IssueTemplate("Bug report", "Something fails", "Bug: ", "Steps", null, emptyList(), emptyList())),
            contacts = listOf(ContactLink("Forum", "Ask there", "https://forum.example")))) }
        assertEquals("without a template none can be written", listOf("Bug report", "Forum", message("issue.new.web")), starts.map { it.text })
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
