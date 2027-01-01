package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.MergeMethod
import com.upstack.stack.ChecksState
import com.upstack.stack.GhCall
import com.upstack.stack.MergePlans
import com.upstack.stack.MergeSettings
import com.upstack.stack.OnMerge
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.ReviewDecision
import java.awt.BorderLayout
import javax.swing.ButtonGroup
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * *Merge…* of the Pull Requests list: what goes in, what GitHub may refuse, how, and the commands.
 * [layers]: from the bottom, the chosen one last. [calls]: what pressing the button runs.
 */
internal class MergePrDialog(
    project: Project,
    number: Int,
    private val trunk: String,
    internal val layers: List<OpenPullRequest>,
    stacked: Boolean,
    private val settings: MergeSettings?,
    lastMethod: MergeMethod?,
    private val calls: (Choice) -> List<GhCall>,
    /** What it does to the issues. */
    private val onMerge: OnMerge,
) : DialogWrapper(project) {

    /** [method]: null with a merge queue, which uses its own. */
    data class Choice(val method: MergeMethod?, val auto: Boolean)

    private val queue = settings?.usesMergeQueue == true
    internal val methods: Map<MergeMethod, JBRadioButton> = MergeMethod.entries.associateWith { method ->
        JBRadioButton(message("merge.method.${method.name.lowercase()}")).apply {
            isEnabled = settings == null || method in settings.allowed
        }
    }
    /** gh stack merge has no auto-merge, and a merge queue already waits. */
    internal val auto = JBCheckBox(message("merge.pr.auto")).apply { isVisible = !stacked && !queue }
    private val preview = CommandPreview()

    val choice: Choice
        get() = Choice(if (queue) null else methods.entries.first { it.value.isSelected }.key, auto.isVisible && auto.isSelected)

    init {
        title = message("merge.pr.title", number.toString())
        setOKButtonText(message(if (queue) "merge.ok.queue" else "merge.ok", layers.size))
        val group = ButtonGroup()
        methods.forEach { (method, button) ->
            group.add(button)
            button.showHelp(
                if (button.isEnabled) Help(message("help.merge.method.${method.name.lowercase()}"))
                else Help(message("help.merge.method.disallowed", button.text)),
            )
            button.addActionListener { update() }
        }
        methods.getValue(MergePlans.initialMethod(settings, lastMethod)).isSelected = true
        auto.showHelp(Help(message("help.merge.pr.auto"), listOf("gh pr merge URL --auto")))
        auto.addActionListener { update() }
        init()
        update()
    }

    override fun createCenterPanel(): JComponent {
        val included = layers.asReversed().map { WrappingText("#${it.number} ${it.title}", AllIcons.Vcs.Merge) }
        val notes = buildList {
            warnings().takeIf { it.isNotEmpty() }?.let { add(WrappingText(it, AllIcons.General.Warning)) }
            textOf(onMerge).takeIf { it.isNotEmpty() }?.let { add(WrappingText(it, IssueIcon(StackColors.READY))) }
            if (queue) add(WrappingText(message("merge.queue", trunk), AllIcons.General.Information))
            else if (settings == null) add(WrappingText(message("merge.settings.unknown"), AllIcons.General.Information))
        }
        val options: List<JComponent> = if (queue) emptyList() else methods.values.toList()
        val rows = listOf(WrappingText(message("merge.pr.intro", trunk))) + included + notes + options + auto + preview
        return column(*rows.toTypedArray()).apply { preferredSize = JBUI.size(520, preferredSize.height) }
    }

    /** What GitHub checks when merging and may not let through. */
    private fun warnings(): String {
        fun numbers(filter: (OpenPullRequest) -> Boolean) = layers.filter(filter).joinToString(", ") { "#${it.number}" }.ifEmpty { null }
        val parts = listOfNotNull(
            numbers { it.details?.review.let { review -> review != null && review != ReviewDecision.APPROVED } }
                ?.let { message("merge.warning.review", it) },
            numbers { it.details?.checks == ChecksState.FAILURE || it.details?.checks == ChecksState.PENDING }
                ?.let { message("merge.warning.checks", it) },
            numbers { it.details?.hasConflicts == true }?.let { message("merge.warning.conflicts", it) },
            numbers { it.details?.isBehind == true }?.let { message("merge.warning.behind", it, trunk) },
        )
        return if (parts.isEmpty()) "" else message("merge.warning", parts.joinToString(" "))
    }

    private fun update() {
        preview.show(calls(choice).map { it.args })
    }
}

/** *Close Pull Request…*: the confirmation, with an optional comment. */
internal class ClosePrDialog(project: Project, private val url: String, number: Int) : DialogWrapper(project) {
    internal val area = JBTextArea(5, 50).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = message("close.pr.comment.placeholder")
    }
    private val preview = CommandPreview()

    val comment: String get() = area.text.trim()

    init {
        title = message("close.pr.title", number.toString())
        setOKButtonText(message("close.pr.ok"))
        init()
        area.onChange(::update)
        update()
    }

    private fun update() {
        preview.show(listOf(GhCommands.closePr(url, if (comment.isEmpty()) null else "…")))
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(WrappingText(message("close.pr.intro")), BorderLayout.NORTH)
        add(JBScrollPane(area), BorderLayout.CENTER)
        add(preview, BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = area
}
