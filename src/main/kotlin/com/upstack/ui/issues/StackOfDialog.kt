package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.stack.Issue
import com.upstack.stack.IssueBranches
import com.upstack.stack.IssueLink
import com.upstack.stack.Plan
import com.upstack.stack.StackPlans
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.stack.BaseOption
import com.upstack.ui.stack.baseCombo
import com.upstack.ui.stack.branchProblemText
import git4idea.repo.GitRepository
import javax.swing.JComponent

/** A stack from the sub-issues of [issue]: which ones, in which order, and a layer for each. [leave]: what is checked out before. */
internal class StackOfDialog(project: Project, private val issue: Issue, private val repository: GitRepository, private val leave: String?) : DialogWrapper(project) {
    /** A sub-issue that may be a layer. */
    inner class Layer(val link: IssueLink) {
        val wanted = JBCheckBox(link.named, true).apply { addActionListener { update() } }
        val name = JBTextField(IssueBranches.propose(link.title, link.number, "feat/"), 32).apply {
            accessibleContext.accessibleName = message("issue.stack.branch", link.named)
            onChange(::update)
        }
        val branch: String get() = name.text.trim()
    }

    /** From the bottom of the stack, as the sub-issues are. */
    private var all: List<Layer> = issue.children.filter { it.state.open }.map { Layer(it) }
    val layers: List<Layer> get() = all.filter { it.wanted.isSelected }
    private val rows = column(gap = 8)
    private val base = baseCombo(repository, all.first().name) { update() }
    internal val closesBox = JBCheckBox(message("issue.stack.closes"), true)
    internal val assignBox = JBCheckBox(message("issue.stack.assign"), true)
    private val preview = CommandPreview()

    val plan: Plan get() = StackPlans.init(layers.map { it.branch.ifEmpty { "…" } }, (base.selectedItem as? BaseOption)?.branch, emptyMap())

    init {
        title = message("issue.stack.title", issue.row.number.toString())
        setOKButtonText(message("issue.stack.ok"))
        closesBox.showHelp(Help(message("help.issue.stack.closes")))
        assignBox.showHelp(Help(message("help.issue.assign.self"), listOf(Help.gh(IssueCommands.edit("ISSUE", IssueChange(addPeople = listOf("@me")))))))
        showRows()
        init()
        update()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { cell(WrappingText(message("issue.stack.text"))).align(AlignX.FILL).resizableColumn() }
        row { cell(rows).align(AlignX.FILL).resizableColumn() }
        row(message("init.base")) { cell(base).align(AlignX.FILL) }
        if (leave != null) row { cell(WrappingText(message("init.leave.layer", leave), AllIcons.General.Information)).align(AlignX.FILL).resizableColumn() }
        row { cell(closesBox) }.topGap(TopGap.SMALL)
        row { cell(assignBox) }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL)
    }

    internal fun move(layer: Layer, up: Boolean) {
        val at = all.indexOf(layer)
        val other = all.getOrNull(if (up) at + 1 else at - 1) ?: return
        all = all.map { if (it === layer) other else if (it === other) layer else it }
        showRows()
        update()
        layer.wanted.requestFocusInWindow()
    }

    private fun showRows() {
        rows.removeAll()
        // The last one is on top, as in every list of layers.
        all.asReversed().forEach { layer ->
            fun move(up: Boolean) = iconLink(if (up) AllIcons.Actions.MoveUp else AllIcons.Actions.MoveDown, message(if (up) "issue.relate.up" else "issue.relate.down"),
                Help(message("help.issue.stack.move"), off = if (layer === if (up) all.last() else all.first()) message("issue.relate.last") else null)) { move(layer, up) }
                .apply { isEnabled = layer !== if (up) all.last() else all.first() }
            rows.add(column(ends(layer.wanted, row(move(true), move(false))), ends(layer.name, null).apply { border = JBUI.Borders.emptyLeft(24) }, gap = 2))
        }
        rows.revalidate()
        rows.repaint()
    }

    private fun update() {
        all.forEach { it.name.isEnabled = it.wanted.isSelected }
        preview.showLines(listOfNotNull(leave?.let(Help::checkout)) + if (layers.isEmpty()) emptyList() else Help.of(plan.calls))
    }

    override fun getPreferredFocusedComponent(): JComponent = all.last().name

    public override fun doValidate(): ValidationInfo? {
        if (layers.isEmpty()) return ValidationInfo(message("issue.stack.empty"), all.last().wanted)
        val taken = repository.branches.run { localBranches.map { it.name } + remoteBranches.map { it.nameForRemoteOperations } }.toMutableSet()
        for (layer in layers) {
            GhCommands.branchNameProblem(layer.branch)?.let { return ValidationInfo(branchProblemText(it, layer.branch), layer.name) }
            if (!taken.add(layer.branch)) return ValidationInfo(message("issue.start.exists", layer.branch), layer.name)
        }
        return null
    }
}
