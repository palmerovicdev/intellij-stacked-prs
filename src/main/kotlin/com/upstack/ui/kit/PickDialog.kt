package com.upstack.ui.kit

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBList
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
 * Picks among [choices]: several, or with [single] one or none. [commandOf]: what accepting runs; null: nothing yet.
 * [find]: what there is depends on what is written, and it is asked for. From the search box, up and down move through the list and Enter marks; with nothing found, Enter does nothing.
 */
internal class PickDialog(
    project: Project, title: String, choices: List<Choice>, private val before: Set<String>, private val single: Boolean,
    private val commandOf: ((Set<String>) -> List<String>)?, private val find: (suspend (String) -> List<Choice>)? = null,
) : DialogWrapper(project) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())
    private var finding: Job? = null
    internal var typingMs = 300L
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
                list.indexAt(e.point)?.let(::toggle)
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
        Disposer.register(disposable) { scope.cancel(null) }
        if (find != null) filter()
    }

    internal fun pick(name: String, value: Boolean) {
        if (single && value) picked.clear()
        if (value) picked += name else picked -= name
        list.repaint()
        update()
    }

    private fun toggle(index: Int): Boolean {
        val name = index.takeIf { it in 0 until model.size }?.let { model.getElementAt(it).name } ?: return false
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
        if (find != null) return look(find, query)
        model.replaceAll(all.filter { it.name.contains(query, ignoreCase = true) || it.description.contains(query, ignoreCase = true) })
        if (!model.isEmpty) list.selectedIndex = 0
    }

    /** What was found stays in sight until the other arrives. */
    private fun look(find: suspend (String) -> List<Choice>, query: String) {
        finding?.cancel(null)
        list.setPaintBusy(true)
        finding = scope.launch {
            if (query.isNotEmpty()) delay(typingMs)
            val found = find(query)
            model.replaceAll(found)
            list.setPaintBusy(false)
            if (!model.isEmpty) list.selectedIndex = 0
        }
    }

    private fun update() {
        val changed = picked != before
        isOKActionEnabled = changed
        changes.text = if (changed) ((picked - before).map { "+$it" } + (before - picked).map { "−$it" }).joinToString("  ") else message("page.pick.same")
        if (changed && commandOf != null) preview.show(listOf(commandOf(chosen))) else preview.text = ""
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

    companion object {
        /** Asks which of [all]. null when nothing changes. */
        suspend fun ask(
            project: Project, title: String, all: List<Choice>, before: Set<String>, single: Boolean,
            commandOf: ((Set<String>) -> List<String>)?, find: (suspend (String) -> List<Choice>)? = null,
        ): Set<String>? = withContext(Dispatchers.EDT) {
            val dialog = PickDialog(project, title, all, before, single, commandOf, find)
            dialog.show()
            dialog.chosen.takeIf { dialog.isOK && it != before }
        }
    }
}
