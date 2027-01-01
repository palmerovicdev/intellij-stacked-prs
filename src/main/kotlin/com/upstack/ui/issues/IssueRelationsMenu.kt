package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.IssueCommands
import com.upstack.stack.Issue
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueRelations
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.Reference
import com.upstack.stack.References
import com.upstack.stack.Relation
import com.upstack.stack.Subject
import com.upstack.stack.Task
import com.upstack.stack.TaskChange
import com.upstack.stack.TaskEdits
import com.upstack.stack.Tasks
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.showMenu
import com.upstack.ui.page.gear
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** What an issue is part of, what is part of it, what it waits for and what is about the same: tying them, their order, and its checks. */
internal class IssueRelationsMenu(private val project: Project, private val page: IssueDetailPanel) {
    private val target: Subject get() = page.target

    private fun args(relation: Relation, own: String, other: IssueLink?, add: Boolean, moves: Boolean = false): List<String> =
        IssueCommands.relate(target.github, own, target.url, relation, other?.id ?: "OTHER", other?.url ?: "OTHER", add, moves)

    private fun help(relation: Relation, add: Boolean): Help = Help(message("help.issue.relate.${if (add) "add" else "remove"}.${relation.key}"), listOf(Help.gh(args(relation, "ISSUE", null, add))))

    fun gear(relation: Relation, name: String, read: Issue): JComponent =
        if (relation == Relation.CHILD) gear(name, Help(message("help.issue.relate"))) { showMenu(it, children(read)) } else gear(name, help(relation, true)) { add(relation) }

    private fun children(read: Issue): List<MenuItem> = listOf(
        MenuItem(message("issue.child.new"), Help(message("help.issue.child.new"), listOf(Help.gh(IssueCommands.create(target.github, IssueDraft("TITLE", "BODY", parent = target.url))))), AllIcons.General.Add) { newChild("", read) },
        item(Relation.CHILD),
        MenuItem(message("issue.stack.of"), page.flows.stackHelp(if (read.children.any { it.state.open }) null else message("issue.stack.none")), AllIcons.Vcs.Branch) { page.flows.stackOf(target, read) },
    )

    private fun item(relation: Relation, section: String? = null) = MenuItem(message("issue.relate.do.${relation.key}"), help(relation, true), section = section) { add(relation) }

    /** Everything that can be tied to it. */
    fun items(read: Issue): List<MenuItem> = children(read) + listOf(Relation.PARENT, Relation.BLOCKED_BY, Relation.BLOCKING, Relation.RELATED).map { item(it, if (it == Relation.PARENT) "" else null) }

    /** What can be done with [other], which is [relation] to it. */
    fun menu(relation: Relation, other: IssueLink, read: Issue): List<MenuItem> = buildList {
        val at = read.children.indexOfFirst { it.url == other.url }
        if (relation == Relation.CHILD && at >= 0) for (up in listOf(true, false)) {
            val beside = read.children.getOrNull(if (up) at - 1 else at + 1)
            val args = IssueCommands.reorder(target.github, read.row.id, other.id, beside?.id ?: "OTHER", after = !up)
            add(MenuItem(message(if (up) "issue.relate.up" else "issue.relate.down"), Help(message("help.issue.relate.reorder"), listOf(Help.gh(args)), if (beside == null) message("issue.relate.last") else null),
                if (up) AllIcons.Actions.MoveUp else AllIcons.Actions.MoveDown) {
                page.change("relations", args) { Relation.CHILD.swap(it, other, beside!!) }
            })
        }
        add(MenuItem(message("issue.relate.remove.${relation.key}"), help(relation, false), AllIcons.Actions.Close, section = "") { tie(relation, other, read, add = false) })
    }

    /** Asks which one, and ties it when nothing is against it. */
    fun add(relation: Relation) = page.choose("relations") { read ->
        val title = message("issue.relate.which.${relation.key}")
        val other = page.properties.issues(title, single = true, except = setOf(target.url)) { args(relation, "ISSUE", null, true).map { arg -> if (arg == "OTHER") it.firstOrNull() ?: arg else arg } }
            ?.singleOrNull() ?: return@choose
        take(relation, other, read)
    }

    /** What each one is part of is read first: GitHub refuses a circle with words that say little. */
    internal suspend fun take(relation: Relation, other: IssueLink, read: Issue) {
        val own = Reference(target.github, target.number)
        val chains = page.chains(listOf(own, References.parse(other.url) ?: return))
        if (chains is IssueRead.Failure) return page.showProblem(message("page.write.failed", message("issue.relate.do.${relation.key}"), chains.message))
        val (ours, theirs) = (chains as IssueRead.Success).value
        IssueRelations.problem(read, relation, other, ours, theirs)?.let { return page.showProblem(it) }
        // What is part of another one stops being it.
        val leaves = when (relation) {
            Relation.CHILD -> theirs.firstOrNull()?.let { other.number to it }
            Relation.PARENT -> ours.firstOrNull()?.let { target.number to it }
            else -> null
        }
        if (leaves != null && !MessageDialogBuilder.okCancel(message("issue.relate.do.${relation.key}"),
                message("issue.relate.moves", leaves.first.toString(), leaves.second.number.toString(), leaves.second.title)).yesText(message("issue.relate.move")).ask(project)) return
        tie(relation, other, read, add = true, moves = leaves != null)
    }

    private fun tie(relation: Relation, other: IssueLink, read: Issue, add: Boolean, moves: Boolean = false) =
        // The page of the other one is old too.
        page.change("relations", args(relation, read.row.id, other, add, moves), done = { PullRequestChanges.tell(project, other.url) }) { relation.change(it, other, add) }

    /** One that starts as part of this one, with its milestone. */
    private fun newChild(title: String, read: Issue, then: (Reference) -> Unit = {}) =
        NewIssue.open(project, target.github, IssueDraft(title, milestone = read.row.milestone?.title, parent = target.url), keeps = false) { made, _ ->
            then(made)
            PullRequestChanges.tell(project, target.url)
        }

    // ---------------------------------------------------------------- its checks

    /** The checks of the description, each with what can be done with it. */
    fun checks(read: Issue): List<MenuItem> = listOf(MenuItem(message("issue.check.new"), checkHelp("new"), AllIcons.General.Add) { ask(null) }) +
        Tasks.of(read.body).mapIndexed { at, task ->
            MenuItem("${if (task.checked) "☑" else "☐"} ${task.text}", Help(message("help.issue.checks")), section = if (at == 0) "" else null, children = check(read, task)) {}
        }

    private fun checkHelp(key: String) = Help(message("help.issue.check.$key"), listOf(Help.gh(IssueCommands.editBody(target.url, "BODY"))))

    private fun check(read: Issue, task: Task): List<MenuItem> = buildList {
        fun add(key: String, icon: javax.swing.Icon?, section: String? = null, run: () -> Unit) = add(MenuItem(message("issue.check.$key"), checkHelp(key), icon, section = section, run = run))
        add("add", AllIcons.General.Add) { ask(task) }
        // What cannot move does not say it does.
        if (TaskEdits.change(read.body, task, TaskChange.Up) != null) add("up", AllIcons.Actions.MoveUp) { apply(task, TaskChange.Up) }
        if (TaskEdits.change(read.body, task, TaskChange.Down) != null) add("down", AllIcons.Actions.MoveDown) { apply(task, TaskChange.Down) }
        fun named(made: Reference) = apply(task, TaskChange.Say("#${made.number}"))
        add("child", AllIcons.Vcs.Branch, "") { newChild(task.text, read, ::named) }
        add("issue", null) { NewIssue.open(project, target.github, IssueDraft(task.text), keeps = false) { made, _ -> named(made) } }
        add("remove", AllIcons.Actions.Close, "") { apply(task, TaskChange.Remove) }
    }

    internal fun apply(task: Task, change: TaskChange) = page.rewrite { TaskEdits.change(it, task, change) }

    private fun ask(after: Task?) {
        val dialog = CheckDialog(project, IssueCommands.editBody(target.url, "BODY"))
        dialog.show()
        if (!dialog.isOK) return
        if (after != null) apply(after, TaskChange.Add(dialog.text)) else page.rewrite { TaskEdits.append(it, dialog.text) }
    }
}

/** What a new check says. */
internal class CheckDialog(project: Project, private val args: List<String>) : DialogWrapper(project) {
    internal val input = JBTextField(42)
    val text: String get() = input.text.trim()

    init {
        title = message("issue.check.new.title")
        setOKButtonText(message("issue.check.new.ok"))
        input.emptyText.text = message("issue.check.text")
        input.accessibleContext.accessibleName = message("issue.check.text")
        init()
    }

    public override fun doValidate(): ValidationInfo? = if (text.isEmpty()) ValidationInfo(message("issue.check.empty"), input) else null
    override fun getPreferredFocusedComponent(): JComponent = input
    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(input, BorderLayout.NORTH)
        add(CommandPreview().also { it.show(listOf(args)) }, BorderLayout.SOUTH)
    }
}
