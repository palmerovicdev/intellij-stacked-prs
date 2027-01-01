package com.upstack.ui.stack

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
import com.intellij.ui.content.ContentFactory
import com.upstack.UpstackBundle.message
import com.upstack.stack.StackService
import com.upstack.ui.issues.IssuesPanel
import com.upstack.ui.pr.PullRequestsPanel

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
        log.putUserData(StackToolWindow.LOG, true)
        log.setDisposer {
            service.log.detach(console)
            Disposer.dispose(console)
        }
        service.log.attach(console)
        contents.addContent(log)

        val prsPanel = PullRequestsPanel(project)
        val prs = factory.createContent(prsPanel, message("toolwindow.tab.prs"), false)
        prs.isCloseable = false
        prs.setDisposer(prsPanel)
        contents.addContent(prs)

        val issuesPanel = IssuesPanel(project)
        val issues = factory.createContent(issuesPanel, message("toolwindow.tab.issues"), false)
        issues.isCloseable = false
        issues.setDisposer(issuesPanel)
        contents.addContent(issues)
    }

    private companion object {
        const val LOG_TOOLBAR_PLACE = "UpstackLogToolbar"
    }
}

object StackToolWindow {

    const val ID = "Upstack"

    /** The tab of the log, wherever it is. */
    internal val LOG = Key.create<Boolean>("upstack.log.tab")

    fun show(project: Project) {
        ToolWindowManager.getInstance(project).getToolWindow(ID)?.activate(null)
    }

    /** The stack on screen, with the layer of [branch] chosen. */
    internal fun showLayer(project: Project, branch: String) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
        window.activate {
            val contents = window.contentManager
            val stack = contents.contents.firstOrNull { it.component is StackPanel } ?: return@activate
            contents.setSelectedContent(stack)
            (stack.component as StackPanel).select(branch)
        }
    }

    internal fun showIssues(project: Project) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
        window.activate { window.contentManager.run { contents.firstOrNull { it.component is IssuesPanel }?.let(::setSelectedContent) } }
    }

    fun showLog(project: Project) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
        window.activate {
            val contents = window.contentManager
            contents.contents.firstOrNull { it.getUserData(LOG) == true }?.let(contents::setSelectedContent)
        }
    }
}
