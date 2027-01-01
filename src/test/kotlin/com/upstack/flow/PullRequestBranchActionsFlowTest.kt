package com.upstack.flow

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.testFramework.TestActionEvent
import com.upstack.actions.PrTarget
import com.upstack.actions.PullRequestDataKeys
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrState
import com.upstack.stack.StackJson
import java.awt.datatransfer.DataFlavor

class PullRequestBranchActionsFlowTest : FlowTestCase() {

    private fun target(state: PrState = PrState.OPEN): PrTarget {
        val details = StackJson.parsePrDetails(Samples.DETAILS_TWO_LAYERS).getValue(12).copy(state = state)
        val pr = OpenPullRequest(12, details.title, Samples.URL_B, "feat/b", "feat/a", false, details = details)
        return requireNotNull(PrTarget.fromPullRequest(pr) {})
    }

    private fun event(id: String, target: PrTarget): AnActionEvent {
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target).build()
        return TestActionEvent.createTestEvent(ActionManager.getInstance().getAction(id), context)
    }

    private fun updated(id: String, target: PrTarget): AnActionEvent {
        val event = event(id, target)
        onEdt { ActionManager.getInstance().getAction(id).update(event) }
        return event
    }

    private fun currentBranch() = git("rev-parse", "--abbrev-ref", "HEAD").trim()

    fun `test copy branch puts the source branch of the pull request on the clipboard`() {
        val target = target()
        val event = updated("Upstack.CopyPrBranch", target)
        assertTrue(event.presentation.isVisible)
        assertTrue(event.presentation.isEnabled)
        onEdt { ActionManager.getInstance().getAction("Upstack.CopyPrBranch").actionPerformed(event) }
        assertEquals("feat/b", onEdt { CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor) })
    }

    fun `test check out branch switches to the source branch of the pull request`() {
        git("branch", "feat/b")
        val target = target()
        val event = updated("Upstack.CheckoutPrBranch", target)
        assertTrue(event.presentation.isVisible)
        assertTrue(event.presentation.isEnabled)
        assertTrue(event.presentation.description.orEmpty().isNotEmpty())
        onEdt { ActionManager.getInstance().getAction("Upstack.CheckoutPrBranch").actionPerformed(event) }
        waitUntil("branch checked out") { currentBranch() == "feat/b" }
    }

    fun `test check out branch is disabled when the branch is already checked out`() {
        git("checkout", "-b", "feat/b")
        repository.update()
        val event = updated("Upstack.CheckoutPrBranch", target())
        assertTrue(event.presentation.isVisible)
        assertFalse(event.presentation.isEnabled)
    }

    fun `test check out branch is offered only for an open pull request`() {
        assertFalse(updated("Upstack.CheckoutPrBranch", target(PrState.MERGED)).presentation.isVisible)
        assertFalse(updated("Upstack.CheckoutPrBranch", target(PrState.CLOSED)).presentation.isVisible)
        assertTrue(updated("Upstack.CopyPrBranch", target(PrState.MERGED)).presentation.isVisible)
    }

    fun `test the branch actions are in the list popup and not in the layer menu`() {
        val manager = ActionManager.getInstance()
        fun idsOf(menu: com.intellij.openapi.actionSystem.ActionGroup): List<String> = menu.getChildren(null)
            .flatMap { if (it is com.intellij.openapi.actionSystem.ActionGroup) idsOf(it) else listOfNotNull(manager.getId(it)) }
        fun ids(group: String) = idsOf(manager.getAction(group) as com.intellij.openapi.actionSystem.ActionGroup)
        assertTrue(ids("Upstack.PullRequest.Popup").containsAll(listOf("Upstack.CheckoutPrBranch", "Upstack.CopyPrBranch")))
        assertTrue(ids("Upstack.Layer.Popup").none { it == "Upstack.CheckoutPrBranch" || it == "Upstack.CopyPrBranch" })
    }
}
