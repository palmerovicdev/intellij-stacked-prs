package com.upstack.ui.page

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.util.ui.JBUI
import com.upstack.ui.kit.Help
import com.upstack.ui.pr.PullRequestDetailPanel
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
 * The checks, the changes or the conversations of a pull request: a tab of its page ([PullRequestDetailPanel]).
 */
internal abstract class PageView : JPanel(BorderLayout()), Disposable {
    /** Reads it again, with *Refresh* of the page. */
    abstract val refreshAction: Action

    /** What goes at the right of the buttons. */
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

    /** With its button under it, if it has one. Refreshing is of the whole page. */
    fun withButtons(): JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(8, 12, 6, 12)
        add(this@PageView, BorderLayout.CENTER)
        mainAction?.let { action ->
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.emptyTop(6)
                add(JButton(action).explained(), BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        }
    }

    private fun JButton.explained(): JButton = apply { toolTipText = action.getValue(Action.SHORT_DESCRIPTION) as? String }

    /** An option of the view: [help] is what it says on hover. */
    protected open class ViewAction(name: String, help: Help?, private val run: () -> Unit) : AbstractAction(name) {
        init { help?.let { putValue(SHORT_DESCRIPTION, it.html) } }
        override fun actionPerformed(e: ActionEvent?) = run()
    }
}
