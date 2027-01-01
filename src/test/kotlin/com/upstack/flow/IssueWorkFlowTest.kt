package com.upstack.flow

import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.UiInterceptors
import com.upstack.UpstackBundle.message
import com.upstack.actions.IssueFlows
import com.upstack.actions.IssueNewsWatcher
import com.upstack.actions.LeftOpenIssues
import com.upstack.actions.StackFlows
import com.upstack.flow.IssueSamples.github
import com.upstack.gh.GhCommands
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.settings.UpstackSettings
import com.upstack.stack.CloseWith
import com.upstack.stack.Fate
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueRow
import com.upstack.stack.IssueState
import com.upstack.stack.IssueStatus
import com.upstack.stack.PrTemplate
import com.upstack.stack.Reference
import com.upstack.stack.Relation
import com.upstack.stack.StackState
import com.upstack.stack.StartedIssues
import com.upstack.stack.Subject
import com.upstack.ui.issues.IssueDetailPanel
import com.upstack.ui.issues.IssueTab
import com.upstack.ui.issues.StartWorkDialog
import com.upstack.ui.issues.WorkPlace
import com.upstack.ui.issues.textOf
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.componentsOf
import com.upstack.ui.stack.AddLayerDialog
import com.upstack.ui.stack.CloseStackDialog
import com.upstack.ui.stack.MergeStackDialog
import com.upstack.ui.stack.PublishLayerDialog
import com.upstack.ui.stack.StackPanel
import java.nio.file.Files
import java.time.Instant
import javax.swing.AbstractButton
import javax.swing.JLabel

/** An issue from its branch to its merge: started, published, merged and left. */
class IssueWorkFlowTest : FlowTestCase() {
    private val issue = Subject(IssueSamples.URL, 7, github)
    private val row = IssueRow("I_7", 7, "Prices are slow", IssueSamples.URL, IssueState(true, null, null, null), null, null, null, emptyList(), emptyList(), null, 0,
        false, null, 0 to 0, false, emptyList())
    private val link = IssueLink(7, "Prices are slow", IssueSamples.URL, null, IssueState(true, null, null, null), "I_7")
    private val doing = IssueStatus("S2", "In progress", IssueCategory.STARTED)
    private val toDo = IssueStatus("S1", "To do", IssueCategory.PLANNED)
    private val started get() = StartedIssues.getInstance(project)
    private val root get() = repository.root.path
    private val closes = """"closingIssuesReferences":{"nodes":[{"id":"I_7","number":7,"title":"Prices are slow","url":"${IssueSamples.URL}","state":"OPEN","stateReason":null}]},"""

    /** Ahead of loadStack, which answers any other query. */
    private fun knowSetup() = gh.respond(IssueCommands.setup(github), stdout = """{"data":{"repository":{"viewerCanCreateIssues":true,"isBlankIssuesEnabled":true,"planningStatuses":{"nodes":[${
        listOf(toDo, doing).joinToString(",") { """{"id":"${it.id}","name":"${it.name}","category":{"key":"${it.category.name}"}}""" }}]}}}}""")

    /** main ← feat/a (#11) ← feat/b (#12 with [pull]), in feat/b. */
    private fun loadStack(details: String = Samples.DETAILS_READY, view: String = Samples.VIEW_TWO_LAYERS): StackState.Loaded {
        knowSetup()
        git("switch", "-c", "feat/a")
        Files.writeString(repoDir.resolve("a.txt"), "a\n"); git("add", "a.txt"); git("commit", "-m", "Domain", "-m", "The domain.")
        git("switch", "-c", "feat/b")
        Files.writeString(repoDir.resolve("b.txt"), "b\n"); git("add", "b.txt"); git("commit", "-m", "Flow view", "-m", "Shows the flows.")
        repository.update()
        gh.respond(VIEW, stdout = view)
        gh.respond(listOf("api", "graphql"), prefix = true, stdout = details)
        return awaitState { !it.detailsLoading }
    }

    private inline fun <reified T : DialogWrapper> inDialog(accept: Boolean = true, crossinline work: (T) -> Unit) =
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<T>(T::class.java) {
            override fun doIntercept(component: T) {
                try { work(component) } finally { component.close(if (accept) DialogWrapper.OK_EXIT_CODE else DialogWrapper.CANCEL_EXIT_CODE) }
            }
        })

    private fun texts(of: java.awt.Component) = componentsOf(of).mapNotNull { when (it) { is JLabel -> it.text; is AbstractButton -> it.text; else -> null } }.toList()

    private fun page(): IssueDetailPanel = onEdt {
        IssueDetailPanel(project, issue, 600_000).also { it.now = { Instant.parse("2026-12-21T13:00:00Z") }; it.watched = { true }; Disposer.register(testRootDisposable, it) }
    }.also { page -> waitUntil({ "the issue is read: ${onEdt { page.statusText }}" }) { onEdt { page.isLoaded } } }

    // ---------------------------------------------------------------- its page

    fun `test the work of an issue is in its page, and a branch can be for it`() {
        gh.respond(IssueCommands.issue(github, 7), stdout = IssueSamples.issue())
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 5))), stdout = IssueSamples.name(5, "Slow API"))
        git("branch", "spike")
        loadStack()
        val page = page()
        onEdt { page.show(IssueTab.WORK) }
        waitUntil({ "its branches: ${onEdt { texts(page) }}" }) { onEdt { texts(page).containsAll(listOf("feat/b", "#12 Faster prices", message("issue.work.closes"), message("issue.tab.work") + " 1")) } }
        started.start(root, IssueSamples.URL, "Prices are slow", "spike")
        waitUntil("what is started here") { onEdt { "spike" in texts(page) && message("issue.work.started") in texts(page) } }
        started.stop(root, IssueSamples.URL, "spike")
        waitUntil("and what is not any more") { onEdt { "spike" !in texts(page) } }
        awaitQuiet()
    }

    // ---------------------------------------------------------------- starting

    private fun start(work: (StartWorkDialog) -> Unit) {
        inDialog<StartWorkDialog> { work(it); assertNull(it.doValidate()?.message, it.doValidate()) }
        onEdt { IssueFlows(project).startWork(issue, row) }
    }

    private val inProgress = IssueCommands.setStatus(github, "I_7", "S2")
    private val mine = IssueCommands.edit(IssueSamples.URL, IssueChange(addPeople = listOf("@me")))

    fun `test work starts as a layer over the stack, and the issue says so`() {
        loadStack()
        val add = listOf("stack", "add", "feat/prices-are-slow-7")
        listOf(add, inProgress, mine).forEach { gh.respond(it) }
        start { assertEquals(WorkPlace.LAYER, it.place) }
        awaitNotificationWith(message("op.issue.start.done", "feat/prices-are-slow-7", "7"))
        waitUntil({ "it is written: ${gh.writes()}" }) { gh.writes() == listOf(add, inProgress, mine) }
        assertEquals(listOf("feat/prices-are-slow-7"), started.of(root).single().branches)
        awaitQuiet()
    }

    fun `test work starts in a loose branch, and GitHub refusing the status does not undo it`() {
        gh.respond(inProgress, exit = 1, stderr = "No permission")
        loadStack()
        start {
            it.places.getValue(WorkPlace.LOOSE).doClick()
            it.assignBox.doClick()
            it.nameField.text = "feat/loose-7"
        }
        awaitNotification("the refusal") { it.content == message("issue.start.refused", "feat/loose-7", message("issue.start.status", "In progress")) + "<br>No permission" }
        assertEquals("feat/loose-7", git("branch", "--show-current").trim())
        assertEquals(git("rev-parse", "main"), git("rev-parse", "HEAD"))
        assertEquals(listOf(inProgress), gh.writes())
        assertEquals(1, started.of(root, "feat/loose-7").size)
        awaitQuiet()
    }

    fun `test a loose branch can be made on GitHub, and one that exists is refused`() {
        loadStack()
        val develop = IssueCommands.develop(IssueSamples.URL, "feat/prices-are-slow-7", null)
        gh.respond(develop)
        start {
            it.nameField.text = "feat/a"
            assertEquals(message("issue.start.exists", "feat/a"), it.doValidate()?.message)
            it.nameField.text = "feat/prices-are-slow-7"
            it.places.getValue(WorkPlace.LOOSE).doClick()
            listOf(it.onGitHub, it.statusBox, it.assignBox).forEach { box -> box.doClick() }
        }
        awaitNotificationWith(message("op.issue.start.done", "feat/prices-are-slow-7", "7"))
        assertEquals(listOf(develop), gh.writes())
        awaitQuiet()
    }

    fun `test a new layer and a new stack can be for an issue`() {
        loadStack()
        val add = listOf("stack", "add", "feat/prices-are-slow-7")
        gh.respond(add)
        inDialog<AddLayerDialog> { it.pick.take(link); assertEquals("feat/prices-are-slow-7", it.branch) }
        onEdt { StackFlows.addLayer(project) }
        awaitNotificationWith(message("op.add.done", "feat/prices-are-slow-7"))
        waitUntil("it is remembered") { started.of(root, "feat/prices-are-slow-7").size == 1 }
        awaitIdle()
        awaitQuiet()
    }

    // ---------------------------------------------------------------- publishing

    fun `test a publish with the whole stack writes who closes it, and rewrites who did`() {
        // #11 closes it today; feat/b has no pull request yet.
        val view = Samples.VIEW_TWO_LAYERS.replace(Regex(""","needsRebase":false,\s+"pr":\{"number":12[^}]+\}"""), ",\"needsRebase\":false")
        gh.respond(GhCommands.prBodies(github, listOf(11)), stdout = """{"data":{"repository":{"pr11":{"id":"PR_11","body":"The domain.\n\nCloses #7"}}}}""")
        val state = loadStack(Samples.DETAILS_TWO_LAYERS.replaceFirst(""""labels"""", closes + """"labels""""), view)
        preferredRemote = "origin"
        UpstackSettings.getInstance().prTemplates = listOf(PrTemplate("Issue", "{issue_title}", "{commits}"))
        val submit = listOf("stack", "submit", "--auto", "--remote", "origin")
        val edit = listOf("pr", "edit", "feat/b", "--repo", "acme/shop", "--title", "Prices are slow", "--body", "Shows the flows.\n\nCloses #7")
        val first = GhCommands.editBody(Samples.URL_A, "The domain.\n\nPart of #7")
        listOf(submit, edit, first).forEach { gh.respond(it) }
        inDialog<PublishLayerDialog> {
            val issues = it.issues!!
            assertEquals(listOf(Fate.WithLayer("feat/a")), issues.all.map { one -> one.fate })
            issues.choose(IssueSamples.URL, Fate.WithStack)
            it.editor.applyTemplate("Issue")
        }
        onEdt { StackFlows.publishLayer(project, state.snapshot.layers.last(), ready = false) }
        awaitNotificationWith(message("op.publish.layer.draft", "feat/b"))
        assertEquals(listOf(submit, edit, first), gh.writes())
        waitUntil("the next publish proposes the same") { started.of(root).singleOrNull()?.closes == CloseWith.STACK }
        awaitQuiet()
    }

    // ---------------------------------------------------------------- merging and closing

    fun `test a merge says what it closes, and offers to close what stays open`() {
        gh.respond(listOf("api", "graphql", "--hostname", "github.com", "-f", "owner=acme", "-f", "name=shop", "-f", "base=main"), prefix = true,
            stdout = """{"data":{"repository":{"mergeCommitAllowed":true,"squashMergeAllowed":true,"rebaseMergeAllowed":true,"viewerDefaultMergeMethod":"SQUASH","mergeQueue":null,"ref":null}}}""")
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 7))), stdout = IssueSamples.name(7, "Prices are slow"))
        loadStack(Samples.DETAILS_READY.replaceFirst(""""labels"""", closes + """"labels""""))
        gh.respond(listOf("api", "repos/acme/shop/stacks/12", "--hostname", "github.com"), exit = 1, stderr = "gh: Not Found (HTTP 404)\n")
        val merge = listOf("stack", "merge", "12", "--yes", "--squash")
        gh.respond(merge, stderr = "✓ Merged #11, #12 into main (abc1234)\n")
        val left = LeftOpenIssues.getInstance(project).also { it.waitMillis = 10 }
        inDialog<MergeStackDialog> { assertEquals(message("merge.issues.closes", "#7 Prices are slow"), textOf(it.onMerge)) }
        val panel = onEdt { StackPanel(project).also { Disposer.register(testRootDisposable, it) } }
        onEdt { StackFlows.mergeStack(project) }
        waitUntil("GitHub did not close it") { left.all.value.size == 1 }
        val text = message("merge.issues.close", "7")
        waitUntil({ "the banner: ${onEdt { texts(panel) }}" }) { onEdt { componentsOf(panel).any { it is javax.swing.JEditorPane && "#7 Prices are slow" in it.text } || texts(panel).any { "#7 Prices are slow" in it } } }
        val close = left.command(left.all.value.single())
        gh.respond(close)
        onEdt { left.close(left.all.value.single()) }
        waitUntil({ "$text: ${gh.writes()}" }) { left.all.value.isEmpty() && gh.writes() == listOf(merge, close) }
        awaitQuiet()
    }

    fun `test closing a stack can leave its issues to be done`() {
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 7))), stdout = IssueSamples.name(7, "Prices are slow"))
        loadStack()
        started.start(root, IssueSamples.URL, "Prices are slow", "feat/b")
        val leave = IssueCommands.edit(IssueSamples.URL, IssueChange(removePeople = listOf("@me")))
        val back = IssueCommands.setStatus(github, "I_7", "S1")
        val calls = listOf(listOf("stack", "unstack"), listOf("pr", "close", Samples.URL_B), listOf("pr", "close", Samples.URL_A), leave, back)
        calls.forEach { gh.respond(it) }
        inDialog<CloseStackDialog> { dialog -> assertFalse(dialog.backBox.isSelected || dialog.leaveBox.isSelected); dialog.backBox.doClick(); dialog.leaveBox.doClick() }
        onEdt { StackFlows.closeStack(project) }
        waitUntil({ "all is written: ${gh.writes()}" }) { gh.writes() == calls }
        assertEquals("its branch is not on GitHub: it stays, and is still for the issue", listOf("feat/b"), started.of(root).single().branches)
        awaitIdle()
        awaitQuiet()
    }

    // ---------------------------------------------------------------- what it is to others

    private fun other(number: Int) = IssueLink(number, "Other $number", "https://github.com/acme/shop/issues/$number", null, IssueState(true, null, null, null), "I_$number")
    private fun chain(own: Int?, others: Int?): String {
        fun parent(number: Int?) = if (number == null) "null" else """{"id":"I_$number","number":$number,"title":"Parent $number","url":"https://github.com/acme/shop/issues/$number","state":"OPEN","parent":null}"""
        return """{"data":{"r0":{"issue":{"parent":${parent(own)}}},"r1":{"issue":{"parent":${parent(others)}}}}}"""
    }

    fun `test a relation is refused when it would be a circle, and moving one is asked`() {
        gh.respond(IssueCommands.issue(github, 7), stdout = IssueSamples.issue())
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 5))), stdout = IssueSamples.name(5, "Slow API"))
        gh.respond(IssueCommands.chains("github.com", listOf(Reference(github, 7), Reference(github, 30))), stdout = chain(null, 7))
        gh.respond(IssueCommands.chains("github.com", listOf(Reference(github, 7), Reference(github, 31))), stdout = chain(null, 40))
        val page = page()
        fun take(relation: Relation, number: Int) = onEdt { page.choose("relations") { page.relations.take(relation, other(number), it) } }
        take(Relation.PARENT, 30)
        waitUntil({ "it says why: ${onEdt { page.problem }}" }) { onEdt { page.problem } == message("issue.relate.circle", "30", "7") }
        assertEquals(emptyList<Any>(), gh.writes())
        val move = IssueCommands.relate(github, "I_7", IssueSamples.URL, Relation.CHILD, "I_31", other(31).url, add = true, moves = true)
        val rule = gh.respond(move, hold = true)
        answerMessages(com.intellij.openapi.ui.Messages.OK)
        take(Relation.CHILD, 31)
        waitUntil("it is seen at once") { onEdt { "#31 Other 31" in texts(page) } }
        rule.release()
        waitUntil({ "it is written: ${gh.writes()}" }) { gh.writes() == listOf(move) }
        awaitQuiet()
    }

    fun `test a check of the description moves, and nothing is lost`() {
        gh.respond(IssueCommands.issue(github, 7), stdout = IssueSamples.issue())
        gh.respond(IssueCommands.references("github.com", listOf(Reference(github, 5))), stdout = IssueSamples.name(5, "Slow API"))
        fun text(body: String) = """{"data":{"node":{"title":"Prices are slow","body":"$body"}}}"""
        gh.respond(GhCommands.textOf(github, "I_7"), stdout = text("New words\\n\\n- [ ] one\\n- [x] two"), times = 1)
        gh.respond(GhCommands.textOf(github, "I_7"), stdout = text("All was deleted"))
        val edit = IssueCommands.editBody(IssueSamples.URL, "New words\n\n- [x] two\n- [ ] one")
        gh.respond(edit)
        val page = page()
        val task = com.upstack.stack.Tasks.of("- [ ] one\n- [x] two").first()
        onEdt { page.relations.apply(task, com.upstack.stack.TaskChange.Down) }
        waitUntil({ "it is written: ${gh.writes()}" }) { gh.writes() == listOf(edit) }
        awaitQuiet()
        onEdt { page.relations.apply(task, com.upstack.stack.TaskChange.Down) }
        waitUntil("it says that it is not there") { onEdt { page.problem } == message("issue.check.gone") }
        assertEquals(listOf(edit), gh.writes())
        awaitQuiet()
    }

    fun `test a stack is made of the sub-issues, in the order that is chosen`() {
        val children = """{"nodes":[${listOf(8 to "Cache", 9 to "Prices").joinToString(",") { (number, title) ->
            """{"id":"I_$number","number":$number,"title":"$title","url":"https://github.com/acme/shop/issues/$number","state":"OPEN"}""" }}]}"""
        val issue7 = requireNotNull(com.upstack.stack.Issue.parse(IssueSamples.issue().replace(Regex(""""subIssues":\{"nodes":\[.*]}"""), """"subIssues":$children""")))
        val init = listOf("stack", "init", "feat/prices-9", "feat/cache-8")
        val mine = listOf(9, 8).map { IssueCommands.edit("https://github.com/acme/shop/issues/$it", IssueChange(addPeople = listOf("@me"))) }
        (listOf(init) + mine).forEach { gh.respond(it) }
        inDialog<com.upstack.ui.issues.StackOfDialog> { dialog ->
            dialog.move(dialog.layers.first(), up = true)
            assertNull(dialog.doValidate()?.message, dialog.doValidate())
        }
        onEdt { IssueFlows(project).stackOf(issue, issue7) }
        waitUntil({ "all is written: ${gh.writes()}; ${describeNotifications()}" }) { gh.writes() == listOf(init) + mine }
        assertEquals(mapOf(7 to listOf("feat/prices-9", "feat/cache-8"), 8 to listOf("feat/cache-8"), 9 to listOf("feat/prices-9")),
            started.of(root).associate { it.reference!!.number to it.branches })
        awaitQuiet()
    }

    // ---------------------------------------------------------------- the cards

    fun `test a layer says which issues it closes`() {
        loadStack(Samples.DETAILS_READY.replaceFirst(""""labels"""", closes + """"labels""""))
        val panel = onEdt { StackPanel(project).also { Disposer.register(testRootDisposable, it) } }
        waitUntil("the layers are shown") { onEdt { panel.list.model.size > 2 } }
        onEdt {
            val list = panel.list
            val chips = (0 until list.model.size).map { at ->
                val cell = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(at), at, false, false)
                componentsOf(cell).filter(Chip::isIssues).map { (it as JLabel).text }.toList()
            }
            assertEquals("only the one that closes it", listOf(listOf("#7")), chips.filter { it.isNotEmpty() })
        }
        awaitQuiet()
    }

    // ---------------------------------------------------------------- the news

    fun `test what others do is told, and only once`() {
        fun answer(vararg comments: String) = """{"data":{"viewer":{"login":"me"},"search":{"nodes":[{"id":"I_7","number":7,"title":"Prices are slow","url":"${IssueSamples.URL}","state":"OPEN",
            "comments":{"nodes":[${comments.joinToString(",")}]},"timelineItems":{"nodes":[]}}]}}}"""
        val watched = IssueCommands.watched(github)
        gh.respond(watched, stdout = answer(), times = 1)
        gh.respond(watched, stdout = answer("""{"viewerDidAuthor":false,"createdAt":"2026-12-30T10:05:00Z","bodyText":"Yes","author":{"__typename":"User","login":"ana"}}"""))
        val watcher = IssueNewsWatcher.getInstance(project).also { it.now = { Instant.parse("2026-12-30T10:00:00Z") } }
        kotlinx.coroutines.runBlocking { repeat(3) { watcher.look() } }
        val told = awaitNotificationWith(message("issue.news.answered", "ana"))
        assertEquals("#7 Prices are slow", told.title)
        assertEquals(1, describeNotifications().split(message("issue.news.answered", "ana")).size - 1)
    }
}
