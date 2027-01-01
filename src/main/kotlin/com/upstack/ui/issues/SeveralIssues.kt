package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.gh.CloseReason
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.gh.RepositoryCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueRow
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.Refusals
import com.upstack.stack.Subject
import com.upstack.stack.WriteOutcome
import com.upstack.ui.kit.Choice
import com.upstack.ui.kit.Copying
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.showMenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.swing.Icon
import javax.swing.JComponent

/**
 * The same change for [rows], the issues that are selected in the list of [repo]. Each one goes as far as GitHub lets it: at
 * the end it is said why the rest did not, and [ended] gets their addresses.
 */
internal class SeveralIssues(
    private val project: Project, private val repo: GitHubRepo, private val rows: List<IssueRow>, private val scope: CoroutineScope, private val ended: (left: Set<String>) -> Unit,
) {
    /** A command, and the issues it changes. */
    private class Call(val args: List<String>, val urls: List<String>)

    private val urls = rows.map { it.url }
    private val properties = IssueProperties(project, repo) { Notifier.error(project, message("issues.several", rows.size), Notifier.html(it)) }

    /** What can be done with all of them. What each one lets is known only when GitHub answers. */
    fun menu(anchor: JComponent): List<MenuItem> = buildList {
        fun item(key: String, icon: Icon?, args: List<String>, section: String? = null, off: String? = null, run: suspend () -> Unit) =
            add(MenuItem(message("issues.several.$key"), Help(message("help.issues.several"), listOf(Help.gh(args)), off), icon, section) { scope.launch { run() } })
        fun edit(change: IssueChange) = IssueCommands.edit("ISSUES", change)
        item("status", DotsIcon(StackColors.READY), IssueCommands.setStatus(repo, "ISSUE", "STATUS")) { status(anchor) }
        item("assign.me", AllIcons.General.User, edit(IssueChange(addPeople = listOf("@me")))) { change(IssueChange(addPeople = listOf("@me"))) }
        item("assign", null, edit(IssueChange(addPeople = listOf("USER")))) { pick("assignee", "assign") { IssueChange(addPeople = it) } }
        val people = rows.flatMap { it.assignees }.distinct()
        item("unassign", null, edit(IssueChange(removePeople = listOf("USER"))), off = nothing(people)) { takeOut("unassign", people.map { Choice(it) }) { IssueChange(removePeople = it) } }
        item("label", AllIcons.General.Filter, edit(IssueChange(addLabels = listOf("LABEL")))) { pick("label", "label") { IssueChange(addLabels = it) } }
        val labels = rows.flatMap { it.labels }.distinctBy { it.name }
        item("unlabel", null, edit(IssueChange(removeLabels = listOf("LABEL"))), off = nothing(labels)) { takeOut("unlabel", labels.map { Choice(it.name, it.color) }) { IssueChange(removeLabels = it) } }
        item("type", null, edit(IssueChange(type = "TYPE"))) { type(anchor) }
        item("milestone", null, edit(IssueChange(milestone = "MILESTONE"))) { pick("milestone", "milestone") { IssueChange(milestone = it.first()) } }
        item("project", AllIcons.Nodes.PpLib, RepositoryCommands.addToProject(repo, "PROJECT", "ISSUE")) { projects() }
        if (rows.any { it.state.open }) for (reason in CloseReason.entries) item("close.${reason.name.lowercase()}", AllIcons.Actions.Close, IssueCommands.close("ISSUE", reason, null),
            section = "".takeIf { reason == CloseReason.COMPLETED }) { each(rows.filter { it.state.open }) { IssueCommands.close(it.url, reason, null) } }
        if (rows.any { !it.state.open }) item("reopen", AllIcons.Actions.Restart, IssueCommands.reopen("ISSUE"), section = "") { each(rows.filter { !it.state.open }) { IssueCommands.reopen(it.url) } }
        add(MenuItem(message("issues.several.copy"), Help(message("help.issues.several.copy")), AllIcons.Actions.Copy, section = "") { Copying.copy(urls.joinToString("\n")) })
    }

    private fun nothing(all: Collection<Any>): String? = if (all.isEmpty()) message("issues.several.nothing") else null

    private suspend fun status(anchor: JComponent) {
        val setup = properties.setup() ?: return
        // One that repeats another needs to say which.
        val offered = setup.copy(statuses = setup.statuses.filter { it.category != IssueCategory.DUPLICATE })
        showMenu(anchor, properties.statuses(offered, null, { IssueCommands.setStatus(repo, "ISSUE", it.id) }) { status -> each(rows) { IssueCommands.setStatus(repo, it.id, status.id) } })
    }

    private suspend fun type(anchor: JComponent) {
        val setup = properties.setup() ?: return
        showMenu(anchor, properties.types(setup, null, { edited(IssueChange(type = it)) }) { change(IssueChange(type = it)) })
    }

    private suspend fun projects() {
        val all = properties.projects() ?: return
        val named = all.filter { it.canUpdate }.associateBy { it.title }
        fun calls(names: Collection<String>) = names.mapNotNull { named[it] }.flatMap { project -> rows.map { Call(RepositoryCommands.addToProject(repo, project.id, it.id), listOf(it.url)) } }
        val chosen = properties.among(message("issues.several.project"), named.keys.map { Choice(it) }) { calls(it).firstOrNull()?.args.orEmpty() } ?: return
        run(calls(chosen))
    }

    /** They have different ones: here they are only added. */
    private suspend fun pick(what: String, key: String, change: (Set<String>) -> IssueChange) {
        properties.pick(what, message("issues.several.$key"), emptySet()) { edited(change(it)) }?.let { change(change(it)) }
    }

    private suspend fun takeOut(key: String, all: List<Choice>, change: (Set<String>) -> IssueChange) {
        properties.among(message("issues.several.$key"), all) { edited(change(it)) }?.let { change(change(it)) }
    }

    private fun edited(change: IssueChange) = IssueCommands.edit(urls.take(TOGETHER), change)
    private fun change(change: IssueChange) = run(urls.chunked(TOGETHER).map { Call(IssueCommands.edit(it, change), it) })
    private fun each(some: List<IssueRow>, args: (IssueRow) -> List<String>) = run(some.map { Call(args(it), listOf(it.url)) })

    /** One after another. One that is refused does not stop the ones after it. */
    private fun run(calls: List<Call>) {
        val title = message("op.issues", rows.size)
        val asked = calls.flatMap { it.urls }.toSet()
        val refused = LinkedHashMap<String, String>()
        fun next(at: Int) {
            if (at == calls.size) return finish(title, asked, refused)
            val call = calls[at]
            PrFlows.writeOnGitHub(project, Subject("", 1, repo), title, call.args, changes = false, waits = true) { outcome ->
                when (outcome) {
                    WriteOutcome.Done -> Unit
                    is WriteOutcome.Refused -> refused += Refusals.of(outcome.error, call.urls)
                    // gh is not there, or it was cancelled: the rest would end the same.
                    WriteOutcome.NotRun -> {
                        calls.drop(at).flatMap { it.urls }.forEach { refused[it] = message("issues.several.not.run") }
                        return@writeOnGitHub finish(title, asked, refused)
                    }
                }
                next(at + 1)
            }
        }
        next(0)
    }

    private fun finish(title: String, asked: Set<String>, refused: Map<String, String>) {
        (asked - refused.keys).forEach { PullRequestChanges.tell(project, it) }
        ApplicationManager.getApplication().invokeLater({ ended(refused.keys) }, ModalityState.any())
        if (refused.isEmpty()) return Notifier.info(project, message("issues.several.done", asked.size))
        val lines = refused.entries.take(REASONS).map { (url, why) -> Notifier.html("#${url.substringAfterLast('/')}: $why") }
        Notifier.error(project, title, (listOf(message("issues.several.some", asked.size - refused.size, asked.size)) + lines +
            listOfNotNull((refused.size - REASONS).takeIf { it > 0 }?.let { message("issues.several.more", it) })).joinToString("<br>"))
    }

    private companion object {
        /** gh changes them at the same time; more would be too long for a command. */
        const val TOGETHER = 50
        /** The reasons a notice has room for. */
        const val REASONS = 6
    }
}
