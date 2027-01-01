package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBFont
import com.upstack.UpstackBundle.message
import com.upstack.actions.IssueFlows
import com.upstack.stack.Issue
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueWork
import com.upstack.stack.PullRequestState
import com.upstack.stack.WorkGroup
import com.upstack.stack.WorkHere
import com.upstack.stack.WorkPiece
import com.upstack.stack.WorkSource
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.Copying
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.box
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.icon
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.issueLink
import com.upstack.ui.page.pageLink
import javax.swing.JComponent

/**
 * *Work* in the page of an issue: its pull requests and its branches, the ones of a stack together and from the top down as in
 * the *Stack* tab, and what of it closes the issue.
 */
internal class IssueWorkTab(private val page: IssueDetailPanel, private val flows: IssueFlows) {
    fun build(read: Issue, here: WorkHere?, current: String?): JComponent {
        val groups = IssueWork.of(read, here)
        val content = column(gap = 12)
        read.blockedBy.filter { it.state.open }.forEach { content.add(waits(it)) }
        if (read.row.state.open) content.add(closer(groups))
        groups.forEach { content.add(group(it, read, current)) }
        if (read.row.state.open) content.add(row(textLink(message("issue.start"), flows.startHelp(read.row.url), AllIcons.General.Add) { flows.startWork(page.target, read.row) }))
        return content
    }

    /** What has to get in before. */
    private fun waits(issue: IssueLink): JComponent = WrapRow(*listOfNotNull<JComponent>(
        textLabel(message("issue.side.blocked.by"), AllIcons.General.Warning), issueLink(issue, with(page.target.github) { "$owner/$name" }),
        *issue.pulls.map { number ->
            pageLink(message("issue.work.waits", number.toString()), issue.url.substringBefore("/issues/") + "/pull/$number")
        }.toTypedArray(),
    ).toTypedArray())

    private fun closer(groups: List<WorkGroup>): JComponent {
        val number = groups.firstNotNullOfOrNull { group -> group.closer?.pull?.takeIf { it.state == PullRequestState.OPEN }?.number }
        return WrappingText(when {
            groups.isEmpty() -> message("issue.work.none")
            number != null -> message("issue.work.closer", number.toString())
            else -> message("issue.work.closer.none")
        }, AllIcons.General.Information)
    }

    private fun group(group: WorkGroup, read: Issue, current: String?): JComponent {
        val title = when {
            group.layers != null -> message("issue.work.stack", group.layers, group.base) + if (group.merged > 0) "  ·  " + message("issue.work.merged", group.merged, group.layers) else ""
            group.base.isEmpty() -> message("issue.work.alone")
            else -> message("issue.work.alone.on", group.base)
        }
        return box(column(textLabel(title).apply { font = JBFont.label().asBold() }, *group.pieces.asReversed().map { piece(it, read, current) }.toTypedArray(), gap = 8))
    }

    private fun piece(piece: WorkPiece, read: Issue, current: String?): JComponent {
        val isHere = piece.branch == current && piece.isHere
        val about = WrapRow(*listOfNotNull<JComponent>(
            textLabel(piece.branch, AllIcons.Vcs.Branch).apply { if (isHere) font = JBFont.label().asBold() },
            if (isHere) Chip.status(message("pr.branch.current"), StackColors.CURRENT) else null,
            hint(message("issue.work.${piece.source.name.lowercase()}")),
        ).toTypedArray())
        val pull = piece.pull?.let { pageLink("#${it.number} ${it.title}", it.url).apply { icon = it.icon } } ?: hint(message("issue.work.no.pull"))
        return column(ends(row(pull), iconLink(AllIcons.Actions.More, message("page.more"), Help(message("help.issue.work.menu", piece.branch))) { showMenu(it, menu(piece, read, isHere)) }), about, gap = 2)
    }

    internal fun menu(piece: WorkPiece, read: Issue, isHere: Boolean): List<MenuItem> = buildList {
        piece.pull?.let { pull ->
            add(MenuItem(message("issue.work.open", pull.number.toString()), Help(message("help.links.page", "#${pull.number}")), AllIcons.Vcs.Vendors.Github) { flows.open(pull.url) })
        }
        if (!isHere) flows.checkout(page.target, piece)?.let { (command, run) ->
            add(MenuItem(message("issue.work.checkout"), Help(message("help.issue.work.checkout"), listOf(command)), AllIcons.Actions.CheckOut, run = run))
        }
        if (piece.isHere && flows.isShown(page.target, piece.branch)) {
            add(MenuItem(message("issue.work.layer"), Help(message("help.issue.work.layer")), AllIcons.Vcs.Branch) { flows.showLayer(piece.branch) })
            if (piece.pull == null) add(MenuItem(message("issue.work.publish"), Help(message("help.issue.work.publish"), listOf("gh stack submit --auto")), AllIcons.Vcs.Push) { flows.publish(piece.branch) })
        }
        add(MenuItem(message("issue.work.copy"), Help(message("help.issue.work.copy")), AllIcons.Actions.Copy) { Copying.copy(piece.branch) })
        if (!piece.isHere) return@buildList
        if (piece.source == WorkSource.STARTED || piece.source == WorkSource.CLOSES && flows.isStarted(page.target, piece.branch)) {
            add(MenuItem(message("issue.work.not"), Help(message("help.issue.work.not")), section = "") { flows.setFor(page.target, read.row.title, piece.branch, false) })
        } else if (piece.source != WorkSource.CLOSES) {
            add(MenuItem(message("issue.work.yes"), Help(message("help.issue.work.yes")), section = "") { flows.setFor(page.target, read.row.title, piece.branch, true) })
        }
    }
}
