package com.upstack.ui.review

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.components.JBRadioButton
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.ReviewVerdict
import com.upstack.stack.LineNote
import com.upstack.stack.PrTarget
import com.upstack.stack.ReviewDraft
import com.upstack.stack.ReviewNotes
import com.upstack.ui.kit.BannerSlot
import com.upstack.ui.kit.Choice
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.MarkdownComposer
import kotlinx.coroutines.suspendCancellableCoroutine
import java.awt.BorderLayout
import java.awt.Window
import javax.swing.Action
import javax.swing.ButtonGroup
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.coroutines.resume

/**
 * *Comment* on the lines of a change: it waits for the review, or it is sent by itself. [commandOf]: what sending it with
 * a text runs. [lines]: what the lines say, to suggest another thing; null where GitHub takes no suggestion.
 */
internal class LineCommentDialog(
    project: Project, repository: String?, place: String, draft: String, lines: List<String>?,
    /** It is one that waits already. */
    private val waiting: Boolean,
    private val commandOf: (String) -> List<String>,
) : DialogWrapper(project) {
    internal enum class Choice { KEEP, SEND, DISCARD }

    internal val composer = MarkdownComposer(message("page.compose.placeholder"), repository, draft, rows = 8)
    internal val suggest = textLink(message("changes.comment.suggest"),
        Help(message(if (lines == null) "help.changes.comment.suggest.old" else "help.changes.comment.suggest"))) { lines?.let(::suggest) }
    private val preview = CommandPreview()
    private val send = object : DialogWrapperExitAction(message("changes.comment.send"), SEND) {}.apply {
        putValue(Action.SHORT_DESCRIPTION, Help(message("help.changes.comment.send")).html)
    }
    private val discard = object : DialogWrapperExitAction(message("changes.comment.discard"), DISCARD) {}.apply {
        putValue(Action.SHORT_DESCRIPTION, Help(message("help.changes.comment.discard")).html)
    }
    val text: String get() = composer.text.trim()
    /** null: nothing. */
    val choice: Choice? get() = when (exitCode) {
        OK_EXIT_CODE -> Choice.KEEP
        SEND -> Choice.SEND
        DISCARD -> Choice.DISCARD
        else -> null
    }

    init {
        title = message("changes.comment.title", place)
        setOKButtonText(message(if (waiting) "changes.comment.save" else "changes.comment.add"))
        okAction.putValue(Action.SHORT_DESCRIPTION, Help(message("help.changes.comment.add")).html)
        suggest.autoHideOnDisable = false
        suggest.isEnabled = lines != null
        init()
        composer.area.onChange(::update)
        update()
    }

    /** The lines, in a block that GitHub shows as a change to them, to write over them. */
    private fun suggest(lines: List<String>) {
        val before = composer.area.text.trimEnd()
        val block = LineNote.suggestion(lines)
        composer.area.text = if (before.isEmpty()) block else "$before\n\n$block"
        // At the end of what there was, which is what one changes.
        composer.area.caretPosition = composer.area.text.lastIndexOf('\n')
        composer.area.requestFocusInWindow()
    }

    private fun update() {
        isOKActionEnabled = text.isNotEmpty()
        send.isEnabled = text.isNotEmpty()
        preview.show(listOf(commandOf(text.ifEmpty { "BODY" })))
    }

    override fun createActions(): Array<Action> = arrayOf(okAction, send, cancelAction)
    override fun createLeftSideActions(): Array<Action> = if (waiting) arrayOf(discard) else emptyArray()

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(ends(hint(message("changes.comment.hint")), suggest), BorderLayout.NORTH)
        add(composer, BorderLayout.CENTER)
        add(preview, BorderLayout.SOUTH)
        preferredSize = JBUI.size(660, 360)
    }
    override fun getPreferredFocusedComponent(): JComponent = composer.area

    internal companion object {
        const val SEND = NEXT_USER_EXIT_CODE
        const val DISCARD = NEXT_USER_EXIT_CODE + 1
    }
}

/**
 * *Submit review*: what it says and its verdict. GitHub lets nobody approve their own pull request. [id]: the one of the
 * pull request in GraphQL. The code can be read, and commented, while it is open: the comments on lines that wait go with it.
 */
internal class SubmitReviewDialog(
    private val project: Project, private val target: PrTarget, private val id: String, own: Boolean, draft: ReviewDraft? = null,
) : DialogWrapper(project) {
    internal val composer = MarkdownComposer(message("page.compose.placeholder"), with(target.github) { "https://$host/$owner/$name" }, draft?.text.orEmpty(), rows = 10)
    internal val verdicts = ReviewVerdict.entries.associateWith { JBRadioButton(message("page.review.${it.name.lowercase()}")) }
    private val preview = CommandPreview()
    private val banner = BannerSlot()

    /** The comments that go with it. A review is of one commit: the ones of an older one wait until their lines are looked for. */
    internal var notes: List<LineNote> = waiting()
        private set
    private val lost: List<LineNote> get() = notes.filter { it.lost }

    private fun waiting(): List<LineNote> = ReviewNotes.getInstance(project).of(target.url).let { all ->
        val commit = all.lastOrNull { !it.lost }?.commit
        all.filter { it.lost || it.commit == commit }
    }

    val verdict: ReviewVerdict get() = verdicts.entries.first { it.value.isSelected }.key
    val text: String get() = composer.text.trim()
    val args: List<String> get() = argsOf(verdict, text, notes)

    private fun argsOf(verdict: ReviewVerdict, text: String, notes: List<LineNote>): List<String> =
        // With a comment without its lines nothing is sent, and its commit is another one.
        if (notes.isEmpty() || lost.isNotEmpty()) GhCommands.reviewPr(target.url, verdict, text)
        else GhCommands.reviewLines(target.github, id, verdict, text, notes)

    /** What goes with the review, or what stops it. */
    internal val notesText: String get() = when {
        lost.isNotEmpty() -> message("page.review.notes.lost", lost.size, lost.joinToString(", ") { it.place })
        notes.isNotEmpty() -> message("page.review.notes", notes.size, notes.joinToString(", ") { it.place })
        else -> ""
    }

    init {
        title = message("page.review.title", target.number.toString())
        isModal = false
        setOKButtonText(message("page.review.ok"))
        val group = ButtonGroup()
        verdicts.forEach { (verdict, button) ->
            group.add(button)
            button.isEnabled = verdict == ReviewVerdict.COMMENT || !own
            button.showHelp(Help(message(if (button.isEnabled) "help.page.review.${verdict.name.lowercase()}" else "help.page.review.own"),
                listOf(Help.gh(GhCommands.reviewPr(target.url, verdict, "BODY")))))
            button.addActionListener { update() }
        }
        verdicts.getValue(draft?.verdict ?: ReviewVerdict.COMMENT).isSelected = true
        init()
        composer.area.onChange(::update)
        ReviewNotes.listen(project, target.url, disposable) {
            ApplicationManager.getApplication().invokeLater({ if (!isDisposed) { notes = waiting(); update() } }, ModalityState.any())
        }
        update()
    }

    /** Shows it and waits for its answer. It closes if nobody waits any more, as when the page does. */
    suspend fun ask(): Boolean = suspendCancellableCoroutine { answer ->
        Disposer.register(disposable) { if (answer.isActive) answer.resume(isOK) }
        answer.invokeOnCancellation {
            ApplicationManager.getApplication().invokeLater({ if (!isDisposed) close(CANCEL_EXIT_CODE) }, ModalityState.any())
        }
        show()
    }

    private fun update() {
        when {
            notes.isEmpty() -> banner.clear()
            notesText != banner.text -> banner.show(notesText, if (lost.isEmpty()) EditorNotificationPanel.Status.Info else EditorNotificationPanel.Status.Warning, dismiss = false)
        }
        // Only an approval can say nothing, or a review that says something of the lines.
        isOKActionEnabled = lost.isEmpty() && (verdict == ReviewVerdict.APPROVE || text.isNotEmpty() || notes.isNotEmpty())
        preview.show(listOf(argsOf(verdict, if (text.isEmpty()) "" else "…", notes.map { it.copy(body = "…") })))
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        preferredSize = JBUI.size(640, if (notes.isEmpty()) 380 else 460)
        add(banner, BorderLayout.NORTH)
        add(composer, BorderLayout.CENTER)
        add(column(*verdicts.values.toTypedArray(), preview), BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = composer.area

    internal companion object {
        /** The window of the pull request [url], if it is open: there is only one. */
        fun toFront(project: Project, url: String): Boolean {
            val open = Window.getWindows().firstNotNullOfOrNull { window ->
                (findInstance(window) as? SubmitReviewDialog)?.takeIf { it.isShowing && it.project == project && it.target.url == url }
            } ?: return false
            open.toFront()
            return true
        }
    }
}
