package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.IssueCommands
import com.upstack.stack.IssueLink
import com.upstack.stack.PrDeployment
import com.upstack.stack.PrLink
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.PullRequestState
import com.upstack.stack.ReviewThread
import java.time.Instant
import javax.swing.JComponent

/** What of the side can be folded: all of it, or only its activity. */
internal enum class SidePart { ALL, ACTIVITY }

/** The right side of the page of a pull request: who and what it is linked to, and what can be done with it. */
internal class PageSide(private val page: PrPage, private val onToggle: (SidePart) -> Unit) {

    /** [projects] null: they could not be read. */
    data class Data(
        val pr: PullRequestOverview, val threads: List<ReviewThread>?, val projects: List<PrLink>?, val projectsRead: Boolean, val busy: Set<String>,
        val folded: Set<SidePart>, val othersOpen: Boolean,
    )

    fun build(data: Data): JComponent {
        val pr = data.pr
        val content = column(gap = 14)
        val folded = SidePart.ALL in data.folded
        content.add(row(sideToggle(folded, message(if (folded) "help.page.side.expand" else "help.page.side.collapse")) { onToggle(SidePart.ALL) }))
        if (folded) return content
        content.add(activity(data))
        content.add(sideSection(message("page.side.reviewers"), if (pr.canEdit) edit("reviewers", GhCommands.editReviewers(pr.url, listOf("USER"), emptyList())) { page.editReviewers() } else null,
            PageStatusBox.reviewerRows(page, pr.reviewers, data.othersOpen) { textLabel(it.name, page.avatar(it.name)) },
            message("page.reviewers.none")))
        content.add(sideSection(message("page.side.assignees"), if (pr.canEdit) edit("assignees", GhCommands.editAssignees(pr.url, listOf("USER"), emptyList())) { page.editAssignees() } else null,
            pr.assignees.map { textLabel(it, page.avatar(it)) } + listOfNotNull(
                if (pr.assignees.isEmpty() && pr.canEdit) textLink(message("page.assign.self"),
                    Help(message("help.page.assign.self"), listOf(Help.gh(GhCommands.editAssignees(pr.url, listOf("@me"), emptyList()))))) { page.assignSelf() } else null,
            ), message("page.side.none")))
        content.add(sideSection(message("page.side.labels"), if (pr.canEdit) edit("labels", GhCommands.editLabels(pr.url, listOf("LABEL"), emptyList())) { page.editLabels() } else null,
            if (pr.labels.isEmpty()) emptyList() else listOf(WrapRow(*pr.labels.map { Chip.label(it.name, it.color) }.toTypedArray())), message("page.side.none")))
        content.add(sideSection(message("page.side.projects"), onGitHub("projects", pr), data.projects.orEmpty().map { webLink(it.title, it.url) },
            message(if (data.projects == null && data.projectsRead) "page.projects.scope" else "page.side.none")))
        content.add(sideSection(message("page.side.milestone"), if (pr.canEdit) edit("milestone", GhCommands.editMilestone(pr.url, "MILESTONE")) { page.editMilestone() } else null,
            listOfNotNull(pr.milestone?.let { webLink(it.title, it.url) }), message("page.milestone.none")))
        content.add(sideSection(message("page.side.development"),
            if (pr.canEdit) gear(message("page.side.development"), Help(message("help.page.issue.link"), listOf(Help.gh(IssueCommands.tie(page.target.github, "ISSUE", pr.id, true))))) { page.linkIssue() } else null,
            pr.issues.map { issue(it, pr) }, message("page.side.none")))
        if (pr.deployments.isNotEmpty()) content.add(sideSection(message("page.side.deployments"), null, pr.deployments.map(::deployment), ""))
        content.add(sideSection(if (pr.participantCount == 1) message("page.side.participant") else message("page.side.participants", pr.participantCount.toString()), null,
            listOf(WrapRow(*pr.participants.map { login -> textLabel("", page.avatar(login)).apply { toolTipText = Help(login).html; accessibleContext.accessibleName = login } }.toTypedArray())), ""))
        content.add(actions(data))
        return content
    }

    private fun activity(data: Data): JComponent {
        val pr = data.pr
        val since = pr.readyAt ?: Instant.MIN
        fun count(times: List<Instant?>): String = times.count { it != null && it >= since }.toString()
        fun line(key: String, count: String) = ends(textLabel(message(key)), hint(count))
        val folded = SidePart.ACTIVITY in data.folded
        val fold = iconLink(chevron(folded), message("page.side.fold", message("page.side.activity")),
            Help(message(if (folded) "help.page.activity.expand" else "help.page.activity.collapse"))) { onToggle(SidePart.ACTIVITY) }
        return sideSection(message(if (pr.readyAt != null) "page.side.activity.ready" else "page.side.activity"), fold, if (folded) emptyList() else listOf(
            line("page.activity.review.comments", data.threads?.let { threads -> count(threads.flatMap { it.comments }.map { it.createdAt }) } ?: "—"),
            line("page.activity.comments", count(pr.comments.map { it.createdAt })),
            line("page.activity.requests", count(pr.reviewRequestedAt)),
            webLink(message("page.activity.all"), pr.url),
        ), "")
    }

    private fun chevron(folded: Boolean) = if (folded) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown

    private fun deployment(item: PrDeployment): JComponent {
        val icon = when (item.state) {
            "SUCCESS" -> PageStatusBox.GOOD
            "ERROR", "FAILURE" -> PageStatusBox.BAD
            "INACTIVE" -> DotsIcon(StackColors.DRAFT)
            else -> DotsIcon(StackColors.QUEUED)
        }
        val page = item.url?.takeIf { it.isNotEmpty() } ?: item.logUrl?.takeIf { it.isNotEmpty() }
        val name = if (page != null) webLink(item.environment, page).apply { this.icon = icon } else textLabel(item.environment, icon)
        val state = item.state.lowercase().replace('_', ' ')
        return column(name, AgeLabel(item.at, this.page.now()) { ago -> if (item.state == "SUCCESS") ago else listOf(state, ago).filter { it.isNotEmpty() }.joinToString(" · ") }, gap = 0)
    }

    private fun actions(data: Data): JComponent {
        val pr = data.pr
        val url = pr.url
        val list = column(gap = 8)
        val open = pr.state == PullRequestState.OPEN
        if (open && pr.canEdit) {
            val command = if (pr.draft) GhCommands.markReady(url) else GhCommands.markDraft(url)
            list.add(textLink(message(if (pr.draft) "page.action.ready" else "page.action.draft"),
                Help(message(if (pr.draft) "help.page.action.ready" else "help.page.action.draft"), listOf(Help.gh(command))), AllIcons.Vcs.Branch) { page.setDraft(!pr.draft) })
        }
        if (open && pr.canClose) list.add(textLink(message("page.action.close"), Help(message("help.page.action.close"), listOf(Help.gh(GhCommands.closePr(url, null)))), AllIcons.Actions.Close) {
            page.close("")
        }.apply { foreground = StackColors.CLOSED; isEnabled = GitHubPage.STATE !in data.busy })
        if (pr.state == PullRequestState.CLOSED && pr.canReopen) list.add(textLink(message("page.action.reopen"),
            Help(message("help.page.action.reopen"), listOf(Help.gh(GhCommands.reopenPr(url)))), AllIcons.Actions.Restart) { page.reopen() }.apply { isEnabled = GitHubPage.STATE !in data.busy })
        if (pr.canEdit) {
            list.add(textLink(message(if (pr.archived) "page.action.unarchive" else "page.action.archive"),
                Help(message(if (pr.archived) "help.page.action.unarchive" else "help.page.action.archive"), listOf(Help.gh(GhCommands.archivePr(page.target.github, pr.id, !pr.archived)))),
                AllIcons.Nodes.PpLib) { page.archive(!pr.archived) }.apply { isEnabled = GitHubPage.STATE !in data.busy })
            list.add(textLink(message(if (pr.locked) "page.action.unlock" else "page.action.lock"),
                Help(message(if (pr.locked) "help.page.action.unlock" else "help.page.action.lock"), listOf(Help.gh(GhCommands.lockPr(url, !pr.locked)))),
                AllIcons.Nodes.Padlock) { page.lock(!pr.locked) }.apply { isEnabled = GitHubPage.STATE !in data.busy })
        }
        return list
    }

    private fun issue(one: IssueLink, pr: PullRequestOverview): JComponent = ends(issueLink(one, with(page.target.github) { "$owner/$name" }),
        if (pr.canEdit) iconLink(AllIcons.Actions.Close, message("page.issue.unlink", one.number.toString()),
            Help(message("help.page.issue.unlink"), listOf(Help.gh(IssueCommands.tie(page.target.github, one.id, pr.id, false))))) { page.unlinkIssue(one) } else null)

    private fun edit(key: String, command: List<String>, action: () -> Unit): JComponent =
        gear(message("page.side.$key"), Help(message("help.page.edit.$key"), listOf(Help.gh(command)))) { action() }

    private fun onGitHub(key: String, pr: PullRequestOverview): JComponent =
        gear(message("page.side.$key"), Help(message("help.page.edit.$key", pr.url))) { BrowserUtil.browse(pr.url) }
}

/** What changes the part [name] of the side of a page. */
internal fun gear(name: String, help: Help, action: (JComponent) -> Unit): JComponent =
    iconLink(AllIcons.General.GearPlain, message("page.side.edit", name), help, action)

/** A part of the side of a page: its name, what changes it and what it has, or [empty]. */
internal fun sideSection(title: String, gear: JComponent?, content: List<JComponent>, empty: String): JComponent = column(
    ends(WrappingText(title, textFont = JBFont.small().asBold(), textColor = NamedColorUtil.getInactiveTextColor()), gear),
    *(content.ifEmpty { listOfNotNull(empty.takeIf { it.isNotEmpty() }?.let { WrappingText(it, textFont = JBFont.small()) }) }).toTypedArray(),
).apply { border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(com.intellij.ui.JBColor.border()), JBUI.Borders.emptyBottom(10)) }

/** *Details*: shows or hides the side of a page. */
internal fun sideToggle(folded: Boolean, help: String, toggle: () -> Unit): JComponent =
    textLink(message("page.side.details"), Help(help), if (folded) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown, toggle)
