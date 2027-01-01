package com.upstack.ui.page

import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.ui.kit.ChoiceButton
import com.upstack.ui.kit.Column
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.PageTextArea
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLink
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import javax.swing.ButtonGroup
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/** *Write* and *Preview*, as the box where GitHub writes a comment, with the buttons that put the Markdown in. */
internal class MarkdownComposer(placeholder: String, private val repository: String?, initial: String = "", rows: Int = 5) : JPanel(BorderLayout(0, JBUI.scale(4))) {
    val area = PageTextArea(initial, rows, 20).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = placeholder
        accessibleContext.accessibleName = placeholder
        margin = JBUI.insets(6)
    }
    private val cards = JPanel(CardLayout())
    private val shown = JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(6) }
    private val write = ChoiceButton(message("page.compose.write"), true)
    private val preview = ChoiceButton(message("page.compose.preview"))

    var text: String
        get() = area.text
        set(value) {
            area.text = value
            // The preview would still show what was there.
            write.isSelected = true
            show(WRITE)
        }

    init {
        isOpaque = false
        ButtonGroup().apply { add(write); add(preview) }
        write.showHelp(Help(message("help.page.compose.write")))
        preview.showHelp(Help(message("help.page.compose.preview")))
        write.addActionListener { show(WRITE) }
        preview.addActionListener {
            shown.removeAll()
            shown.add(if (text.isBlank()) hint(message("page.compose.nothing")) else MarkdownView(text, repository), BorderLayout.CENTER)
            show(PREVIEW)
        }
        val height = area.preferredScrollableViewportSize.height + JBUI.scale(12)
        fun scroll(view: JComponent) = JBScrollPane(view, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER)
            .apply { preferredSize = Dimension(JBUI.scale(80), height) }
        cards.add(scroll(area), WRITE)
        cards.add(scroll(Column().apply { add(shown) }), PREVIEW)
        val tools = WrapRow(write, preview)
        listOf(
            Tool("H", "heading") { lines("### ") },
            Tool("B", "bold") { around("**", "**") },
            Tool("I", "italic") { around("_", "_") },
            Tool("❝", "quote") { lines("> ") },
            Tool("<>", "code") { if ('\n' in area.selectedText.orEmpty()) around("```\n", "\n```") else around("`", "`") },
            Tool("🔗", "link") { around("[", "](url)") },
            Tool("•", "list") { lines("- ") },
            Tool("1.", "numbered") { lines("1. ") },
            Tool("☑", "tasks") { lines("- [ ] ") },
        ).forEach { tool ->
            tools.add(textLink(tool.label, Help(message("help.page.compose.${tool.key}"))) {
                if (!area.isEditable) return@textLink
                if (!write.isSelected) write.doClick()
                tool.run()
                area.requestFocusInWindow()
            }.apply { font = JBFont.label().asBold(); border = JBUI.Borders.empty(0, 3) })
        }
        add(tools, BorderLayout.NORTH)
        add(cards, BorderLayout.CENTER)
    }

    /** Puts [quoted] at the end as a quote, to answer under it. */
    fun quote(quoted: String) {
        if (!write.isSelected) write.doClick()
        appendQuote(area, quoted)
    }

    private class Tool(val label: String, val key: String, val run: () -> Unit)

    private fun show(card: String) = (cards.layout as CardLayout).show(cards, card)

    private fun around(before: String, after: String) {
        val chosen = area.selectedText.orEmpty()
        val start = area.selectionStart
        area.replaceSelection(before + chosen + after)
        area.select(start + before.length, start + before.length + chosen.length)
    }

    /** [prefix] before each line of the selection, or before the line of the caret. */
    private fun lines(prefix: String) {
        val first = area.getLineOfOffset(area.selectionStart)
        val last = area.getLineOfOffset(area.selectionEnd)
        for (line in last downTo first) area.insert(prefix, area.getLineStartOffset(line))
    }

    private companion object {
        const val WRITE = "write"
        const val PREVIEW = "preview"
    }
}

internal fun appendQuote(area: JBTextArea, quoted: String) {
    val quote = quoted.trim().lines().joinToString("\n") { "> $it" }
    area.text = listOf(area.text.trimEnd(), quote).filter { it.isNotEmpty() }.joinToString("\n\n") + "\n\n"
    area.caretPosition = area.text.length
    area.requestFocusInWindow()
}

/** What was written after [sent] was sent: GitHub has the rest. */
internal fun afterSending(text: String, sent: String): String =
    text.trimStart().let { if (it.startsWith(sent.trim())) it.removePrefix(sent.trim()).trimStart() else text }
