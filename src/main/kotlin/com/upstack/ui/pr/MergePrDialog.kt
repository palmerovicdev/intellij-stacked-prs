package com.upstack.ui.pr

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBRadioButton
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.MergeMethod
import com.upstack.stack.GhCall
import com.upstack.stack.MergeSettings
import com.upstack.stack.OnMerge
import com.upstack.stack.OpenPullRequest
import com.upstack.ui.issues.textOf
import com.upstack.ui.kit.Choice
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.IssueIcon
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.showHelp
import javax.swing.ButtonGroup
import javax.swing.JComponent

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

    private val ways = MergeMethods(settings, lastMethod) { update() }
    private val queue = ways.queue
    internal val methods: Map<MergeMethod, JBRadioButton> get() = ways.buttons
    /** gh stack merge has no auto-merge, and a merge queue already waits. */
    internal val auto = JBCheckBox(message("merge.pr.auto")).apply { isVisible = !stacked && !queue }
    private val preview = CommandPreview()

    val choice: Choice
        get() = Choice(ways.chosen, auto.isVisible && auto.isSelected)

    init {
        title = message("merge.pr.title", number.toString())
        setOKButtonText(message(if (queue) "merge.ok.queue" else "merge.ok", layers.size))
        ButtonGroup().let { group -> methods.values.forEach(group::add) }
        auto.showHelp(Help(message("help.merge.pr.auto"), listOf("gh pr merge URL --auto")))
        auto.addActionListener { update() }
        init()
        update()
    }

    override fun createCenterPanel(): JComponent {
        val included = layers.asReversed().map { WrappingText("#${it.number} ${it.title}", AllIcons.Vcs.Merge) }
        val notes = buildList {
            mergeWarnings(layers.map { it.number to it.details }, trunk).takeIf { it.isNotEmpty() }?.let { add(WrappingText(it, AllIcons.General.Warning)) }
            textOf(onMerge).takeIf { it.isNotEmpty() }?.let { add(WrappingText(it, IssueIcon(StackColors.READY))) }
            if (queue) add(WrappingText(message("merge.queue", trunk), AllIcons.General.Information))
            else if (settings == null) add(WrappingText(message("merge.settings.unknown"), AllIcons.General.Information))
        }
        val options: List<JComponent> = if (queue) emptyList() else methods.values.toList()
        val rows = listOf(WrappingText(message("merge.pr.intro", trunk))) + included + notes + options + auto + preview
        return column(*rows.toTypedArray()).apply { preferredSize = JBUI.size(520, preferredSize.height) }
    }

    private fun update() {
        ways.showHelp { method -> calls(choice.copy(method = method)).map { Help.gh(it.args) } }
        preview.show(calls(choice).map { it.args })
    }
}
