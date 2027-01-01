package com.upstack.ui.kit

import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBList
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.stack.Completion
import java.awt.Dimension
import java.awt.Point
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * What can go on what is being written in [field], in a list under it. The keyboard stays in the field: the arrows move
 * through the list and Tab or Enter takes one. Nothing is chosen until then, so Enter still searches.
 */
internal class SearchSuggestions(private val field: SearchTextField, private val complete: (text: String, all: Boolean) -> List<Completion>) {
    private val model = CollectionListModel<Completion>()
    private val list = JBList(model).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        isFocusable = false
        background = JBUI.CurrentTheme.Popup.BACKGROUND
        cellRenderer = renderer()
    }
    private val scroll = ScrollPaneFactory.createScrollPane(list, true)
    private var popup: JBPopup? = null
    private var all = false
    /** Put by [take]: one that was finished offers nothing more until something is written. */
    private var quiet = false

    internal val shown: List<Completion> get() = model.items

    init {
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val index = list.locationToIndex(e.point)
                if (index >= 0) take(model.getElementAt(index))
            }
        })
        field.textEditor.apply {
            // Tab takes the first one; without a list it goes on as always.
            focusTraversalKeysEnabled = false
            addFocusListener(object : FocusAdapter() {
                override fun focusLost(e: FocusEvent) = this@SearchSuggestions.hide()
            })
        }
    }

    /** Looks again at what is written. The caret has moved once the change ends. */
    fun changed() = SwingUtilities.invokeLater {
        if (field.text.isEmpty()) all = false
        update()
    }

    fun update() {
        val text = field.text
        val found = if (quiet || field.textEditor.caretPosition != text.length) emptyList() else complete(text, all)
        if (found.isEmpty()) return hide()
        if (found == model.items && popup?.isVisible == true) return
        model.replaceAll(found)
        list.clearSelection()
        list.visibleRowCount = minOf(ROWS, found.size)
        if (!field.isShowing || !field.textEditor.isFocusOwner) return
        scroll.preferredSize = Dimension(field.width, list.preferredScrollableViewportSize.height + JBUI.scale(4))
        val open = popup?.takeIf { it.isVisible }
        if (open != null) return open.setSize(scroll.preferredSize)
        popup = JBPopupFactory.getInstance().createComponentPopupBuilder(scroll, null).setRequestFocus(false).setFocusable(false)
            .setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).setCancelKeyEnabled(false).createPopup().also { it.show(RelativePoint(field, Point(0, field.height))) }
    }

    fun hide() {
        model.removeAll()
        popup?.cancel()
        popup = null
    }

    /** Everything that can be written here, as with Ctrl+Space in the editor. */
    fun showAll() {
        quiet = false
        all = true
        update()
    }

    /** true: the key was for the list. */
    fun key(e: KeyEvent): Boolean {
        quiet = false
        when (e.keyCode) {
            KeyEvent.VK_DOWN -> if (model.isEmpty) showAll() else move(1)
            KeyEvent.VK_UP -> if (model.isEmpty) return false else move(-1)
            KeyEvent.VK_SPACE -> if (e.isControlDown) showAll() else return false
            KeyEvent.VK_ENTER -> take(list.selectedValue ?: return false)
            KeyEvent.VK_TAB -> when {
                e.isShiftDown -> field.textEditor.transferFocusBackward()
                model.isEmpty -> field.textEditor.transferFocus()
                else -> take(list.selectedValue ?: model.getElementAt(0))
            }
            KeyEvent.VK_ESCAPE -> if (model.isEmpty) return false else { quiet = true; hide() }
            else -> return false
        }
        e.consume()
        return true
    }

    private fun move(by: Int) {
        list.selectedIndex = (list.selectedIndex + by).coerceIn(0, model.size - 1)
        list.ensureIndexIsVisible(list.selectedIndex)
    }

    private fun take(one: Completion) {
        // After a name, its values; after a value there is nothing more to say of it.
        quiet = one.text.endsWith(" ")
        all = false
        hide()
        field.text = one.text
        field.textEditor.caretPosition = one.text.length
        update()
    }

    private fun renderer() = ListCellRenderer<Completion> { list, one, _, selected, _ ->
        val about = textLabel(one.about).apply { font = JBFont.small(); foreground = if (selected) RenderingUtil.getForeground(list, true) else NamedColorUtil.getInactiveTextColor() }
        val name = textLabel(one.shown, if (one.color.isEmpty()) null else DotsIcon.forLabel(one.color)).apply { foreground = RenderingUtil.getForeground(list, selected) }
        row(name, about).apply {
            isOpaque = true
            background = RenderingUtil.getBackground(list, selected)
            border = JBUI.Borders.empty(3, 8)
        }
    }

    private companion object {
        const val ROWS = 12
    }
}
