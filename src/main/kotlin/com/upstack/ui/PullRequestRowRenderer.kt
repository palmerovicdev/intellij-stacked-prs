package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.CollectionListModel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrLabel
import com.upstack.stack.PullRequestState
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Color
import java.awt.Container
import java.awt.Point
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.SwingUtilities

/** A viewport-width list, remeasured whenever the tool window is resized. */
internal class PullRequestList(
    private val rows: CollectionListModel<OpenPullRequest>,
    /** The branch checked out in the repository shown, to mark the pull request that comes from it. */
    currentBranch: () -> String? = { null },
) : JBList<OpenPullRequest>(rows) {
    private var measuredWidth = -1

    init {
        cellRenderer = PullRequestRowRenderer(currentBranch)
        setExpandableItemsEnabled(false)
        toolTipText = ""
    }

    override fun getScrollableTracksViewportWidth() = true

    fun checksAt(point: Point): OpenPullRequest? = at(point)?.takeIf { Chip.isChecks(it.second) }?.first

    /** The pull request whose review conversations icon is under [point]: a click there opens them. */
    fun reviewCommentsAt(point: Point): OpenPullRequest? = at(point)?.takeIf { Chip.isReviewComments(it.second) }?.first

    /** The pull request whose stack pill is under [point]: a click there lists the layers of its stack. */
    fun stackAt(point: Point): OpenPullRequest? = at(point)?.takeIf { Chip.isStack(it.second) }?.first

    /** The pull request whose issues are under [point]: a click there opens them. */
    fun issuesAt(point: Point): OpenPullRequest? = at(point)?.takeIf { Chip.isIssues(it.second) }?.first

    /** The row under [point] and the component of its drawing there: the row is laid out as it is painted. */
    private fun at(point: Point): Pair<OpenPullRequest, Component?>? {
        val index = locationToIndex(point)
        if (index < 0) return null
        val bounds = getCellBounds(index, index)?.takeIf { it.contains(point) } ?: return null
        val pr = model.getElementAt(index)
        val cell = cellRenderer.getListCellRendererComponent(this, pr, index, isSelectedIndex(index), false)
        cell.setBounds(0, 0, bounds.width, bounds.height)
        fun layout(component: Component) {
            if (component is Container) { component.doLayout(); component.components.forEach(::layout) }
        }
        layout(cell)
        // The label is found also over its icon or the gap between them.
        val under = SwingUtilities.getDeepestComponentAt(cell, point.x - bounds.x, point.y - bounds.y)
        return pr to under
    }

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        if (width != measuredWidth) {
            measuredWidth = width
            rows.allContentsChanged()
        }
    }

    override fun getToolTipText(event: java.awt.event.MouseEvent): String? {
        val index = locationToIndex(event.point)
        if (index < 0 || getCellBounds(index, index)?.contains(event.point) != true) return null
        val pr = model.getElementAt(index)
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
        val chips = mutableListOf<JComponent>()
        value.details?.let { details ->
            details.review?.let { chips += Chip.review(it) }
            details.checks?.let { chips += Chip.checks(it) }
            if (details.hasConflicts) chips += Chip.status(message("pr.conflicts"), StackColors.CLOSED)
            if (details.isBehind) chips += Chip.status(message("pr.behind"), StackColors.QUEUED)
            details.size?.let { size ->
                chips += JPanel(HorizontalLayout(JBUI.scale(3))).apply {
                    isOpaque = false
                    add(JLabel("+${size.additions}").apply { font = JBFont.small(); foreground = StackColors.READY })
                    add(JLabel("−${size.deletions}").apply { font = JBFont.small(); foreground = StackColors.CLOSED })
                }
            }
            chips += labelChips(details.labels, width)
        }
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

// ---- what the cards of every list are made of:

/** [parts], one under another. */
internal fun card(list: JList<*>, isSelected: Boolean, vararg parts: JComponent): JComponent = JPanel().apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    background = RenderingUtil.getBackground(list, isSelected)
    border = JBUI.Borders.empty(8, 10)
    parts.forEachIndexed { index, part ->
        if (index > 0) add(Box.createVerticalStrut(JBUI.scale(3)))
        add(part.apply { alignmentX = Component.LEFT_ALIGNMENT })
    }
}

/** The first two labels, and how many more there are. */
internal fun labelChips(labels: List<PrLabel>, width: Int): List<JComponent> = labels.take(2).map { label ->
    Chip.label(label.name, label.color).apply { text = fitText(label.name, (width - insets.left - insets.right).coerceAtLeast(1), this) }
} + if (labels.size > 2) listOf(Chip.status("+${labels.size - 2}", StackColors.DRAFT)) else emptyList()

/** In as many lines as they need in [width]. */
internal fun chipRows(chips: List<JComponent>, width: Int): JComponent {
    val gap = JBUI.scale(4)
    val rows = mutableListOf<MutableList<JComponent>>()
    var used = 0
    for (chip in chips) {
        val w = chip.preferredSize.width
        if (rows.isEmpty() || used + gap + w > width) { rows += mutableListOf(chip); used = w }
        else { rows.last() += chip; used += gap + w }
    }
    return JPanel().apply {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        rows.forEachIndexed { index, row ->
            if (index > 0) add(Box.createVerticalStrut(JBUI.scale(3)))
            add(JPanel(HorizontalLayout(gap)).apply { isOpaque = false; row.forEach(::add); alignmentX = Component.LEFT_ALIGNMENT })
        }
    }
}

/** [text] as it fits in one line of [width] of [label]. */
internal fun fitText(text: String, width: Int, label: JLabel): String {
    val measure: (String) -> Int = { label.text = it; label.preferredSize.width }
    return TextWrap.fit(text, width, 1, measure).lines.firstOrNull().orEmpty()
}

internal fun shortDate(time: Instant): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(time.atZone(ZoneId.systemDefault()))

private fun formatDate(value: String): String = try {
    shortDate(Instant.parse(value))
} catch (_: java.time.DateTimeException) { value.take(10) }
