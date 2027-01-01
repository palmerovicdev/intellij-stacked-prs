package com.upstack.ui.pr

import com.intellij.icons.AllIcons
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.CollectionListModel
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrDetails
import com.upstack.stack.PrSize
import com.upstack.stack.PullRequestState
import com.upstack.ui.issues.issuesHelp
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.PaintedList
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.card
import com.upstack.ui.kit.chipRows
import com.upstack.ui.kit.fitText
import com.upstack.ui.kit.labelChips
import com.upstack.ui.kit.shortDate
import com.upstack.ui.kit.textLabel
import com.upstack.ui.stack.stackHelp
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Point
import java.time.Instant
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer

/** A viewport-width list, remeasured whenever the tool window is resized. */
internal class PullRequestList(
    rows: CollectionListModel<OpenPullRequest>,
    /** The branch checked out in the repository shown, to mark the pull request that comes from it. */
    currentBranch: () -> String? = { null },
) : PaintedList<OpenPullRequest>(rows) {
    init {
        cellRenderer = PullRequestRowRenderer(currentBranch)
    }

    /** The pull request whose checks pill is under [point]: a click there opens them. */
    fun checksAt(point: Point): OpenPullRequest? = rowAt(point, Chip::isChecks)

    /** The pull request whose review conversations icon is under [point]: a click there opens them. */
    fun reviewCommentsAt(point: Point): OpenPullRequest? = rowAt(point, Chip::isReviewComments)

    /** The pull request whose stack pill is under [point]: a click there lists the layers of its stack. */
    fun stackAt(point: Point): OpenPullRequest? = rowAt(point, Chip::isStack)

    /** The pull request whose issues are under [point]: a click there opens them. */
    fun issuesAt(point: Point): OpenPullRequest? = rowAt(point, Chip::isIssues)

    override fun getToolTipText(event: java.awt.event.MouseEvent): String? {
        val pr = rowAt(event.point) ?: return null
        checksAt(event.point)?.let { hit -> checksHelp(hit)?.let { return it.html } }
        reviewCommentsAt(event.point)?.let { return reviewCommentsHelp(it).html }
        issuesAt(event.point)?.let { return issuesHelp(it.details?.issues.orEmpty()).html }
        stackAt(event.point)?.let { hit -> stackHelp(hit)?.let { return it.html } }
        fun escape(text: String) = StringUtil.escapeXmlEntities(text)
        return "<html><b>#${pr.number} ${escape(pr.title)}</b><br>${escape(pr.head)} → ${escape(pr.base)}</html>"
    }
}

internal class PullRequestRowRenderer(private val currentBranch: () -> String? = { null }) : ListCellRenderer<OpenPullRequest> {
    override fun getListCellRendererComponent(
        list: JList<out OpenPullRequest>, value: OpenPullRequest, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
    ): Component {
        val width = (list.width - list.insets.left - list.insets.right - JBUI.scale(20)).coerceAtLeast(1)
        val primary = RenderingUtil.getForeground(list, isSelected)
        val secondary = if (isSelected) primary else NamedColorUtil.getInactiveTextColor()
        val status = when (value.state) {
            PullRequestState.MERGED -> Chip.status(message("status.merged"), StackColors.MERGED)
            PullRequestState.CLOSED -> Chip.status(message("status.closed"), StackColors.CLOSED)
            PullRequestState.OPEN -> Chip.status(message(if (value.draft) "status.draft" else "status.open"), if (value.draft) StackColors.DRAFT else StackColors.READY)
        }
        // Its conversations on the code, as the IDE's own list shows them: only when there are some.
        val end = JPanel(HorizontalLayout(JBUI.scale(8))).apply {
            isOpaque = false
            value.details?.reviewThreads?.takeIf { it > 0 }?.let { add(Chip.reviewComments(it, secondary)) }
            value.details?.issues?.takeIf { it.isNotEmpty() }?.let { add(Chip.issues(it, secondary)) }
            value.stack?.let { add(Chip.stack(it)) }
            add(status)
        }
        val title = textLabel("").apply {
            font = JBFont.label().asBold()
            foreground = primary
            text = fitText(value.title, (width - end.preferredSize.width - JBUI.scale(8)).coerceAtLeast(1), this)
        }
        val header = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(title, BorderLayout.CENTER)
            add(end, BorderLayout.EAST)
        }
        val metadata = listOfNotNull(
            "#${value.number}", value.createdAt?.let(::formatDate)?.let { message("prs.created", it) },
            value.author?.let { message("prs.author", it) },
        ).joinToString(" · ")
        val subtitle = textLabel("").apply { font = JBFont.small(); foreground = secondary; text = fitText(metadata, width, this) }
        val isCurrent = currentBranch()?.let { it == value.head } == true
        val branch = branchRow(value.head, isCurrent, width, secondary)
        val chips = value.details?.let { prChips(it, width) }.orEmpty()
        return card(list, isSelected, header, subtitle, branch, *(if (chips.isEmpty()) emptyArray() else arrayOf(chipRows(chips, width))))
    }

    /** The source branch with its icon; the one checked out is in bold and carries a badge. */
    private fun branchRow(head: String, current: Boolean, width: Int, secondary: Color): JComponent {
        val gap = JBUI.scale(6)
        val badge = if (current) Chip.status(message("pr.branch.current"), StackColors.CURRENT) else null
        val label = textLabel("", AllIcons.Vcs.Branch).apply {
            font = if (current) JBFont.small().asBold() else JBFont.small()
            foreground = if (current) StackColors.CURRENT else secondary
            iconTextGap = JBUI.scale(3)
        }
        label.text = fitText(head, (width - (badge?.preferredSize?.width?.plus(gap) ?: 0)).coerceAtLeast(1), label)
        return JPanel(HorizontalLayout(gap)).apply {
            isOpaque = false
            add(label)
            badge?.let(::add)
        }
    }
}

/** What the review conversations icon of [pr] says on hover: how many, what a click does and the command it reads with. */
internal fun reviewCommentsHelp(pr: OpenPullRequest): Help {
    val count = pr.details?.reviewThreads ?: 0
    val commands = GitHubRepo.fromPullRequestUrl(pr.url)?.let { listOf(Help.gh(GhCommands.reviewThreads(it, pr.number))) }.orEmpty()
    return Help(message("help.prs.review.comments", count), commands)
}

/** What the checks pill of [pr] says on hover: what a click opens and the command it reads with. */
internal fun checksHelp(pr: OpenPullRequest): Help? = GitHubRepo.fromPullRequestUrl(pr.url)?.let { checksHelp(pr.number, GhCommands.pullRequestChecks(it, pr.number)) }

// The number as text: MessageFormat would group its digits (#1,459).
internal fun checksHelp(number: Int, command: List<String>): Help = Help(message("help.checks.chip", number.toString()), listOf(Help.gh(command)))

// ---- what the cards of every list are made of:

/** How a pull request is, in the same order wherever it is listed: what stops it first, then how big it is and its labels. */
internal fun prChips(details: PrDetails, width: Int): List<JComponent> =
    mergeChips(details) + listOfNotNull(details.size?.let(::sizeChip)) + labelChips(details.labels, width)

/** What GitHub looks at when merging. */
internal fun mergeChips(details: PrDetails): List<JComponent> = listOfNotNull(
    details.review?.let(Chip::review),
    details.checks?.let(Chip::checks),
    if (details.hasConflicts) Chip.status(message("pr.conflicts"), StackColors.CLOSED) else null,
    if (details.isBehind) Chip.status(message("pr.behind"), StackColors.QUEUED) else null,
)

/** `+120 −30`, in green and red as on GitHub. */
private fun sizeChip(size: PrSize): JComponent = JPanel(HorizontalLayout(JBUI.scale(3))).apply {
    isOpaque = false
    add(JLabel("+${size.additions}").apply { font = JBFont.small(); foreground = StackColors.READY })
    add(JLabel("−${size.deletions}").apply { font = JBFont.small(); foreground = StackColors.CLOSED })
}

private fun formatDate(value: String): String = try {
    shortDate(Instant.parse(value))
} catch (_: java.time.DateTimeException) { value.take(10) }
