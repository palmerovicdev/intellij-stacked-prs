package com.upstack.flow

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.TestActionEvent
import com.intellij.ui.CollectionListModel
import com.intellij.ui.UiInterceptors
import com.upstack.gh.GhCommands
import com.upstack.gh.MergeMethod
import com.upstack.gh.ReviewVerdict
import com.upstack.settings.UpstackProjectSettings
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestDataKeys
import com.upstack.stack.PullRequestState
import com.upstack.stack.StackJson
import com.upstack.stack.StackPosition
import com.upstack.ui.kit.PickDialog
import com.upstack.ui.pr.ClosePrDialog
import com.upstack.ui.pr.EditPrDialog
import com.upstack.ui.pr.MergePrDialog
import com.upstack.ui.pr.PullRequestList
import com.upstack.ui.pr.PullRequestsPanel
import com.upstack.ui.review.SubmitReviewDialog
import java.awt.Component
import java.awt.Container
import java.util.concurrent.atomic.AtomicInteger

class PullRequestActionsFlowTest : FlowTestCase() {
    private val changes = AtomicInteger()

    override fun setUp() {
        super.setUp()
        com.upstack.stack.PullRequestChanges.listen(project, testRootDisposable) { changes.incrementAndGet() }
    }

    private fun target(draft: Boolean = false): PrTarget {
        val details = StackJson.parsePrDetails(Samples.DETAILS_TWO_LAYERS).getValue(12).copy(isDraft = draft)
        val pr = OpenPullRequest(12, details.title, Samples.URL_B, "feat/b", "feat/a", draft, details = details)
        return requireNotNull(PrTarget.fromPullRequest(pr))
    }

    private fun event(id: String, target: PrTarget): com.intellij.openapi.actionSystem.AnActionEvent {
        val action = ActionManager.getInstance().getAction(id)
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target).build()
        return TestActionEvent.createTestEvent(action, context)
    }

    fun `test list edit loads current title and body and refreshes after success`() {
        val target = target()
        val read = listOf("pr", "view", Samples.URL_B, "--json", "body")
        val edit = listOf("pr", "edit", Samples.URL_B, "--title", "Updated", "--body", "New body")
        gh.respond(read, stdout = "{\"body\":\"Old body\"}")
        gh.respond(edit)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<EditPrDialog>(EditPrDialog::class.java) {
            override fun doIntercept(component: EditPrDialog) {
                assertEquals("API", component.newTitle)
                assertEquals("Old body", component.editor.bodyArea.text)
                component.enterTitle("Updated")
                component.editor.bodyArea.text = "New body"
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
        val event = event("Upstack.EditTitle", target)
        val action = ActionManager.getInstance().getAction("Upstack.EditTitle")
        onEdt { action.update(event); assertTrue(event.presentation.isVisible); action.actionPerformed(event) }
        awaitNotificationWith(msg("op.title.done", 12, "Updated"))
        waitUntil("list refreshed") { changes.get() == 1 }
        assertTrue(gh.calls().contains(read))
        assertTrue(gh.calls().contains(edit))
    }

    fun `test draft action is available for list selection and refreshes on success`() {
        val target = target(draft = true)
        val ready = listOf("pr", "ready", Samples.URL_B)
        gh.respond(ready)
        val event = event("Upstack.MarkReady", target)
        val action = ActionManager.getInstance().getAction("Upstack.MarkReady")
        onEdt { action.update(event); assertTrue(event.presentation.isVisible); action.actionPerformed(event) }
        awaitNotificationWith(msg("op.ready.done", 12))
        waitUntil("list refreshed") { changes.get() == 1 }
        assertTrue(gh.calls().contains(ready))
    }

    fun `test list selection rejects a URL for a different pull request`() {
        assertNull(PrTarget.fromPullRequest(OpenPullRequest(99, "Title", Samples.URL_B, "branch", "main", false)))
    }

    /** The menu as it reads: `-` is a separator and a submenu lists what it holds. */
    private fun menu(group: String): List<String> {
        val manager = ActionManager.getInstance()
        return (manager.getAction(group) as ActionGroup).getChildren(null).map { child ->
            val id = manager.getId(child)
            when {
                child is com.intellij.openapi.actionSystem.Separator -> "-"
                child is ActionGroup -> "$id:" + menu(requireNotNull(id)).joinToString(",")
                else -> requireNotNull(id).removePrefix("Upstack.")
            }
        }
    }

    fun `test list popup goes from seeing to acting and keeps stack operations out`() {
        assertEquals(
            listOf(
                "ShowPr", "ReviewChanges", "Checks", "-",
                "MergePr", "SubmitReview", "-",
                "CheckoutPrBranch", "CheckoutStackFromPr", "-",
                "Upstack.PullRequest.Edit:EditTitle,EditLabels,EditReviewers,EditAssignees",
                "Upstack.PullRequest.Copy:CopyPrLink,CopyPrBranch,ReviewComments", "-",
                "OpenPr", "MarkReady", "MarkDraft", "ClosePr",
            ),
            menu("Upstack.PullRequest.Popup"),
        )
        val manager = ActionManager.getInstance()
        val layers = manager.getAction("Upstack.Layer.Popup") as ActionGroup
        assertTrue(layers.getChildren(null).mapNotNull(manager::getId).containsAll(listOf("Upstack.ShowLayerChanges", "Upstack.ReviewChanges")))
    }

    fun `test failure does not report a successful list change`() {
        val ready = listOf("pr", "ready", Samples.URL_B)
        gh.respond(ready, exit = 1, stderr = "Permission denied")
        val event = event("Upstack.MarkReady", target(draft = true))
        val action = ActionManager.getInstance().getAction("Upstack.MarkReady")
        onEdt { action.actionPerformed(event) }
        awaitNotificationWith(msg("operation.failed", msg("op.ready", 12)))
        awaitQuiet()
        assertEquals(0, changes.get())
    }

    fun `test labels are picked from the keyboard and only the difference is written`() {
        val edit = GhCommands.editLabels(Samples.URL_B, listOf("docs"), listOf("old"))
        gh.respond(GhCommands.repoLabels(github), stdout = """[{"name":"bug","color":"d73a4a","description":"It fails"},{"name":"docs","color":"","description":"Only words"}]""")
        gh.respond(GhCommands.prLabels(Samples.URL_B), stdout = """{"labels":[{"name":"bug"},{"name":"old"}]}""")
        gh.respond(edit)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<PickDialog>(PickDialog::class.java) {
            override fun doIntercept(component: PickDialog) {
                Disposer.register(testRootDisposable, component.disposable)
                fun press(key: Int) = component.search.textEditor.let { field ->
                    val event = java.awt.event.KeyEvent(field, java.awt.event.KeyEvent.KEY_PRESSED, 0, 0, key, java.awt.event.KeyEvent.CHAR_UNDEFINED)
                    field.keyListeners.forEach { it.keyPressed(event) }
                }
                fun listed() = (0 until component.list.model.size).map { component.list.model.getElementAt(it).name }
                assertEquals("one that the repository no longer has can be taken out", listOf("bug", "docs", "old"), listed())
                assertFalse("nothing changed yet", component.isOKActionEnabled)
                component.search.text = "only words"
                assertEquals("its description is searched too", listOf("docs"), listed())
                press(java.awt.event.KeyEvent.VK_ENTER)
                component.search.text = ""
                press(java.awt.event.KeyEvent.VK_DOWN); press(java.awt.event.KeyEvent.VK_DOWN); press(java.awt.event.KeyEvent.VK_ENTER)
                assertEquals(setOf("bug", "docs"), component.chosen)
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
        com.upstack.actions.PrFlows.editLabels(project, target())
        waitUntil("they are written") { changes.get() == 1 }
        assertEquals(listOf(edit), gh.calls().filter { "edit" in it })
    }

    fun `test selected list row supplies its target to menu data context`() {
        onEdt {
            val panel = PullRequestsPanel(project)
            Disposer.register(testRootDisposable, panel)
            fun descendants(component: Component): List<Component> =
                listOf(component) + ((component as? Container)?.components?.flatMap(::descendants) ?: emptyList())
            val list = descendants(panel).filterIsInstance<PullRequestList>().single()
            val details = StackJson.parsePrDetails(Samples.DETAILS_TWO_LAYERS).getValue(12)
            val pr = OpenPullRequest(12, details.title, Samples.URL_B, "feat/b", "feat/a", false, details = details)
            (list.model as CollectionListModel<OpenPullRequest>).replaceAll(listOf(pr))
            list.selectedIndex = 0
            val context = panel.selectionContext()
            val selected = PullRequestDataKeys.TARGET.getData(context)
            assertNotNull(selected)
            assertEquals(12, selected!!.number)
            assertEquals("API", selected.details?.title)
        }
    }

    // ---------------------------------------------------------------- merge, close and stacks from the list

    private fun card(draft: Boolean = false, stack: StackPosition? = null, state: PullRequestState = PullRequestState.OPEN): PrTarget {
        val details = StackJson.parsePrDetails(Samples.DETAILS_TWO_LAYERS).getValue(12).copy(isDraft = draft)
        val pr = OpenPullRequest(12, details.title, Samples.URL_B, "feat/b", "feat/a", draft, details = details, state = state, stack = stack)
        return requireNotNull(PrTarget.fromPullRequest(pr))
    }

    private fun run(id: String, target: PrTarget) {
        val event = event(id, target)
        val action = ActionManager.getInstance().getAction(id)
        onEdt { action.update(event); assertTrue(event.presentation.isEnabledAndVisible); action.actionPerformed(event) }
    }

    fun `test merge of a pull request in no stack runs gh pr merge with the chosen method`() {
        val merge = listOf("pr", "merge", Samples.URL_B, "--rebase", "--auto")
        readable(12, NOT_STACKED)
        gh.respond(merge)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<MergePrDialog>(MergePrDialog::class.java) {
            override fun doIntercept(component: MergePrDialog) {
                component.methods.getValue(MergeMethod.REBASE).doClick()
                component.auto.doClick()
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
        run("Upstack.MergePr", card())
        awaitNotificationWith(msg("op.merge.auto", "#12"))
        waitUntil("list refreshed") { changes.get() == 1 }
        assertTrue(gh.calls().contains(merge))
    }

    fun `test cancelling the merge window merges nothing`() {
        val seen = AtomicInteger()
        readable(12, NOT_STACKED)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<MergePrDialog>(MergePrDialog::class.java) {
            override fun doIntercept(component: MergePrDialog) {
                seen.incrementAndGet()
                component.close(DialogWrapper.CANCEL_EXIT_CODE)
            }
        })
        run("Upstack.MergePr", card())
        waitUntil("dialog shown") { seen.get() == 1 }
        awaitQuiet()
        assertFalse(gh.calls().any { it.take(2) == listOf("pr", "merge") })
        assertEquals(0, changes.get())
    }

    fun `test a draft cannot be merged`() {
        val event = event("Upstack.MergePr", card(draft = true))
        onEdt { ActionManager.getInstance().getAction("Upstack.MergePr").update(event) }
        assertTrue(event.presentation.isVisible)
        assertFalse(event.presentation.isEnabled)
    }

    fun `test a merged pull request offers no merge, review or close`() {
        val target = card(state = PullRequestState.MERGED)
        for (id in listOf("Upstack.MergePr", "Upstack.SubmitReview", "Upstack.ClosePr")) {
            val event = event(id, target)
            onEdt { ActionManager.getInstance().getAction(id).update(event) }
            assertFalse(id, event.presentation.isVisible)
        }
    }

    fun `test check out stack is only for a card in a stack`() {
        for ((stack, visible) in listOf(null to false, StackPosition(3, 2, 2) to true)) {
            val event = event("Upstack.CheckoutStackFromPr", card(stack = stack))
            onEdt { ActionManager.getInstance().getAction("Upstack.CheckoutStackFromPr").update(event) }
            assertEquals(visible, event.presentation.isVisible)
        }
    }

    fun `test close asks first and sends the comment`() {
        val close = listOf("pr", "close", Samples.URL_B, "--comment", "Superseded")
        gh.respond(close)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<ClosePrDialog>(ClosePrDialog::class.java) {
            override fun doIntercept(component: ClosePrDialog) {
                component.area.text = "Superseded"
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
        run("Upstack.ClosePr", card())
        awaitNotificationWith(msg("op.list.close.done", "12"))
        assertTrue(gh.calls().contains(close))
    }

    private val github = GitHubRepo("github.com", "acme", "shop")

    /** #13, the middle one of the stack 40 (#12, #13, #14) as GitHub lists it. */
    private fun middleCard(): PrTarget {
        val pr = OpenPullRequest(13, "PR 13", "https://github.com/acme/shop/pull/13", "feat/13", "main", false, stack = StackPosition(40, 3, 2))
        return requireNotNull(PrTarget.fromPullRequest(pr))
    }

    private fun readable(number: Int, stack: String) {
        gh.respond(GhCommands.pullRequestOverview(github, number), stdout = OverviewSamples.overview())
        gh.respond(GhCommands.pullRequestStack(github, number), stdout = stack)
    }

    private fun acceptMerge(seen: MutableList<Int>, stack: String = Samples.stack(12, 13, 14)) {
        readable(13, stack)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<MergePrDialog>(MergePrDialog::class.java) {
            override fun doIntercept(component: MergePrDialog) {
                assertFalse("gh stack merge has no auto-merge", component.auto.isVisible)
                seen += component.layers.map { it.number }
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
    }

    fun `test merge of a stacked pull request takes the ones below and not the ones above`() {
        val merge = listOf("stack", "merge", "13", "--yes", "--squash")
        val read = listOf("api", "repos/acme/shop/stacks/13", "--hostname", "github.com")
        UpstackProjectSettings.getInstance(project).mergeMethod = MergeMethod.SQUASH
        gh.respond(read, exit = 1, stderr = "gh: Not Found (HTTP 404)\n")
        gh.respond(merge, stderr = "Merged #12, #13 into main (abc1234)\n")
        val seen = mutableListOf<Int>()
        acceptMerge(seen)
        run("Upstack.MergePr", middleCard())
        awaitNotificationWith(msg("op.list.merge.done", "#12, #13", "main"))
        assertEquals(listOf(12, 13), seen)
        assertEquals(listOf(merge), gh.writes())
    }

    fun `test a stack with the same number as the pull request stops the merge`() {
        gh.respond(listOf("api", "repos/acme/shop/stacks/13", "--hostname", "github.com"), stdout = """{"pull_requests":[{"number":90},{"number":91}]}""")
        acceptMerge(mutableListOf())
        run("Upstack.MergePr", middleCard())
        awaitNotificationWith(msg("merge.number.taken", 13))
        awaitQuiet()
        assertEquals(emptyList<Any>(), gh.writes())
    }

    fun `test submit review reads the pull request and sends the verdict`() {
        val review = GhCommands.reviewPr(Samples.URL_B, ReviewVerdict.APPROVE, "")
        gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview())
        gh.respond(review)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<SubmitReviewDialog>(SubmitReviewDialog::class.java) {
            override fun doIntercept(component: SubmitReviewDialog) {
                component.verdicts.getValue(ReviewVerdict.APPROVE).doClick()
                component.close(DialogWrapper.OK_EXIT_CODE)
            }
        })
        run("Upstack.SubmitReview", card())
        awaitNotificationWith(msg("op.list.review.done", "12"))
        assertTrue(gh.calls().contains(review))
    }

    fun `test a card that does not know it is stacked never gets gh pr merge`() {
        gh.respond(GhCommands.pullRequestOverview(github, 13), stdout = OverviewSamples.overview())
        gh.respond(GhCommands.pullRequestStack(github, 13), stdout = Samples.stack(12, 13, 14))
        val seen = mutableListOf<Int>()
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<MergePrDialog>(MergePrDialog::class.java) {
            override fun doIntercept(component: MergePrDialog) {
                seen += component.layers.map { it.number }
                component.close(DialogWrapper.CANCEL_EXIT_CODE)
            }
        })
        val old = OpenPullRequest(13, "PR 13", "https://github.com/acme/shop/pull/13", "feat/13", "main", false)
        run("Upstack.MergePr", requireNotNull(PrTarget.fromPullRequest(old)))
        waitUntil("dialog shown") { seen.isNotEmpty() }
        assertEquals(listOf(12, 13), seen)
    }

    fun `test a layer GitHub does not list stops the merge before asking`() {
        // #12, below the chosen one, is not visible to this user.
        readable(13, Samples.stack(12, 13, 14).replace(Regex("\\{\"position\":1,.*?\\}\\},", RegexOption.DOT_MATCHES_ALL), ""))
        run("Upstack.MergePr", middleCard())
        awaitNotificationWith(msg("merge.pr.layers.missing", "13"))
        assertEquals(emptyList<Any>(), gh.writes())
    }

    fun `test a stack that changes while the window is open is not merged`() {
        gh.respond(GhCommands.pullRequestStack(github, 13), stdout = Samples.stack(12, 13, 14), times = 1)
        val seen = mutableListOf<Int>()
        acceptMerge(seen, stack = Samples.stack(11, 12, 13, 14))
        run("Upstack.MergePr", middleCard())
        awaitNotificationWith(msg("merge.pr.changed"))
        assertEquals(listOf(12, 13), seen)
        assertEquals(emptyList<Any>(), gh.writes())
    }

    private companion object {
        const val NOT_STACKED = """{"data":{"repository":{"pullRequest":{"stack":null}}}}"""
    }
}

