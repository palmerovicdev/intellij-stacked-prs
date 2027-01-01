package com.upstack.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.CheckBoxList
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.InlineBanner
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.gh.GhCommands
import com.upstack.gh.ReviewVerdict
import com.upstack.stack.LineNote
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import javax.swing.Action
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

/** A review that did not reach GitHub. */
internal class ReviewDraft(val verdict: ReviewVerdict, val text: String)

/**
 * *Submit review*: what it says and its verdict. GitHub lets nobody approve their own pull request. [id]: the one of the
 * pull request in GraphQL. [notes]: the comments on lines that waited, which go with it.
 */
internal class SubmitReviewDialog(
    project: Project, private val target: PrTarget, private val id: String, own: Boolean, private val notes: List<LineNote>, draft: ReviewDraft? = null,
) : DialogWrapper(project) {
    internal val composer = MarkdownComposer(message("page.compose.placeholder"), with(target.github) { "https://$host/$owner/$name" }, draft?.text.orEmpty(), rows = 10)
    internal val verdicts = ReviewVerdict.entries.associateWith { JBRadioButton(message("page.review.${it.name.lowercase()}")) }
    private val preview = CommandPreview()

    private val lost = notes.filter { it.lost }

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
        update()
    }

    private fun update() {
        // Only an approval can say nothing, or a review that says something of the lines.
        isOKActionEnabled = lost.isEmpty() && (verdict == ReviewVerdict.APPROVE || text.isNotEmpty() || notes.isNotEmpty())
        preview.show(listOf(argsOf(verdict, if (text.isEmpty()) "" else "…", notes.map { it.copy(body = "…") })))
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        preferredSize = JBUI.size(640, if (notes.isEmpty()) 380 else 460)
        if (notes.isNotEmpty()) add(InlineBanner(notesText, if (lost.isEmpty()) EditorNotificationPanel.Status.Info else EditorNotificationPanel.Status.Warning)
            .showCloseButton(false), BorderLayout.NORTH)
        add(composer, BorderLayout.CENTER)
        add(column(*verdicts.values.toTypedArray(), preview), BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = composer.area
}

/** Picks among [names]: several, or with [single] one or none. [commandOf]: what accepting runs. */
internal class PickDialog(
    project: Project, title: String, names: List<String>, private val before: Set<String>, private val single: Boolean,
    private val commandOf: (Set<String>) -> List<String>,
) : DialogWrapper(project) {
    // Someone who is there but is no longer offered is listed too, to take them out.
    private val all = (names + before).distinct().sortedBy { it.lowercase() }
    private val picked = LinkedHashSet(before)
    private val list = CheckBoxList<String>()
    private val search = SearchTextField(false)
    private val preview = CommandPreview()

    val chosen: Set<String> get() = picked.toSet()

    init {
        this.title = title
        setOKButtonText(message("page.pick.ok"))
        list.emptyText.text = message("page.pick.empty")
        list.setCheckBoxListListener { index, value -> list.getItemAt(index)?.let { pick(it, value) } }
        search.textEditor.onChange(::fill)
        init()
        fill()
        update()
    }

    internal fun pick(name: String, value: Boolean) {
        if (single && value) picked.clear()
        if (value) picked += name else picked -= name
        if (single) fill()
        update()
    }

    private fun fill() {
        val query = search.text.trim()
        list.clear()
        all.filter { it.contains(query, ignoreCase = true) }.forEach { list.addItem(it, it, it in picked) }
    }

    private fun update() {
        isOKActionEnabled = picked != before
        if (picked != before) preview.show(listOf(commandOf(chosen))) else preview.text = ""
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        add(search, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(list).apply { preferredSize = JBUI.size(380, 300) }, BorderLayout.CENTER)
        add(preview, BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = search.textEditor
}
