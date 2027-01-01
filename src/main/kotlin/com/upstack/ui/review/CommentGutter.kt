package com.upstack.ui.review

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.Disposer
import com.upstack.UpstackBundle.message
import com.upstack.ui.kit.Help
import javax.swing.Icon

/**
 * A *+* beside the line the mouse is on, as on GitHub, to comment on it, or on the selected lines when it is one of them.
 * Only where GitHub takes a comment: that there is one says so. Lines are chosen dragging over their numbers.
 */
internal class CommentGutter(
    private val editor: Editor, owner: Disposable,
    /** The lines, from 1, that a comment at this one would be on; null where there cannot be one. */
    private val linesAt: (Int) -> IntRange?,
    private val comment: (IntRange) -> Unit,
) {
    private var shown: RangeHighlighter? = null
    private var at: IntRange? = null

    init {
        editor.settings.isLineMarkerAreaShown = true
        editor.addEditorMouseMotionListener(object : EditorMouseMotionListener {
            override fun mouseMoved(event: EditorMouseEvent) = show(event.logicalPosition.line.takeIf { event.isOverText || event.area != null }?.plus(1))
        }, owner)
        editor.addEditorMouseListener(object : EditorMouseListener {
            override fun mouseExited(event: EditorMouseEvent) = show(null)
        }, owner)
        Disposer.register(owner, Disposable { shown = null })
    }

    /** [line]: the one the mouse is on, from 1. */
    internal fun show(line: Int?) {
        val lines = line?.takeIf { it in 1..editor.document.lineCount }?.let(linesAt)
        // The mark is on the line of the mouse, but what it does depends on what is selected.
        if (shown?.isValid == true && lines == at && line != null && editor.document.getLineNumber(shown!!.startOffset) == line - 1) return
        shown?.let { if (it.isValid) editor.markupModel.removeHighlighter(it) }
        shown = null
        at = lines
        if (line == null || lines == null) return
        shown = editor.markupModel.addLineHighlighter(line - 1, HighlighterLayer.LAST, null).apply { gutterIconRenderer = Plus(lines) { comment(lines) } }
    }

    internal val mark: GutterIconRenderer? get() = shown?.gutterIconRenderer

    private class Plus(private val lines: IntRange, private val run: () -> Unit) : GutterIconRenderer() {
        private val click = object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) = run()
        }

        override fun getIcon(): Icon = AllIcons.General.InlineAdd
        override fun getClickAction(): AnAction = click
        override fun isNavigateAction(): Boolean = true
        override fun getAlignment(): Alignment = Alignment.LEFT
        override fun getTooltipText(): String = Help(
            if (lines.first == lines.last) message("help.changes.gutter.line", lines.first.toString())
            else message("help.changes.gutter.lines", lines.first.toString(), lines.last.toString())).html
        override fun equals(other: Any?): Boolean = other is Plus && other.lines == lines
        override fun hashCode(): Int = lines.hashCode()
    }
}
