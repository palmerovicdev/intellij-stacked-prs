package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.ComboboxSpeedSearch
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.upstack.UpstackBundle.message
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCommands
import com.upstack.gh.GitCommands
import com.upstack.stack.GitHubRepo
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.gh.Tool
import com.upstack.stack.GhCall
import com.upstack.stack.IssueBranches
import com.upstack.stack.IssueRow
import com.upstack.stack.IssueStatus
import com.upstack.stack.LayerPlans
import com.upstack.stack.Plan
import com.upstack.stack.StackPlans
import com.upstack.stack.StackSnapshot
import git4idea.repo.GitRepository
import javax.swing.JComponent

/** Where the branch for an issue goes. */
internal enum class WorkPlace { STACK, LAYER, LOOSE }

/**
 * *Start work…* on [issue]: where its branch goes, how it is called, and what the issue says meanwhile. [stack]: the one on
 * screen. [leave]: what has to be checked out before a new stack is made. [status]: the one of what is being done; null: there is none, or it has it.
 */
internal class StartWorkDialog(
    project: Project, private val github: GitHubRepo, private val issue: IssueRow, private val repository: GitRepository, private val stack: StackSnapshot?,
    private val leave: String?, private val status: IssueStatus?,
) : DialogWrapper(project) {
    private val top = stack?.top
    internal val places: Map<WorkPlace, JBRadioButton> = WorkPlace.entries.associateWith { JBRadioButton(message("issue.start.${it.name.lowercase()}")) }
    internal val nameField = JBTextField(IssueBranches.propose(issue.title, issue.number, IssueBranches.prefix(issue.type?.name)), 36)
    private val baseCombo = baseCombo(repository, nameField) { update() }
    internal val onGitHub = JBCheckBox(message("issue.start.github"))
    internal val statusBox = JBCheckBox(message("issue.start.status", status?.name.orEmpty()), true)
    internal val assignBox = JBCheckBox(message("issue.start.assign"), true)
    private val over = WrappingText(message("issue.start.over", top?.branch.orEmpty()), AllIcons.General.Information)
    private val leaveNote = WrappingText(message("init.leave.layer", leave.orEmpty()), AllIcons.General.Information)
    private val preview = CommandPreview()
    private var baseRow: com.intellij.ui.dsl.builder.Row? = null

    val place: WorkPlace get() = places.entries.first { it.value.isSelected }.key
    val branch: String get() = nameField.text.trim()
    private val base: String? get() = (baseCombo.selectedItem as? BaseOption)?.branch
    /** What is checked out before, outside the plan. */
    val leaves: String? get() = leave.takeIf { place == WorkPlace.STACK }

    /** Where a loose branch starts when no base is chosen: null if this clone does not say which one the repository starts from. */
    private val looseBase: String? get() = base ?: stack?.trunk ?: listOf("main", "master").firstOrNull { name ->
        repository.branches.findLocalBranch(name) != null || repository.branches.remoteBranches.any { it.nameForRemoteOperations == name }
    }

    val plan: Plan get() = branch.ifEmpty { "…" }.let { name ->
        when (place) {
            WorkPlace.STACK -> StackPlans.init(listOf(name), base, emptyMap())
            WorkPlace.LAYER -> LayerPlans.add(name, null, needsTop = stack?.currentBranch != top?.branch, null)
            WorkPlace.LOOSE -> Plan(listOf(
                if (onGitHub.isSelected) GhCall(IssueCommands.develop(issue.url, name, base))
                else GhCall(GitCommands.switchNew(name, StackFlows.gitRef(repository, looseBase ?: "…")), tool = Tool.GIT),
            ))
        }
    }

    /** What is written in the issue once there is a branch, and how each is called if it is refused. */
    val writes: List<Pair<String, List<String>>> get() = listOfNotNull(
        if (status != null && statusBox.isSelected) message("issue.start.status", status.name) to IssueCommands.setStatus(github, issue.id, status.id) else null,
        if (assignBox.isSelected) message("issue.start.assign") to IssueCommands.edit(issue.url, IssueChange(addPeople = listOf("@me"))) else null,
    )

    init {
        title = message("issue.start.title", issue.number.toString())
        setOKButtonText(message("issue.start.ok"))
        places.getValue(WorkPlace.LAYER).isEnabled = top != null
        places.getValue(if (top != null) WorkPlace.LAYER else WorkPlace.STACK).isSelected = true
        places.forEach { (place, button) ->
            val help = Help(message("help.issue.start.${place.name.lowercase()}"), when (place) {
                WorkPlace.STACK -> listOf("gh stack init BRANCH")
                WorkPlace.LAYER -> listOf("gh stack add BRANCH")
                WorkPlace.LOOSE -> listOf("git switch -c BRANCH BASE")
            }, if (button.isEnabled) null else message("issue.start.layer.none"))
            button.showHelp(help)
            button.addActionListener { update() }
        }
        onGitHub.showHelp(Help(message("help.issue.start.github"), listOf(Help.gh(IssueCommands.develop(issue.url, "BRANCH", "BASE")))))
        statusBox.isVisible = status != null
        status?.let { statusBox.showHelp(Help(message("help.issue.start.status"), listOf(Help.gh(IssueCommands.setStatus(github, issue.id, it.id))))) }
        assignBox.showHelp(Help(message("help.issue.assign.self"), listOf(Help.gh(IssueCommands.edit(issue.url, IssueChange(addPeople = listOf("@me")))))))
        listOf(onGitHub, statusBox, assignBox).forEach { it.addActionListener { update() } }
        nameField.onChange(::update)
        init()
        update()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { cell(WrappingText("#${issue.number} ${issue.title}", textFont = com.intellij.util.ui.JBFont.label().asBold())).align(AlignX.FILL).resizableColumn() }
        buttonsGroup { row { places.values.forEach { cell(it) } } }
        row(message("issue.start.branch")) { cell(nameField).align(AlignX.FILL) }
        row(message("init.base")) { cell(baseCombo).align(AlignX.FILL) }.also { baseRow = it }
        row { cell(over).align(AlignX.FILL).resizableColumn() }
        row { cell(onGitHub) }
        if (leave != null) row { cell(leaveNote).align(AlignX.FILL).resizableColumn() }
        row { cell(statusBox) }.topGap(TopGap.SMALL)
        row { cell(assignBox) }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL)
    }

    private fun update() {
        baseRow?.visible(place != WorkPlace.LAYER)
        over.isVisible = place == WorkPlace.LAYER
        onGitHub.isVisible = place == WorkPlace.LOOSE
        leaveNote.isVisible = leaves != null
        preview.showLines(listOfNotNull(leaves?.let(Help::checkout)) + Help.of(plan.calls) + writes.map { Help.gh(it.second) })
        val window = window ?: return
        if (window.isVisible && window.preferredSize.height > window.height) pack()
    }

    override fun getPreferredFocusedComponent(): JComponent = nameField

    public override fun doValidate(): ValidationInfo? {
        GhCommands.branchNameProblem(branch)?.let { return ValidationInfo(branchProblemText(it, branch), nameField) }
        val exists = repository.branches.findLocalBranch(branch) != null || repository.branches.remoteBranches.any { it.nameForRemoteOperations == branch }
        if (exists) return ValidationInfo(message("issue.start.exists", branch), nameField)
        if (place == WorkPlace.LOOSE && !onGitHub.isSelected && looseBase == null) return ValidationInfo(message("issue.start.base.none"), baseCombo)
        return null
    }
}

/** The branches a stack can go over, as wide as [like]. */
internal fun baseCombo(repository: GitRepository, like: JComponent, changed: () -> Unit): ComboBox<BaseOption> {
    val options = InitStackDialog.baseOptions(repository)
    return ComboBox(options.toTypedArray()).apply {
        renderer = InitStackDialog.BaseOptionRenderer(this, repository.currentBranchName, options)
        setMinimumAndPreferredWidth(like.preferredSize.width)
        ComboboxSpeedSearch.installSpeedSearch(this) { it.branch ?: message("init.base.default") }
        showHelp(Help(message("help.init.base"), listOf("--base BASE")))
        addActionListener { changed() }
    }
}
