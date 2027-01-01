package com.upstack.ui.kit

import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.stack.HunkKind
import com.upstack.stack.HunkLine
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingConstants

private const val MIN_CODE_WIDTH = 80

/** The code a review conversation is on, in the review comments window and in the page of a pull request. */
internal fun codeBlock(lines: List<HunkLine>): JComponent {
    val view = CodeView(lines)
    return object : JBScrollPane(view, ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED) {
        // As tall as its lines, plus the scroll bar when a line is wider than the window.
        override fun getPreferredSize(): Dimension {
            val inner = view.preferredSize
            val bar = if (width > 0 && inner.width > viewport.width) horizontalScrollBar.preferredSize.height else 0
            return Dimension(JBUI.scale(MIN_CODE_WIDTH), inner.height + insets.top + insets.bottom + bar)
        }
    }.apply { border = IdeBorderFactory.createBorder() }
}

/**
 * Code with the colours of the IDE's diff: each line with its number and `+`/`-`, the added and
 * removed ones on their background and the commented ones marked on the left. Selectable.
 */
internal class CodeView(private val lines: List<HunkLine>) : JBTextArea() {
    private val scheme = EditorColorsManager.getInstance().globalScheme
    private val added: Color? = scheme.getAttributes(DiffColors.DIFF_INSERTED)?.backgroundColor
    private val removed: Color? = scheme.getAttributes(DiffColors.DIFF_DELETED)?.backgroundColor

    init {
        isEditable = false
        lineWrap = false
        isOpaque = false
        font = Font(scheme.editorFontName, Font.PLAIN, JBFont.small().size)
        foreground = scheme.defaultForeground
        border = JBUI.Borders.empty(4, 0)
        val width = lines.maxOfOrNull { (it.newLine ?: it.oldLine)?.toString()?.length ?: 0 } ?: 0
        text = lines.joinToString("\n") { line ->
            val number = (line.newLine ?: line.oldLine)?.toString().orEmpty()
            " ${number.padStart(width)} ${line.prefix} ${line.text}"
        }
    }

    // Its caret is not seen: it moves nothing unless its text is being selected.
    override fun scrollRectToVisible(rect: Rectangle) {
        if (isFocusOwner) super.scrollRectToVisible(rect)
    }

    override fun paintComponent(g: Graphics) {
        g.color = scheme.defaultBackground
        g.fillRect(0, 0, width, height)
        lines.forEachIndexed { index, line ->
            val y = insets.top + index * rowHeight
            val color = when (line.kind) {
                HunkKind.ADDED -> added
                HunkKind.REMOVED -> removed
                HunkKind.CONTEXT -> null
            }
            if (color != null) {
                g.color = color
                g.fillRect(0, y, width, rowHeight)
            }
            if (line.commented) {
                g.color = StackColors.WARNING
                g.fillRect(0, y, JBUI.scale(3), rowHeight)
            }
        }
        super.paintComponent(g)
    }
}

/** A column as wide as the view it scrolls in: comments wrap instead of widening the window. */
internal class Column : JPanel(VerticalLayout(JBUI.scale(8))), Scrollable {
    init {
        border = JBUI.Borders.empty(8, 12)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width
    override fun getScrollableTracksViewportWidth(): Boolean = true
    override fun getScrollableTracksViewportHeight(): Boolean = false
}
