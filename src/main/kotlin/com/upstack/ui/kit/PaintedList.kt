package com.upstack.ui.kit

import com.intellij.ui.CollectionListModel
import com.intellij.ui.components.JBList
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JList
import javax.swing.SwingUtilities

/** A row of a list laid out as it is painted, and where in it the mouse is: its parts are painted, so a click is found here. */
internal class PaintedRow(val index: Int, val drawing: Component, val at: Point) {
    val under: Component? get() = SwingUtilities.getDeepestComponentAt(drawing, at.x, at.y)
}

/** The row under [point], or null outside them. */
internal fun <T> JList<T>.paintedRowAt(point: Point): PaintedRow? {
    val index = indexAt(point) ?: return null
    val bounds = getCellBounds(index, index)
    val drawing = cellRenderer.getListCellRendererComponent(this, model.getElementAt(index), index, isSelectedIndex(index), false)
    drawing.setBounds(0, 0, bounds.width, bounds.height)
    layOut(drawing)
    return PaintedRow(index, drawing, Point(point.x - bounds.x, point.y - bounds.y))
}

/** The index of the row under [point], or null: Swing gives the nearest one when there is none. */
internal fun JList<*>.indexAt(point: Point): Int? =
    locationToIndex(point).takeIf { it >= 0 && getCellBounds(it, it)?.contains(point) == true }

private fun layOut(component: Component) {
    if (component !is Container) return
    component.doLayout()
    component.components.forEach(::layOut)
}

/**
 * A list as wide as its window, whose rows wrap to that width and have parts that are pressed. `JList` keeps the heights
 * and does not know that the renderer wraps to another width: they are measured again when it changes.
 */
internal abstract class PaintedList<T : Any>(protected val rows: CollectionListModel<T>) : JBList<T>(rows) {
    private var measuredWidth = -1

    init {
        // The rows fit: the popup that shows a cut one whole is not needed.
        setExpandableItemsEnabled(false)
        toolTipText = ""
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val hand = isPressed(paintedRowAt(e.point)?.under)
                if (hand != (cursor.type == Cursor.HAND_CURSOR)) cursor = if (hand) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else null
            }
        })
    }

    /** A click on [part] of a row does something of its own. */
    protected open fun isPressed(part: Component?): Boolean = Chip.isPressed(part)

    override fun getScrollableTracksViewportWidth(): Boolean = true

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        if (width == measuredWidth) return
        measuredWidth = width
        rows.allContentsChanged()
    }

    fun rowAt(point: Point): T? = indexAt(point)?.let(model::getElementAt)

    /** The row under [point] if what is there [matches]. */
    protected fun rowAt(point: Point, matches: (Component?) -> Boolean): T? =
        paintedRowAt(point)?.takeIf { matches(it.under) }?.let { model.getElementAt(it.index) }
}
