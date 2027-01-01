package com.upstack.ui.page

import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLink
import java.awt.BorderLayout
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

/**
 * Writes over a text in the place where it is read, without a window: *Write* and *Preview*, *Save* and *Cancel*. It lives
 * while it is open, so a refresh does not touch what is in it. [title]: the one of a pull request; null for a comment.
 */
internal class InlineEditor(
    repository: String?,
    private val title: String?,
    private val body: String,
    /** What saving runs. */
    private val commandOf: (title: String, body: String) -> List<String>,
    private val onSave: (InlineEditor) -> Unit,
    private val onCancel: () -> Unit,
    /** Shows what GitHub has next to what is written here. */
    private val compare: (theirs: String, mine: String) -> Unit,
    /** Other ways to write it, at the left of the buttons. */
    other: JComponent? = null,
) : JPanel(BorderLayout(0, JBUI.scale(6))) {
    /** What GitHub has. [title]: only of an issue or a pull request. */
    class Text(val title: String?, val body: String)

    val titleField = JBTextField(title.orEmpty())
    val composer = MarkdownComposer(message("page.compose.placeholder"), repository, body, rows = rowsOf(body))
    private val save = JButton(message("page.edit.ok")).apply { addActionListener { onSave(this@InlineEditor) } }
    private val cancel = JButton(message("page.edit.cancel")).apply {
        showHelp(Help(message("help.page.edit.cancel")))
        addActionListener { leave() }
    }
    /** What it starts from is not what GitHub has now. */
    private val stale = row(
        hint(message("page.edit.stale")).apply { foreground = StackColors.WARNING },
        textLink(message("page.edit.compare"), Help(message("help.page.edit.compare"))) { compare(whole(seen), if (title == null) newBody else "$newTitle\n\n$newBody") },
    ).apply { isVisible = false }
    /** What GitHub had the last time it was said here. */
    @Volatile
    private var seen = Text(title, body)
    private var busy = false

    val newTitle: String get() = titleField.text.trim()
    val newBody: String get() = composer.text.trim()
    val args: List<String> get() = commandOf(newTitle, newBody)
    val changed: Boolean get() = newBody != body.trim() || (title != null && newTitle != title.trim())

    init {
        isOpaque = false
        titleField.accessibleContext.accessibleName = message("page.edit.title.field")
        titleField.emptyText.text = message("page.edit.title.field")
        if (title != null) add(titleField, BorderLayout.NORTH)
        add(composer, BorderLayout.CENTER)
        add(column(stale, ends(row(*listOfNotNull(other).toTypedArray()), row(cancel, save))), BorderLayout.SOUTH)
        listOf(titleField, composer.area).forEach { field ->
            // Later: Swing's text area breaks if it is measured before it has taken in the change it announces.
            field.onChange { SwingUtilities.invokeLater(::update) }
            field.registerKeyboardAction({ if (save.isEnabled) save.doClick() }, PageConversation.SUBMIT, WHEN_FOCUSED)
            field.registerKeyboardAction({ if (cancel.isEnabled) leave() }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), WHEN_FOCUSED)
        }
        update()
    }

    /** What was written is not lost by a key: it asks first. */
    private fun leave() {
        if (changed && !MessageDialogBuilder.yesNo(message("page.edit.discard"), message("page.edit.discard.text"))
                .yesText(message("page.edit.discard.yes")).noText(message("page.edit.discard.no")).ask(this)) return
        onCancel()
    }

    private fun update() {
        // A comment without a text is taken away in another way, and a pull request needs its title.
        save.isEnabled = !busy && changed && (if (title == null) newBody.isNotEmpty() else newTitle.isNotEmpty())
        save.showHelp(Help(message("help.page.edit.save"), listOf(Help.gh(commandOf("TITLE", "BODY")))))
    }

    fun setBusy(value: Boolean) {
        busy = value
        cancel.isEnabled = !value
        composer.area.isEditable = !value
        titleField.isEditable = !value
        update()
    }

    private fun whole(text: Text): String = if (title == null) text.body else "${text.title.orEmpty()}\n\n${text.body}"

    private fun same(one: Text, other: Text): Boolean = one.body.lines().joinToString("\n").trim() == other.body.lines().joinToString("\n").trim() &&
        (title == null || one.title?.trim() == other.title?.trim())

    /** Saving over [now] loses nothing that was not said here. */
    fun expects(now: Text): Boolean = same(seen, now)

    /** GitHub says [now]. */
    fun onGitHub(now: Text) {
        seen = now
        stale.isVisible = !same(Text(title, body), now)
    }

    internal val isStale: Boolean get() = stale.isVisible

    fun start() {
        composer.area.caretPosition = 0
        (if (title != null) titleField else composer.area).requestFocusInWindow()
    }

    private companion object {
        /** Room for what it says, without taking the whole page. */
        fun rowsOf(text: String): Int = (text.lines().sumOf { 1 + it.length / 100 } + 1).coerceIn(5, 26)
    }
}

/** The comments that are being written over, each in its own place. */
internal class CommentEdits(
    private val host: ConversationHost,
    private val redraw: () -> Unit,
    /** Sends what the editor has and runs the last one once GitHub has it. */
    private val save: (id: String, editor: InlineEditor, done: () -> Unit) -> Unit,
) {
    private val open = HashMap<String, InlineEditor>()

    /** Which of [ids] are being written over: what shows them is made again when they are others. */
    fun among(ids: Collection<String>): Set<String> = ids.filterTo(HashSet()) { it in open }

    operator fun get(id: String): InlineEditor? = open[id]

    fun start(kind: CommentKind, id: String, body: String) {
        open.getOrPut(id) {
            InlineEditor(host.web, null, body, { _, text -> GhCommands.editComment(host.target.github, kind, id, text) },
                onSave = { editor -> save(id, editor) { open -= id } }, onCancel = { open -= id; redraw() }, compare = host::compare)
        }
        redraw()
        open[id]?.start()
    }
}
