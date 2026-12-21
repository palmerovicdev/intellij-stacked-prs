package com.upstack.ui

import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.StackService

/** La ventana Stacks: la pila (pestana Stack) y los comandos ejecutados (pestana Log). */
class StackToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val service = StackService.getInstance(project)
        val contents = toolWindow.contentManager
        val factory = ContentFactory.getInstance()

        val panel = StackPanel(project)
        val stack = factory.createContent(panel, message("toolwindow.tab.stack"), false)
        stack.isCloseable = false
        stack.setDisposer(panel)
        contents.addContent(stack)

        val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).apply { setViewer(true) }.console
        val logPanel = SimpleToolWindowPanel(false, true).apply {
            setContent(console.component)
            val toolbar = ActionManager.getInstance()
                .createActionToolbar(LOG_TOOLBAR_PLACE, DefaultActionGroup(*console.createConsoleActions()), false)
            toolbar.targetComponent = console.component
            setToolbar(toolbar.component)
        }
        val log = factory.createContent(logPanel, message("toolwindow.tab.log"), false)
        log.isCloseable = false
        log.setDisposer {
            service.log.detach(console)
            Disposer.dispose(console)
        }
        service.log.attach(console)
        contents.addContent(log)

        // Keep Log at index 1: showLog() uses that position.
        val prsPanel = PullRequestsPanel(project)
        val prs = factory.createContent(prsPanel, message("toolwindow.tab.prs"), false)
        prs.isCloseable = false
        prs.setDisposer(prsPanel)
        contents.addContent(prs)
    }

    private companion object {
        const val LOG_TOOLBAR_PLACE = "UpstackLogToolbar"
    }
}

object StackToolWindow {

    const val ID = "Upstack"
    private val PR_URL = Key.create<String>("upstack.detail.pr.url")

    internal fun showPullRequest(project: Project, pr: OpenPullRequest, target: PrTarget) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
        openPullRequest(project, window.contentManager, pr, target)
    }

    /**
     * The tab of [pr]: the one it already has, or a new one. [replacing]: the tab it is opened from, when going through a
     * stack; the new one takes its place, so a stack does not leave a tab per layer.
     */
    internal fun openPullRequest(project: Project, contents: ContentManager, pr: OpenPullRequest, target: PrTarget, replacing: Content? = null) {
        val open = contents.contents.firstOrNull { it.getUserData(PR_URL) == pr.url }
        if (open != null) {
            contents.setSelectedContent(open, true)
        } else {
            lateinit var content: Content
            val panel = PullRequestDetailPanel(project, pr, target) { layer ->
                PrTarget.fromPullRequest(layer, target.onListChanged ?: {})?.let { openPullRequest(project, contents, layer, it, content) }
            }
            content = ContentFactory.getInstance().createContent(panel, "#${pr.number}", true)
            content.putUserData(PR_URL, pr.url)
            content.setDisposer(panel)
            content.preferredFocusableComponent = panel.focusComponent
            val index = replacing?.let(contents::getIndexOfContent) ?: -1
            if (index >= 0) contents.addContent(content, index) else contents.addContent(content)
            contents.setSelectedContent(content, true)
        }
        if (replacing != null && replacing !== open) contents.removeContent(replacing, true)
    }

    fun show(project: Project) {
        ToolWindowManager.getInstance(project).getToolWindow(ID)?.activate(null)
    }

    fun showLog(project: Project) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
        window.activate {
            val contents = window.contentManager
            contents.getContent(1)?.let(contents::setSelectedContent)
        }
    }
}
