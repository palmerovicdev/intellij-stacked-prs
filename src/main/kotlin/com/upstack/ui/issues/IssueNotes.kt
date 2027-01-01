package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueBranches
import com.upstack.stack.IssueLink
import com.upstack.stack.OnMerge
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.column
import com.upstack.ui.kit.icon
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.GitHubLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.event.MouseEvent
import javax.swing.JComponent

/** What a merge does to the issues, one line for each thing; empty when it does nothing to any. */
internal fun textOf(merge: OnMerge): String = (
    listOfNotNull(merge.closes.takeIf { it.isNotEmpty() }?.let { all -> message("merge.issues.closes", all.joinToString(", ") { it.named }) }) +
        merge.stay.map { (issue, pull) -> message("merge.issues.stays", issue.number.toString(), issue.title, pull.toString()) }
    ).joinToString("\n")

/**
 * *For an issue…* in the windows that make a branch: what is chosen proposes its name, and is remembered with it.
 * [chosen] gets that name. Without a repository on GitHub there is nothing to choose.
 */
internal class IssuePick(private val project: Project, private val github: GitHubRepo?, private val prefix: String, owner: Disposable, private val chosen: (String) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())
    private val slot = column()
    private var asking: Job? = null
    val component: JComponent get() = slot
    var issue: IssueLink? = null
        private set

    init {
        Disposer.register(owner) { scope.cancel(null) }
        slot.isVisible = github != null
        show()
    }

    internal fun take(one: IssueLink) {
        issue = one
        show()
        chosen(IssueBranches.propose(one.title, one.number, prefix))
    }

    private fun show() {
        slot.removeAll()
        val now = issue
        val help = Help(message("help.issue.pick"))
        slot.add(if (now == null) row(textLink(message("issue.pick"), help) { ask() })
        else row(textLink(message("issue.pick.for", now.named), help, now.state.icon) { ask() }, iconLink(AllIcons.Actions.Close, message("issue.pick.none"), Help(message("help.issue.pick.none"))) { issue = null; show() }))
        slot.revalidate()
        slot.repaint()
    }

    private fun ask() {
        if (asking?.isActive == true) return
        asking = scope.launch {
            val properties = IssueProperties(project, github ?: return@launch) { Notifier.error(project, message("issue.pick.title"), Notifier.html(it)) }
            properties.issues(message("issue.pick.title"), single = true, except = setOfNotNull(issue?.url), commandOf = null)?.singleOrNull()?.let(::take)
        }
    }
}

/** What the issues of a card say on hover. */
internal fun issuesHelp(all: List<IssueLink>): Help = Help(message("help.issues.chip", all.joinToString(", ") { it.named }))

/** The issues of a card were clicked: the one there is opens, and with more of them it is chosen which. */
internal fun showIssues(project: Project, all: List<IssueLink>, event: MouseEvent) {
    all.singleOrNull()?.let { return GitHubLinks.open(project, it.url) }
    showMenu(event.component as JComponent, all.map { one -> MenuItem(one.named, Help(message("help.links.page", one.named)), one.state.icon) { GitHubLinks.open(project, one.url) } }, event.point)
}
