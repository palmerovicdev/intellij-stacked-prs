package com.upstack.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The checks, the changes or the conversations of a pull request. Whole, and without knowing where it is: in a tab of
 * the page of the pull request ([PullRequestDetailPanel]) or, for a layer of the stack, in a window of its own ([PrWindow]).
 */
internal abstract class PageView : JPanel(BorderLayout()), Disposable {
    abstract val refreshAction: Action

    /** What goes at the right of the buttons, and runs with Enter in a window. */
    open val mainAction: Action? = null

    abstract val focused: JComponent

    @Volatile
    var isDisposed = false
        private set

    /** What it reads: it stops when the view is closed. */
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun dispose() {
        isDisposed = true
        scope.cancel(null)
    }

    /** Touches its components, whatever dialog is open, and not after it closed: Dispatchers.EDT waits for modal dialogs. */
    protected fun onEdt(block: () -> Unit) =
        ApplicationManager.getApplication().invokeLater({ if (!isDisposed) block() }, ModalityState.any())

    /** In a tab there are no buttons of a window under it: they come with it. */
    fun withButtons(): JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(8, 12, 6, 12)
        add(this@PageView, BorderLayout.CENTER)
        val buttons = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(6)
            add(JButton(refreshAction).explained(), BorderLayout.WEST)
            mainAction?.let { add(JButton(it).explained(), BorderLayout.EAST) }
        }
        add(buttons, BorderLayout.SOUTH)
    }

    private fun JButton.explained(): JButton = apply { toolTipText = action.getValue(Action.SHORT_DESCRIPTION) as? String }

    /** An option of the view: [help] is what it says on hover. */
    protected open class ViewAction(name: String, help: Help?, private val run: () -> Unit) : AbstractAction(name) {
        init { help?.let { putValue(SHORT_DESCRIPTION, it.html) } }
        override fun actionPerformed(e: ActionEvent?) = run()
    }
}

/** What a [PageView] of a layer of the stack is in: not modal, and one of each kind for each pull request. */
internal class PrWindow(project: Project, title: String, private val sizeKey: String, val view: PageView) : DialogWrapper(project) {

    init {
        this.title = title
        // Not modal: Dispatchers.EDT without a modality waits for modal dialogs to close, and a
        // re-run goes through StackService.execute, which saves the documents on the EDT first.
        isModal = false
        isResizable = true
        setCancelButtonText(message("checks.close"))
        Disposer.register(disposable, view)
        init()
    }

    override fun createCenterPanel(): JComponent = view
    override fun createActions(): Array<Action> = listOfNotNull(view.mainAction, cancelAction).toTypedArray()
    override fun createLeftSideActions(): Array<Action> = arrayOf(view.refreshAction)
    override fun getDimensionServiceKey(): String = sizeKey
    override fun getPreferredFocusedComponent(): JComponent = view.focused

    companion object {
        private val OPEN = Key.create<MutableMap<String, PrWindow>>("upstack.pr.windows")

        /** The window of [url] of that kind: the one already open, brought to the front, or a new one. On the EDT. */
        fun show(project: Project, url: String, title: String, sizeKey: String, view: () -> PageView): PageView {
            val open = project.getUserData(OPEN) ?: HashMap<String, PrWindow>().also { project.putUserData(OPEN, it) }
            val key = "$sizeKey $url"
            open[key]?.takeUnless { it.isDisposed }?.let {
                it.toFront()
                return it.view
            }
            val window = PrWindow(project, title, sizeKey, view())
            open[key] = window
            Disposer.register(window.disposable) { open.remove(key, window) }
            window.show()
            return window.view
        }
    }
}
