package com.upstack.flow

import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.UiInterceptors
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBScrollPane
import com.upstack.UpstackBundle.message
import com.upstack.flow.OverviewSamples.answerPage
import com.upstack.flow.OverviewSamples.github
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.gh.GhReads
import com.upstack.gh.MergeMethod
import com.upstack.gh.ReviewVerdict
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestOverview
import com.upstack.ui.kit.CodeView
import com.upstack.ui.kit.PickDialog
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.componentsOf
import com.upstack.ui.page.MarkdownView
import com.upstack.ui.page.PullRequestEditors
import com.upstack.ui.pr.ChecksPanel
import com.upstack.ui.pr.MergePrDialog
import com.upstack.ui.pr.PageStatusBox
import com.upstack.ui.pr.PageTab
import com.upstack.ui.pr.PullRequestDetailPanel
import com.upstack.ui.pr.StatusPart
import com.upstack.ui.review.SubmitReviewDialog
import java.awt.Point
import java.awt.Rectangle
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.AbstractButton
import javax.swing.JLabel
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

/** The tab of a pull request: its page as on GitHub, what can be done from it and its refresh every 30 seconds. */
class PullRequestDetailFlowTest : FlowTestCase() {
    private val pr = OpenPullRequest(12, "Old title", Samples.URL_B, "feature/api", "main", false)
    private val listReads = AtomicInteger()

    override fun setUp() {
        super.setUp()
        com.upstack.stack.PullRequestChanges.listen(project, testRootDisposable) { listReads.incrementAndGet() }
    }
    private var watched = true

    private fun open(refreshMillis: Long = 600_000, timeoutMillis: Long = 60_000): PullRequestDetailPanel = onEdt {
        PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr)), refreshMillis, timeoutMillis).also {
            it.now = { Instant.parse("2026-12-21T13:00:00Z") }
            it.watched = { watched }
            Disposer.register(testRootDisposable, it)
        }
    }

    private fun loaded(refreshMillis: Long = 600_000): PullRequestDetailPanel =
        open(refreshMillis).also { panel -> waitUntil({ "the page is read: ${onEdt { panel.statusText }}" }) { onEdt { panel.isLoaded } } }

    private fun texts(panel: PullRequestDetailPanel): List<String> = onEdt {
        componentsOf(panel).mapNotNull {
            when (it) {
                is MarkdownView -> it.shownText
                is WrappingText -> it.text
                is CodeView -> it.text
                is JLabel -> it.text
                is AbstractButton -> it.text
                else -> null
            }
        }.filter { it.isNotBlank() }.toList()
    }

    private fun button(panel: PullRequestDetailPanel, text: String, index: Int = 0): AbstractButton =
        componentsOf(panel).filterIsInstance<AbstractButton>().filter { it.text == text }.toList().getOrNull(index) ?: error("no “$text”")

    private fun click(panel: PullRequestDetailPanel, text: String, index: Int = 0) {
        // What is written changes its button and enables it a moment later.
        waitUntil("“$text” can be pressed") { onEdt { componentsOf(panel).filterIsInstance<AbstractButton>().filter { it.text == text }.toList().getOrNull(index)?.let { it.isEnabled && it.isVisible } == true } }
        onEdt { button(panel, text, index).doClick() }
    }

    private fun tile(panel: PullRequestDetailPanel, part: StatusPart): PageStatusBox.Tile =
        componentsOf(panel).filterIsInstance<PageStatusBox.Tile>().first { it.part == part }

    private fun reads(): Int = gh.calls().count { it == GhCommands.pullRequestOverview(github, 12) }

    fun `test opening a pull request opens it in an editor tab`() {
        gh.answerPage()
        val target = requireNotNull(PrTarget.fromPullRequest(pr))
        val editors = editorManager()
        onEdt { PullRequestEditors.show(project, pr, target) }
        waitUntil("the editor tab opens") { onEdt { editors.openFiles.any { it.name == "#12" } } }
        val file = onEdt { editors.openFiles.single { it.name == "#12" } }
        val opened = onEdt { editors.getEditors(file) }
        assertEquals(1, opened.size)
        assertEquals("#12", opened.single().name)
        val panel = onEdt { opened.single().component as PullRequestDetailPanel }
        waitUntil("the page is read") { onEdt { panel.isLoaded } }
        assertEquals("the editor tab is selected", file, onEdt { editors.selectedFiles.single() })
        onEdt { editors.closeFile(file) }
        waitUntil("the page is disposed with its tab") { onEdt { Disposer.isDisposed(panel) } }
        awaitQuiet()
    }

    fun `test opening the same pull request again focuses its editor tab`() {
        gh.answerPage()
        val target = requireNotNull(PrTarget.fromPullRequest(pr))
        val editors = editorManager()
        onEdt { PullRequestEditors.show(project, pr, target) }
        waitUntil("the editor tab opens") { onEdt { editors.openFiles.any { it.name == "#12" } } }
        val file = onEdt { editors.openFiles.single { it.name == "#12" } }
        val editor = onEdt { editors.getEditors(file).single() }
        val panel = onEdt { editor.component as PullRequestDetailPanel }
        waitUntil("the page is read") { onEdt { panel.isLoaded } }
        onEdt { PullRequestEditors.show(project, pr, target) }
        assertEquals(1, onEdt { editors.openFiles.count { it.name == "#12" } })
        assertEquals("the same editor stays", editor, onEdt { editors.getEditors(file).single() })
        assertEquals(file, onEdt { editors.selectedFiles.single() })
        onEdt { editors.closeFile(file) }
        waitUntil("the page is disposed with its tab") { onEdt { Disposer.isDisposed(panel) } }
        awaitQuiet()
    }

    fun `test the page shows what the one of GitHub does`() {
        gh.answerPage()
        val panel = loaded()
        val shown = texts(panel)
        for (text in listOf(
            "API changes #12", "Open", "1/4", "opened 4 hours ago", "main", "feature/api", "+2,055 −2", "Submit Review…",
            "Approval required", "Request another review before this can merge.",
            "Last edited by carol 3 hours ago", "See this and #7", "First comment", "Automatic review", "Please rename this",
            "Maintainers", "backend", "Roadmap", "#5 Slow API", "slack", "2 participants",
            "Convert to draft", "Close pull request", "Archive pull request", "Lock conversation", "Assign yourself", "No milestone",
        )) assertTrue("“$text” in $shown", text in shown)
        assertEquals(listOf("2 passed", "1 unresolved", "1 still required"), onEdt { listOf(StatusPart.CHECKS, StatusPart.COMMENTS, StatusPart.APPROVALS).map { tile(panel, it).detail } })
        assertEquals("by date, comments and conversations together", listOf("IC1", "T2", "T1", "R1", "R2", "IC2"), onEdt { panel.shownItems })
        assertFalse("a resolved conversation starts closed", "Solved typo" in shown)
    }

    fun `test a tile opens what it counts and closes it again`() {
        gh.answerPage()
        val panel = loaded()
        onEdt { tile(panel, StatusPart.CHECKS).toggle() }
        var shown = texts(panel)
        for (text in listOf("1 skipped checks", "2 successful checks", "CI / test (pull_request)", "Successful in 13s", "— Nothing found", "Required")) assertTrue("“$text” in $shown", text in shown)
        click(panel, "2 successful checks")
        assertFalse("CI / test (pull_request)" in texts(panel))
        onEdt { tile(panel, StatusPart.CHECKS).toggle() }
        assertFalse("1 skipped checks" in texts(panel))
        onEdt { tile(panel, StatusPart.APPROVALS).toggle() }
        shown = texts(panel)
        for (text in listOf("has been requested to review", "approved these changes")) assertTrue("“$text” in $shown", text in shown)
    }

    fun `test who only commented is behind a link`() {
        gh.answerPage(overview = OverviewSamples.overview().replace(""""opinions":{"nodes":[{"state":"APPROVED","author":{"login":"bob"}}]}""", """"opinions":{"nodes":[]}"""))
        val panel = loaded()
        assertFalse("left a comment" in onEdt { tile(panel, StatusPart.APPROVALS).toggle(); texts(panel) })
        click(panel, "1 additional reviewer")
        assertTrue("left a comment" in texts(panel))
    }

    fun `test the merge button merges after its window and reads the page again`() {
        val merge = listOf("pr", "merge", Samples.URL_B, "--rebase")
        gh.answerPage(overview = OverviewSamples.overview(decision = "APPROVED", mergeState = "CLEAN"))
        gh.respond(GhCommands.pullRequestStack(github, 12), stdout = """{"data":{"repository":{"pullRequest":{"stack":null}}}}""")
        gh.respond(merge)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<MergePrDialog>(MergePrDialog::class.java) {
            override fun doIntercept(component: MergePrDialog) {
                component.methods.getValue(MergeMethod.REBASE).doClick()
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
        val panel = loaded()
        click(panel, "Merge pull request")
        waitUntil("the page and the list are told") { listReads.get() == 1 }
        assertEquals(1, gh.calls().count { it == merge })
        awaitQuiet()
    }

    fun `test with nothing to do from here the merge is off and says why`() {
        gh.answerPage(overview = OverviewSamples.overview(decision = "APPROVED", mergeState = "BLOCKED"))
        val panel = loaded()
        val merge = onEdt { button(panel, "Merge pull request") }
        assertFalse(onEdt { merge.isEnabled })
        assertTrue(onEdt { merge.toolTipText }, onEdt { merge.toolTipText }.contains("The rules of main do not let this merge yet."))
    }

    fun `test the big button of a draft marks it as ready for review`() {
        gh.answerPage(overview = OverviewSamples.overview(draft = true))
        val ready = GhCommands.markReady(Samples.URL_B)
        gh.respond(ready)
        val panel = loaded()
        assertFalse("one main button", "Merge pull request" in texts(panel))
        click(panel, "Mark ready for review")
        waitUntil("it is marked") { gh.writes() == listOf(ready) }
        awaitQuiet()
    }

    fun `test a merge made while the page is open says what comes next`() {
        val rules = gh.answerPage()
        val panel = loaded()
        rules[0].remove()
        gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview(state = "MERGED"))
        click(panel, message("checks.refresh"))
        waitUntil("it says so") { onEdt { panel.problem } == "Merged into main." }
        awaitQuiet()
    }

    fun `test without a session the page offers to log in`() {
        gh.respond(GhCommands.pullRequestOverview(github, 12), exit = 4, stderr = "To get started with GitHub CLI, please run:  gh auth login")
        val panel = open()
        waitUntil("it offers it") { onEdt { panel.problem }?.contains("is not signed in to github.com") == true }
        awaitQuiet()
    }

    fun `test a merged pull request has no merge button`() {
        gh.answerPage(overview = OverviewSamples.overview(state = "MERGED"))
        assertFalse("Merge pull request" in texts(loaded()))
    }

    fun `test the filters and the order`() {
        gh.answerPage()
        val panel = loaded()
        click(panel, "Unresolved 1")
        assertEquals(listOf("T1"), onEdt { panel.shownItems })
        click(panel, "Mine")
        assertEquals(listOf("T1", "IC2"), onEdt { panel.shownItems })
        click(panel, "All")
        click(panel, "Oldest first")
        assertEquals(listOf("IC2", "R2", "R1", "T1", "T2", "IC1"), onEdt { panel.shownItems })
    }

    fun `test it reads again on its own and keeps what is being written`() {
        val first = gh.answerPage()
        val panel = loaded(refreshMillis = 300)
        val area = onEdt { panel.replyArea("T1").also { it.text = "half a reply" } }
        onEdt { panel.composerArea.text = "half a comment"; tile(panel, StatusPart.CHECKS).toggle() }
        val kept = onEdt { componentsOf(panel).filterIsInstance<MarkdownView>().first { it.shownText == "First comment" } }
        first.forEach { it.remove() }
        gh.answerPage(
            overview = OverviewSamples.overview(title = "New title", comments = listOf(
                OverviewSamples.comment("IC1", "alice", "First comment", "2026-12-21T10:00:00Z"), OverviewSamples.comment("IC9", "bob", "Just now", "2026-12-21T12:59:00Z"))),
            checks = OverviewSamples.checks(OverviewSamples.run("test", "FAILURE", required = true)),
        )
        waitUntil({ "the new title shows: ${texts(panel)}" }) { "New title #12" in texts(panel) && "Checks failed" in texts(panel) }
        val shown = texts(panel)
        assertTrue("$shown", "Just now" in shown && "1 failing checks" in shown)
        assertFalse("My comment" in shown)
        onEdt {
            assertSame(area, panel.replyArea("T1"))
            assertEquals("half a reply", area.text)
            assertTrue(componentsOf(panel).any { it === area })
            assertEquals("half a comment", panel.composerArea.text)
            assertTrue("what did not change is not made again", componentsOf(panel).any { it === kept })
        }
    }

    private fun pulse(updated: String) = """{"data":{"repository":{"pullRequest":{"updatedAt":"$updated"}}}}"""
    private fun pulses() = gh.calls().count { it == GhCommands.pullRequestPulse(github, 12) }

    fun `test while nothing changes only the short question is asked`() {
        gh.answerPage()
        val same = gh.respond(GhCommands.pullRequestPulse(github, 12), stdout = pulse("1"))
        loaded(refreshMillis = 200)
        waitUntil("it asks several times") { pulses() >= 5 }
        assertEquals("only the first one: it asked the short question too", 1, reads())
        same.remove()
        gh.respond(GhCommands.pullRequestPulse(github, 12), stdout = pulse("2"))
        waitUntil("another answer reads everything again") { reads() == 2 }
    }

    /** As it opens for real, with the clock of the computer from the start. */
    private fun openNow(): PullRequestDetailPanel =
        onEdt { PullRequestDetailPanel(project, pr, requireNotNull(PrTarget.fromPullRequest(pr)), 600_000).also { Disposer.register(testRootDisposable, it) } }

    fun `test a tab opened again a moment later asks nothing, and after a write it is read again`() {
        gh.answerPage()
        gh.respond(GhCommands.pullRequestPulse(github, 12), stdout = pulse("1"))
        val first = openNow()
        waitUntil("it is read") { onEdt { first.isLoaded } }
        awaitQuiet()
        onEdt { Disposer.dispose(first) }
        val before = gh.calls().size
        val again = openNow()
        assertTrue(onEdt { again.isLoaded })
        assertTrue(onEdt { again.statusText }, onEdt { again.statusText }.startsWith("Updated at"))
        awaitQuiet()
        assertEquals("nothing is asked", before, gh.calls().size)
        onEdt { Disposer.dispose(again) }

        // Something was written from here, of another thing: the short question says that this one is the same.
        GhReads.getInstance(project).written()
        val third = openNow()
        waitUntil("the short question") { pulses() == 2 }
        awaitQuiet()
        assertEquals(1, reads())
        onEdt { Disposer.dispose(third) }

        // And of this one, with its tab closed: everything.
        com.upstack.stack.PullRequestChanges.tell(project, pr.url)
        openNow()
        waitUntil("it is read whole") { reads() == 2 }
    }

    fun `test the first read shows each part as it comes`() {
        val held = gh.respond(GhCommands.pullRequestChecks(github, 12), stdout = OverviewSamples.checks(OverviewSamples.run("test", "FAILURE", required = true)), hold = true)
        gh.answerPage()
        val panel = open()
        waitUntil("the page is there without its checks") { onEdt { panel.isShown } && "First comment" in texts(panel) && "Please rename this" in texts(panel) }
        assertFalse(onEdt { panel.isLoaded })
        assertTrue("it does not say yet that it can merge: ${texts(panel)}", "Reading the checks and the conversations" in texts(panel))
        assertEquals("Reading…", onEdt { tile(panel, StatusPart.CHECKS).detail })
        held.release()
        waitUntil("and then with them") { onEdt { panel.isLoaded } }
        assertEquals("1 failed", onEdt { tile(panel, StatusPart.CHECKS).detail })
    }

    fun `test the changes opened from the page do not ask for its conversations, nor twice for the same commits`() {
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"${"c".repeat(40)}"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.answerPage()
        val panel = loaded()
        awaitQuiet()
        fun count(args: List<String>) = gh.calls().count { it == args }
        assertEquals(1, count(GhCommands.reviewThreads(github, 12)))
        onEdt { panel.show(com.upstack.ui.pr.PageTab.CHANGES) }
        waitUntil("the files are read") { count(GhCommands.prFiles(github, 12)) == 1 }
        awaitQuiet()
        assertEquals("the page had them", 1, count(GhCommands.reviewThreads(github, 12)))
        onEdt { requireNotNull(panel.viewOf(com.upstack.ui.pr.PageTab.CHANGES)).refreshAction.actionPerformed(null) }
        waitUntil("the conversations are read again") { count(GhCommands.reviewThreads(github, 12)) == 2 }
        awaitQuiet()
        assertEquals("the commits are the same, and so are their files", 1, count(GhCommands.prFiles(github, 12)))
        assertEquals(1, count(GhCommands.prMergeBase(github, base, head)))
    }

    fun `test a page that nobody looks at asks nothing`() {
        gh.answerPage()
        watched = false
        loaded(refreshMillis = 100)
        Thread.sleep(800)
        assertEquals(1, reads())
        assertEquals("only the one that goes with the first read", 1, pulses())
        watched = true
        waitUntil("it goes on when it is looked at") { reads() >= 2 }
    }

    fun `test each open tab reads on its own and stops when it is closed`() {
        gh.answerPage()
        val one = loaded(refreshMillis = 300)
        val two = loaded(refreshMillis = 300)
        val start = reads()
        waitUntil("both go on") { reads() >= start + 4 }
        onEdt { Disposer.dispose(one); Disposer.dispose(two) }
        awaitQuiet()
        val after = reads()
        Thread.sleep(1_000)
        assertEquals(after, reads())
        assertEquals("only what is read once", 2, gh.calls().count { it == GhCommands.pullRequestProjects(github, 12) })
    }

    fun `test a refresh that fails keeps the page and says so`() {
        val rules = gh.answerPage()
        val panel = loaded()
        rules.first().remove()
        val failing = gh.respond(GhCommands.pullRequestOverview(github, 12), exit = 1, stderr = "Access denied")
        click(panel, message("checks.refresh"))
        waitUntil("the failure shows") { onEdt { panel.statusText }.contains("Access denied") }
        assertTrue("API changes #12" in texts(panel))
        failing.remove()
        gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview(title = "Back"))
        click(panel, message("checks.refresh"))
        waitUntil("it recovers") { "Back #12" in texts(panel) }
    }

    fun `test a first read that fails can be tried again`() {
        gh.respond(GhCommands.pullRequestOverview(github, 12), exit = 1, stderr = "Access denied", times = 1)
        gh.answerPage()
        val panel = open()
        waitUntil("the failure shows") { onEdt { panel.statusText }.contains("Access denied") }
        assertFalse(onEdt { panel.isLoaded })
        click(panel, message("checks.refresh"))
        waitUntil("it loads") { onEdt { panel.isLoaded } }
    }

    fun `test closing the tab and opening it again shows what was there while it reads`() {
        val rules = gh.answerPage()
        val first = loaded()
        onEdt { Disposer.dispose(first) }
        awaitQuiet()
        rules.forEach { it.remove() }
        val held = gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview(title = "New title"), hold = true)
        gh.answerPage()
        val again = open()
        assertTrue("before GitHub answers", onEdt { again.isLoaded })
        val shown = texts(again)
        for (text in listOf("API changes #12", "First comment", "Please rename this", "Maintainers", "Roadmap", "2 passed")) assertTrue("“$text” in $shown", text in shown)
        assertTrue(onEdt { again.statusText }, onEdt { again.statusText }.contains("Reading it again"))
        held.release()
        waitUntil("what changed meanwhile comes") { "New title #12" in texts(again) }
        assertFalse(onEdt { again.statusText }.contains("Reading it again"))
    }

    fun `test projects the login cannot read say how to`() {
        gh.respond(GhCommands.pullRequestProjects(github, 12), exit = 1, stderr = "Your token has not been granted the required scopes")
        gh.answerPage()
        val panel = loaded()
        assertTrue("${texts(panel)}", texts(panel).any { it.contains("gh auth refresh -s read:project") })
        assertFalse(onEdt { panel.statusText }.contains("scopes"))
    }

    fun `test closing the tab while it reads shows nothing`() {
        val held = gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview(), hold = true)
        gh.answerPage()
        val panel = open()
        waitUntil("it starts to read") { reads() == 1 }
        onEdt { Disposer.dispose(panel) }
        held.release()
        Thread.sleep(300)
        assertFalse(onEdt { panel.isLoaded })
    }

    fun `test commenting publishes it, empties the box and reads again`() {
        gh.answerPage()
        val command = GhCommands.commentOnPr(Samples.URL_B, "Looks good\n\nto me")
        gh.respond(command)
        val panel = loaded()
        assertFalse("nothing to publish yet", onEdt { button(panel, "Comment").isEnabled })
        val before = reads()
        onEdt { panel.composerArea.text = "Looks good\n\nto me\n" }
        click(panel, "Comment")
        waitUntil("the box is empty") { onEdt { panel.composerArea.text }.isEmpty() }
        waitUntil("it reads again") { reads() > before }
        assertEquals(listOf(command), gh.writes())
        assertEquals("the list reads again too", 1, listReads.get())
    }

    fun `test a comment GitHub refuses stays in the box`() {
        gh.answerPage()
        gh.respond(GhCommands.commentOnPr(Samples.URL_B, "Looks good"), exit = 1, stderr = "conversation is locked")
        val panel = loaded()
        onEdt { panel.composerArea.text = "Looks good" }
        click(panel, "Comment")
        waitUntil("it says why") { onEdt { panel.problem }?.contains("conversation is locked") == true }
        assertEquals("Looks good", onEdt { panel.composerArea.text })
        assertTrue(onEdt { button(panel, "Comment").isEnabled })
    }

    fun `test closing with a comment, and closing alone`() {
        gh.answerPage()
        val withComment = GhCommands.closePr(Samples.URL_B, "Not needed")
        gh.respond(withComment)
        gh.respond(GhCommands.closePr(Samples.URL_B, null))
        val panel = loaded()
        onEdt { panel.composerArea.text = "Not needed" }
        click(panel, "Close with Comment")
        waitUntil("it closes") { onEdt { panel.composerArea.text }.isEmpty() }
        awaitIdle()
        waitUntil("the button is back") { onEdt { button(panel, "Close pull request").isEnabled } }
        click(panel, "Close pull request")
        waitUntil("both ran") { gh.writes().size == 2 }
        assertEquals(listOf(withComment, GhCommands.closePr(Samples.URL_B, null)), gh.writes())
        awaitIdle()
    }

    fun `test a closed pull request can be reopened and not reviewed`() {
        gh.answerPage(overview = OverviewSamples.overview(state = "CLOSED"))
        gh.respond(GhCommands.reopenPr(Samples.URL_B))
        val panel = loaded()
        assertFalse("Submit Review…" in texts(panel))
        click(panel, "Reopen pull request")
        waitUntil("it reopens") { GhCommands.reopenPr(Samples.URL_B) in gh.writes() }
        awaitIdle()
    }

    fun `test replying to a conversation and resolving it`() {
        val rules = gh.answerPage()
        val reply = GhCommands.replyToThread(github, "T1", "Done\nin the last commit")
        val resolve = GhCommands.setThreadResolved(github, "T1", true)
        gh.respond(reply)
        gh.respond(resolve)
        val panel = loaded()
        onEdt { panel.replyArea("T1").text = "Done\nin the last commit" }
        click(panel, "Reply")
        waitUntil("the reply is published") { onEdt { panel.replyArea("T1").text }.isEmpty() }
        awaitIdle()
        waitUntil("the reply was read") { onEdt { button(panel, "Resolve").isEnabled } }
        rules[2].remove()
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = OverviewSamples.threads(resolvedFirst = true))
        click(panel, "Resolve")
        waitUntil({ "it closes: ${texts(panel)}" }) { "Unresolved 0" in texts(panel) && "Please rename this" !in texts(panel) }
        assertEquals(listOf(reply, resolve), gh.writes())
    }

    fun `test the options of the side run their command`() {
        gh.answerPage()
        val commands = listOf(
            "Assign yourself" to GhCommands.editAssignees(Samples.URL_B, listOf("@me"), emptyList()),
            "Archive pull request" to GhCommands.archivePr(github, "PR_1", true),
            "Lock conversation" to GhCommands.lockPr(Samples.URL_B, true),
            "Convert to draft" to GhCommands.markDraft(Samples.URL_B),
            "❤️ 2" to GhCommands.react(github, "PR_1", "HEART", false),
        )
        commands.forEach { gh.respond(it.second) }
        val panel = loaded()
        for ((text, command) in commands) {
            waitUntil("“$text” is ready") { onEdt { button(panel, text).isEnabled } }
            click(panel, text)
            waitUntil({ "“$text” ran: ${gh.writes()}" }) { command in gh.writes() }
            awaitIdle()
        }
    }

    private fun <T : DialogWrapper> onDialog(type: Class<T>, act: (T) -> Unit) =
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<T>(type) {
            override fun doIntercept(component: T) {
                Disposer.register(testRootDisposable, component.disposable)
                act(component)
            }
        })

    fun `test a review GitHub refuses is there again when it is opened`() {
        gh.answerPage()
        val command = GhCommands.reviewPr(Samples.URL_B, ReviewVerdict.REQUEST_CHANGES, "Rename it")
        gh.respond(command, exit = 1, stderr = "error connecting", times = 1)
        gh.respond(command)
        val panel = loaded()
        onDialog(SubmitReviewDialog::class.java) { dialog ->
            dialog.composer.text = "Rename it"
            dialog.verdicts.getValue(ReviewVerdict.REQUEST_CHANGES).doClick()
            dialog.close(DialogWrapper.OK_EXIT_CODE)
        }
        click(panel, "Submit Review…")
        waitUntil("it says why") { onEdt { panel.problem }?.contains("error connecting") == true }
        awaitIdle()
        val again = mutableListOf<Any>()
        onDialog(SubmitReviewDialog::class.java) { again += it.text; again += it.verdict; it.close(DialogWrapper.OK_EXIT_CODE) }
        click(panel, "Submit Review…")
        waitUntil("it is sent") { gh.writes().size == 2 }
        assertEquals(listOf<Any>("Rename it", ReviewVerdict.REQUEST_CHANGES), again)
        awaitIdle()
        waitUntil("the list reads again") { listReads.get() == 1 }
        onDialog(SubmitReviewDialog::class.java) { again += it.text; it.close(DialogWrapper.CANCEL_EXIT_CODE) }
        click(panel, "Submit Review…")
        waitUntil("it opens again") { onEdt { again.size } == 3 }
        assertEquals("once sent, it starts empty", "", again.last())
        awaitQuiet()
    }

    fun `test the title and the description are written over in their card, and stay until GitHub has them`() {
        val rules = gh.answerPage()
        val read = requireNotNull(PullRequestOverview.parse(OverviewSamples.overview()))
        val command = GhCommands.editPr(Samples.URL_B, null, read.title, "New text")
        gh.respond(command, exit = 1, stderr = "error connecting", times = 1)
        gh.respond(command)
        gh.respond(GhCommands.textOf(github, read.id), stdout = OverviewSamples.text(read.body, read.title))
        val panel = loaded()
        onEdt { panel.editDescription() }
        val editor = onEdt { panel.descriptionEditor!! }
        assertEquals(read.title to read.body.trim(), onEdt { editor.newTitle to editor.newBody })
        assertFalse("nothing to save yet", onEdt { button(panel, "Save").isEnabled })
        onEdt { editor.composer.text = "New text" }
        click(panel, "Save")
        waitUntil("it says why") { onEdt { panel.problem }?.contains("error connecting") == true }
        assertEquals("what was written is still there", "New text", onEdt { panel.descriptionEditor!!.newBody })
        awaitIdle()
        rules[0].remove()
        gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview().replace(kotlinx.serialization.json.JsonPrimitive(read.body).toString(), "\"New text\""))
        click(panel, "Save")
        waitUntil("the card shows it") { onEdt { panel.descriptionEditor } == null && "New text" in texts(panel) }
        assertEquals(listOf(command, command), gh.writes())
        waitUntil("the list reads again") { listReads.get() == 1 }
        awaitQuiet()
    }

    fun `test a comment is written over in its place, and cancelling leaves it as it was`() {
        gh.answerPage()
        val panel = loaded()
        onEdt { panel.edits.start(CommentKind.CODE, "C1", "Please rename this") }
        onEdt { panel.edits["C1"]!!.composer.text = "Please rename it" }
        assertTrue("its conversation has the editor", onEdt { componentsOf(panel).any { it === panel.edits["C1"] } })
        answerMessages(com.intellij.openapi.ui.Messages.NO)
        click(panel, "Cancel")
        assertEquals("it asks before losing it", "Please rename it", onEdt { panel.edits["C1"]?.newBody })
        answerMessages(com.intellij.openapi.ui.Messages.YES)
        click(panel, "Cancel")
        assertNull(onEdt { panel.edits["C1"] })
        assertEquals(emptyList<List<String>>(), gh.writes())
        val command = GhCommands.editComment(github, CommentKind.CODE, "C1", "Please rename it")
        gh.respond(command)
        gh.respond(GhCommands.textOf(github, "C1"), stdout = OverviewSamples.text("Please rename this"))
        onEdt { panel.edits.start(CommentKind.CODE, "C1", "Please rename this"); panel.edits["C1"]!!.composer.text = "Please rename it" }
        click(panel, "Save")
        waitUntil("it is saved and read again") { onEdt { panel.edits["C1"] } == null }
        assertEquals(listOf(command), gh.writes())
        waitUntil("the list reads again") { listReads.get() == 1 }
        awaitQuiet()
    }

    fun `test an issue is unlinked, and taken out of the description when it says it`() {
        gh.answerPage()
        fun body(text: String) = """{"data":{"repository":{"pr12":{"id":"PR_1","body":"$text"}}}}"""
        gh.respond(GhCommands.prBodies(github, listOf(12)), stdout = body("No word of it"), times = 1)
        gh.respond(GhCommands.prBodies(github, listOf(12)), stdout = body("Faster.\\n\\nFixes #5"))
        val unlink = com.upstack.gh.IssueCommands.tie(github, "I_5", "PR_1", false)
        val edit = GhCommands.editBody(Samples.URL_B, "Faster.")
        listOf(unlink, edit).forEach { gh.respond(it) }
        val panel = loaded()
        val issue = onEdt { panel.issuesShown.single() }
        onEdt { panel.unlinkIssue(issue) }
        waitUntil("by hand") { gh.writes() == listOf(unlink) }
        awaitQuiet()
        onEdt { panel.unlinkIssue(issue) }
        waitUntil("its text") { gh.writes() == listOf(unlink, edit) }
        awaitQuiet()
    }

    fun `test taking back the review asked of a team names it as gh does`() {
        gh.answerPage()
        val command = GhCommands.editReviewers(Samples.URL_B, emptyList(), listOf("acme/maintainers"))
        gh.respond(GhCommands.assignableUsers(github), stdout = USERS)
        gh.respond(command)
        val panel = loaded()
        onDialog(PickDialog::class.java) { it.pick("acme/maintainers", false); it.close(DialogWrapper.OK_EXIT_CODE) }
        onEdt { panel.editReviewers(); panel.editReviewers() }
        waitUntil("it is sent") { gh.writes() == listOf(command) }
        awaitIdle()
        awaitQuiet()
        assertEquals("a double click asks once", 1, gh.calls().count { it == GhCommands.assignableUsers(github) })
    }

    fun `test the labels are chosen from the ones the page shows, without asking for them again`() {
        gh.answerPage()
        val command = GhCommands.editLabels(Samples.URL_B, listOf("bug"), listOf("backend"))
        gh.respond(GhCommands.repoLabels(github), stdout = """[{"name":"backend","color":"00ff00","description":""},{"name":"bug","color":"ff0000","description":"It fails"}]""")
        gh.respond(command)
        val panel = loaded()
        onDialog(PickDialog::class.java) { it.pick("backend", false); it.pick("bug", true); it.close(DialogWrapper.OK_EXIT_CODE) }
        onEdt { panel.editLabels() }
        waitUntil("it is sent") { gh.writes().filter { it.first() == "pr" } == listOf(command) }
        awaitIdle()
        awaitQuiet()
        assertEquals("its labels are in the page already", 0, gh.calls().count { it == GhCommands.prLabels(Samples.URL_B) })
    }

    fun `test a conversation being answered stays open when someone resolves it`() {
        val rules = gh.answerPage()
        val panel = loaded()
        click(panel, "Unresolved 1")
        val area = onEdt { panel.replyArea("T1").also { it.text = "half a reply" } }
        rules[2].remove()
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = OverviewSamples.threads(resolvedFirst = true))
        click(panel, message("checks.refresh"))
        waitUntil("it is resolved") { "Unresolved 0" in texts(panel) }
        assertTrue(onEdt { componentsOf(panel).any { it === area } })
        assertEquals("half a reply", onEdt { area.text })
        awaitQuiet()
    }

    fun `test a refresh keeps the checks scrolled where they were`() {
        val rules = gh.answerPage(checks = OverviewSamples.checks(*Array(40) { OverviewSamples.run("job$it", "SUCCESS") }))
        val panel = loaded()
        fun layOut() = repeat(8) { componentsOf(panel).toList().forEach { it.invalidate() }; componentsOf(panel).toList().forEach { it.doLayout() } }
        fun scroll() = componentsOf(panel).filterIsInstance<JBScrollPane>().first { pane -> SwingUtilities.getAncestorOfClass(JBScrollPane::class.java, pane) != null && componentsOf(pane).any { it is AbstractButton && it.text == "CI / job1 (pull_request)" } }
        onEdt {
            tile(panel, StatusPart.CHECKS).toggle()
            panel.setSize(1000, 900)
            layOut()
            assertEquals("it opens at the first check", 0, scroll().viewport.viewPosition.y)
            scroll().viewport.viewPosition = Point(0, 300)
            assertEquals(300, scroll().viewport.viewPosition.y)
        }
        rules[1].remove()
        gh.respond(GhCommands.pullRequestChecks(github, 12), stdout = OverviewSamples.checks(*Array(41) { OverviewSamples.run("job$it", "SUCCESS") }))
        click(panel, message("checks.refresh"))
        waitUntil("the new check shows") { "41 successful checks" in texts(panel) }
        assertEquals(300, onEdt { layOut(); scroll().viewport.viewPosition.y })
        awaitQuiet()
    }

    fun `test what is quoted while a comment is sent is not lost`() {
        gh.answerPage()
        val held = gh.respond(GhCommands.commentOnPr(Samples.URL_B, "Looks good"), hold = true)
        val panel = loaded()
        onEdt { panel.composerArea.text = "Looks good" }
        click(panel, "Comment")
        waitUntil("it is being sent") { gh.writes().isNotEmpty() }
        onEdt { panel.quote("First comment") }
        held.release()
        waitUntil({ "only the quote is left: ${onEdt { panel.composerArea.text }}" }) { onEdt { panel.composerArea.text }.trim() == "> First comment" }
        awaitQuiet()
    }

    fun `test a read that never answers does not stop the ones after it`() {
        val held = gh.respond(GhCommands.pullRequestChecks(github, 12), stdout = OverviewSamples.NO_CHECKS, hold = true, times = 1)
        gh.answerPage()
        val panel = open(refreshMillis = 300, timeoutMillis = 1_500)
        waitUntil("it says so") { onEdt { panel.statusText }.contains(message("page.failed.timeout")) }
        held.release()
        waitUntil("it recovers") { onEdt { panel.isLoaded } }
        onEdt { Disposer.dispose(panel) }
        awaitQuiet()
    }

    fun `test closing the tab while it writes still refreshes the list`() {
        gh.answerPage()
        val held = gh.respond(GhCommands.closePr(Samples.URL_B, null), hold = true)
        val panel = loaded()
        click(panel, "Close pull request")
        waitUntil("it is closing") { gh.writes().isNotEmpty() }
        onEdt { Disposer.dispose(panel) }
        held.release()
        waitUntil("the list reads again") { listReads.get() == 1 }
        awaitIdle()
    }

    fun `test the details fold, give their room to the rest and stay folded`() {
        gh.answerPage()
        val panel = loaded()
        fun composerWidth(width: Int): Int = onEdt {
            panel.setSize(width, 900)
            repeat(8) { componentsOf(panel).toList().forEach { it.invalidate() }; componentsOf(panel).toList().forEach { it.doLayout() } }
            panel.composerArea.width
        }
        val before = composerWidth(1000)
        click(panel, "Details")
        val shown = texts(panel)
        assertFalse("$shown", "Reviewers" in shown || "Review requests" in shown || "Lock conversation" in shown)
        assertTrue("First comment" in shown)
        assertTrue("wide: the rest takes its column", composerWidth(1000) > before + 150)
        click(panel, message("checks.refresh"))
        awaitQuiet()
        assertFalse("a refresh does not open it", "Reviewers" in texts(panel))
        assertFalse("the next one opens the same", "Reviewers" in texts(loaded()))
        click(panel, "Details")
        assertTrue("Reviewers" in texts(panel) && "Review requests" in texts(panel))
        assertEquals(before, composerWidth(1000))
        awaitQuiet()
    }

    fun `test the page opens at its top, not at the caret of its boxes`() {
        gh.answerPage()
        val panel = loaded()
        onEdt {
            panel.setSize(700, 400)
            repeat(8) { componentsOf(panel).toList().forEach { it.invalidate() }; componentsOf(panel).toList().forEach { it.doLayout() } }
            val page = componentsOf(panel).filterIsInstance<JBScrollPane>().first().viewport
            // What Swing does with the caret of a text, also of one that nobody is writing in.
            val texts = componentsOf(panel).filterIsInstance<JTextComponent>().toList()
            assertTrue(panel.composerArea in texts && texts.any { it is MarkdownView } && texts.any { it is CodeView })
            for (area in texts) {
                area.scrollRectToVisible(Rectangle(0, 0, 1, area.height))
                assertEquals("${area.javaClass.name}: ${area.text}", 0, page.viewPosition.y)
            }
        }
        awaitQuiet()
    }

    fun `test the activity folds on its own`() {
        gh.answerPage()
        val panel = loaded()
        fun toggle() = onEdt { componentsOf(panel).filterIsInstance<ActionLink>().first { it.accessibleContext.accessibleName == "Show or hide: Activity" }.doClick() }
        toggle()
        var shown = texts(panel)
        assertTrue("$shown", "Review requests" !in shown && "Reviewers" in shown && "Activity (since marked ready for review)" in shown)
        toggle()
        shown = texts(panel)
        assertTrue("$shown", "Review requests" in shown)
        awaitQuiet()
    }

    fun `test every option says what it does`() {
        gh.answerPage()
        val panel = loaded()
        onEdt {
            tile(panel, StatusPart.CHECKS).toggle()
            val silent = componentsOf(panel).filter { it is ActionLink || it is javax.swing.JButton || it is javax.swing.JToggleButton }
                .map { it as AbstractButton }.filter { it.toolTipText.isNullOrBlank() && it.javaClass.name.startsWith("com.intellij.ui.components.ActionLink") || (it.toolTipText.isNullOrBlank() && it.text.isNotBlank()) }
                .map { it.text }.toList()
            assertEquals(emptyList<String>(), silent)
        }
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

    private companion object {
        const val USERS = """[{"data":{"repository":{"assignableUsers":{"nodes":[{"login":"bob"}],"pageInfo":{"hasNextPage":false,"endCursor":null}}}}}]"""
    }

    fun `test the page has its changes, checks and conversations in tabs, which read nothing until they are opened`() {
        gh.answerPage()
        val panel = open()
        waitUntil("the page is read") { onEdt { panel.isLoaded } }
        assertEquals(PageTab.OVERVIEW, onEdt { panel.tab })
        assertTrue(onEdt { PageTab.entries.drop(1).all { panel.viewOf(it) == null } })
        assertFalse(gh.calls().any { it == GhCommands.prFiles(github, 12) })
        onEdt { panel.show(PageTab.CHANGES) }
        assertEquals(PageTab.CHANGES, onEdt { panel.tab })
        waitUntil("the changes are read once they are opened") { gh.calls().any { it == GhCommands.prRevisions(Samples.URL_B) } }
        val before = gh.calls().size
        onEdt { panel.show(PageTab.CHECKS) }
        assertEquals("", onEdt { (panel.viewOf(PageTab.CHECKS) as ChecksPanel).let { if (it.isLoaded) "" else "not loaded: ${it.shownStatus}" } })
        assertFalse("the page had already read the checks", gh.calls().drop(before).any { it.take(2) == listOf("pr", "checks") })
        awaitQuiet()
    }
}
