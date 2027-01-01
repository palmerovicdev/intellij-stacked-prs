package com.upstack.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.CollectionListModel
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBList
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import java.awt.BorderLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/** Something to choose: a person, a team, a milestone or a label, which has a colour. */
internal data class Choice(val name: String, val color: String = "", val description: String = "")

/**
 * Picks among [choices]: several, or with [single] one or none. [commandOf]: what accepting runs.
 * From the search box, up and down move through the list and Enter marks; with nothing found, Enter does nothing.
 */
internal class PickDialog(
    project: Project, title: String, choices: List<Choice>, private val before: Set<String>, private val single: Boolean,
    private val commandOf: (Set<String>) -> List<String>,
) : DialogWrapper(project) {
    // What is there but is no longer offered is listed too, to take it out.
    private val all = (choices + before.filter { name -> choices.none { it.name == name } }.map { Choice(it) })
        .distinctBy { it.name }.sortedBy { it.name.lowercase() }
    private val picked = LinkedHashSet(before)
    private val model = CollectionListModel(all)
    internal val list = JBList(model)
    internal val search = SearchTextField(false)
    private val changes = textLabel("").apply { foreground = NamedColorUtil.getInactiveTextColor() }
    private val preview = CommandPreview()

    val chosen: Set<String> get() = picked.toSet()

    init {
        this.title = title
        setOKButtonText(message("page.pick.ok"))
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = renderer()
        list.emptyText.text = message("page.pick.empty")
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e)) return
                val index = list.locationToIndex(e.point)
                if (index >= 0 && list.getCellBounds(index, index)?.contains(e.point) == true) toggle(index)
            }
        })
        list.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_SPACE && toggle(list.selectedIndex)) e.consume()
            }
        })
        search.textEditor.onChange(::filter)
        // The focus stays in the search box.
        search.addKeyboardListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) = when (e.keyCode) {
                KeyEvent.VK_DOWN -> { move(1); e.consume() }
                KeyEvent.VK_UP -> { move(-1); e.consume() }
                KeyEvent.VK_ENTER -> if (e.modifiersEx == 0 && toggle(list.selectedIndex)) e.consume() else Unit
                else -> Unit
            }
        })
        init()
        update()
    }

    internal fun pick(name: String, value: Boolean) {
        if (single && value) picked.clear()
        if (value) picked += name else picked -= name
        list.repaint()
        update()
    }

    private fun toggle(index: Int): Boolean {
        val name = all.takeIf { index in 0 until model.size }?.let { model.getElementAt(index).name } ?: return false
        pick(name, name !in picked)
        return true
    }

    private fun move(by: Int) {
        if (model.isEmpty) return
        list.selectedIndex = (list.selectedIndex + by).coerceIn(0, model.size - 1)
        list.ensureIndexIsVisible(list.selectedIndex)
    }

    private fun filter() {
        val query = search.text.trim()
        model.replaceAll(all.filter { it.name.contains(query, ignoreCase = true) || it.description.contains(query, ignoreCase = true) })
        if (!model.isEmpty) list.selectedIndex = 0
    }

    private fun update() {
        val changed = picked != before
        isOKActionEnabled = changed
        changes.text = if (changed) ((picked - before).map { "+$it" } + (before - picked).map { "−$it" }).joinToString("  ") else message("page.pick.same")
        if (changed) preview.show(listOf(commandOf(chosen))) else preview.text = ""
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        add(search, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(list).apply { preferredSize = JBUI.size(420, 320) }, BorderLayout.CENTER)
        add(JPanel(BorderLayout(0, JBUI.scale(2))).apply {
            add(changes, BorderLayout.NORTH)
            add(preview, BorderLayout.SOUTH)
        }, BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = search.textEditor

    private fun renderer() = ListCellRenderer<Choice> { list, choice, _, selected, _ ->
        // The description in the middle: what does not fit ends in an ellipsis instead of being cut at the border.
        val content = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(if (choice.color.isEmpty()) textLabel(choice.name).apply { foreground = RenderingUtil.getForeground(list, selected) }
                else Chip.label(choice.name, choice.color), BorderLayout.WEST)
            if (choice.description.isNotEmpty()) add(textLabel(choice.description).apply {
                font = JBFont.small()
                foreground = if (selected) RenderingUtil.getForeground(list, true) else NamedColorUtil.getInactiveTextColor()
            }, BorderLayout.CENTER)
        }
        JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
            background = RenderingUtil.getBackground(list, selected)
            border = JBUI.Borders.empty(3, 4)
            add(JBCheckBox(null, choice.name in picked).apply { isOpaque = false }, BorderLayout.WEST)
            add(content, BorderLayout.CENTER)
        }
    }
}
