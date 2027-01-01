package com.upstack.ui.pr

import com.intellij.icons.AllIcons
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.mergePrHelp
import com.upstack.stack.CheckStatus
import com.upstack.stack.MergeStatus
import com.upstack.stack.NextStep
import com.upstack.stack.OverviewCheck
import com.upstack.stack.PrReviewer
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.PullRequestState
import com.upstack.stack.ReviewDecision
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewState
import com.upstack.stack.ReviewThread
import com.upstack.ui.kit.AgeLabel
import com.upstack.ui.kit.CheckIcons
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.Column
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.onPress
import com.upstack.ui.kit.paintFocus
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import com.upstack.ui.kit.webLink
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagLayout
import java.awt.GridLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/** What the box at the top of the page opens under its tiles. */
internal enum class StatusPart { CHECKS, COMMENTS, APPROVALS }

/**
 * The box at the top of the page of a pull request, as GitHub's: whether it can be merged and why not, and three
 * tiles with how the checks, the conversations and the approvals are. A click on one lists what it counts.
 */
internal class PageStatusBox(private val page: PrPage, private val onOpen: (StatusPart?) -> Unit) {

    data class Data(
        val pr: PullRequestOverview, val checks: List<OverviewCheck>?, val threads: List<ReviewThread>?,
        val open: StatusPart?, val closedGroups: Set<CheckStatus>, val othersOpen: Boolean,
        /** The ones that are null are still being read. */
        val reading: Boolean = false,
    )

    // The same list for every refresh, with other rows: it stays scrolled where it was.
    private val checkRows = Column().apply { border = JBUI.Borders.empty() }
    private val checkScroll = JBScrollPane(checkRows, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
        border = JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
    }

    fun build(data: Data, toggleGroup: (CheckStatus) -> Unit): JComponent {
        // What the checks or the conversations may still change is not said until they are there.
        val waits = data.reading && (data.checks == null || data.threads == null)
        val status = MergeStatus.of(data.pr, data.checks, data.threads).let { if (waits && it !in SURE) MergeStatus.UNKNOWN else it }
        val key = if (waits && status == MergeStatus.UNKNOWN) "reading" else status.name.lowercase()
        val text = column(
            textLabel(message("page.merge.$key")).apply { font = JBFont.h4().asBold() },
            WrappingText(message("page.merge.$key.detail", data.pr.base), textColor = com.intellij.util.ui.NamedColorUtil.getInactiveTextColor()),
            gap = 2,
        )
        val headline = JPanel(BorderLayout(JBUI.scale(12), 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(10, 12)
            add(textLabel("", StatusIcon(colorOf(status))), BorderLayout.WEST)
            add(text, BorderLayout.CENTER)
            if (data.pr.state == PullRequestState.OPEN) {
                // In the middle of the height and as tall as a button is.
                add(JPanel(GridBagLayout()).apply { isOpaque = false; add(stepButton(status, data, waits && status == MergeStatus.UNKNOWN)) }, BorderLayout.EAST)
            }
        }
        val tiles = JPanel(GridLayout(1, 3)).apply {
            isOpaque = false
            add(checksTile(data))
            add(commentsTile(data))
            add(approvalsTile(data))
        }
        val listed = when (data.open) {
            StatusPart.CHECKS -> checkList(data, toggleGroup)
            StatusPart.COMMENTS -> threadList(data)
            StatusPart.APPROVALS -> approvalList(data)
            null -> null
        }
        return Frame(column(headline, tiles, gap = 0).apply {
            listed?.let { add(JPanel(BorderLayout()).apply { isOpaque = false; border = JBUI.Borders.empty(10, 12); add(it) }) }
        })
    }

    /** The next step to merge it; with none from here, the merge, off and with what stops it. Auto-merge is in the menu of the list. */
    private fun stepButton(status: MergeStatus, data: Data, reading: Boolean): JButton {
        val step = if (reading) null else NextStep.of(status, data.pr, data.threads)
        return JButton(message("page.step.${(step ?: NextStep.MERGE).name.lowercase()}")).apply {
            isEnabled = step != null
            showHelp(when (step) {
                null -> Help(mergePrHelp(page.target).text, off = message("page.merge.${if (reading) "reading" else status.name.lowercase()}.detail", data.pr.base))
                // While GitHub has not said whether it can, the window reads it again before merging.
                NextStep.MERGE -> mergePrHelp(page.target)
                else -> Help(message("help.page.step.${step.name.lowercase()}"), page.commandsOf(step))
            })
            addActionListener { step?.let(page::take) }
        }
    }

    // ---------------------------------------------------------------- tiles

    private fun checksTile(data: Data): JComponent {
        val checks = data.checks
        val by = checks.orEmpty().groupingBy { it.check.status }.eachCount()
        val failed = (by[CheckStatus.FAIL] ?: 0) + (by[CheckStatus.CANCELLED] ?: 0)
        val running = by[CheckStatus.PENDING] ?: 0
        val detail = when {
            checks == null -> message(if (data.reading) "page.reading" else "page.unknown")
            checks.isEmpty() -> message("page.checks.none")
            failed > 0 -> message("page.checks.failed", failed.toString())
            running > 0 -> message("page.checks.running", running.toString())
            else -> message("page.checks.passed", (by[CheckStatus.PASS] ?: 0).toString())
        }
        return Tile(StatusPart.CHECKS, message("page.tile.checks"), detail, data.open, listOf(
            StackColors.READY to (by[CheckStatus.PASS] ?: 0), StackColors.CLOSED to failed, StackColors.QUEUED to running,
            StackColors.RAIL to (by[CheckStatus.SKIPPED] ?: 0),
        ))
    }

    private fun commentsTile(data: Data): JComponent {
        val threads = data.threads
        val open = threads.orEmpty().count { !it.resolved }
        val detail = when {
            threads == null -> message(if (data.reading) "page.reading" else "page.unknown")
            threads.isEmpty() -> message("page.comments.none")
            open == 0 -> message("page.comments.resolved")
            else -> message("page.comments.unresolved", open.toString())
        }
        return Tile(StatusPart.COMMENTS, message("page.tile.comments"), detail, data.open,
            listOf(StackColors.READY to threads.orEmpty().size - open, StackColors.RAIL to open))
    }

    private fun approvalsTile(data: Data): JComponent {
        val pr = data.pr
        val missing = pr.missingApprovals ?: if (pr.decision == ReviewDecision.REVIEW_REQUIRED) 1 else 0
        val detail = when {
            pr.decision == ReviewDecision.CHANGES_REQUESTED -> message("page.approvals.changes")
            missing > 0 -> message("page.approvals.missing", missing.toString())
            pr.approvals > 0 -> message("page.approvals.done", pr.approvals.toString())
            else -> message("page.approvals.none")
        }
        val color = if (pr.decision == ReviewDecision.CHANGES_REQUESTED) StackColors.CLOSED else if (missing > 0) StackColors.QUEUED else StackColors.READY
        val changes = pr.reviewers.count { it.state == ReviewState.CHANGES_REQUESTED }
        return Tile(StatusPart.APPROVALS, message("page.tile.approvals"), detail, data.open,
            // Never all gray while one is missing, as on GitHub.
            listOf(color to (pr.approvals + changes).coerceAtLeast(if (missing > 0) 1 else 0), StackColors.RAIL to missing))
    }

    internal inner class Tile(val part: StatusPart, title: String, val detail: String, private val open: StatusPart?, segments: List<Pair<Color, Int>>) :
        JPanel(BorderLayout(0, JBUI.scale(6))) {
        init {
            isOpaque = false
            val selected = open == part
            // One strip: lines between the tiles, and none under the open one, which goes on in its list.
            border = javax.swing.BorderFactory.createCompoundBorder(
                JBUI.Borders.customLine(JBColor.border(), 1, if (part == StatusPart.entries.first()) 0 else 1, if (open == null || selected) 0 else 1, 0),
                JBUI.Borders.empty(10, 12, if (selected) 11 else 10, 12),
            )
            add(ends(row(textLabel(title).apply { font = JBFont.label().asBold() }, hint(detail)),
                textLabel("", if (selected) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight)), BorderLayout.CENTER)
            add(Bar(segments), BorderLayout.SOUTH)
            getAccessibleContext().accessibleName = "$title, $detail"
            showHelp(Help(message("help.page.tile.${part.name.lowercase()}")))
            onPress(::toggle)
        }

        override fun paintComponent(g: Graphics) {
            if (open != part) {
                g.color = JBUI.CurrentTheme.ActionButton.hoverBackground()
                g.fillRect(0, 0, width, height)
            }
            paintFocus(g)
        }

        fun toggle() = onOpen(part.takeIf { it != open })
    }

    /** The bar of a tile: a piece per color, as long as how many it counts. */
    private class Bar(segments: List<Pair<Color, Int>>) : JComponent() {
        private val pieces = segments.filter { it.second > 0 }

        override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(40), JBUI.scale(6))

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                GraphicsUtil.setupAAPainting(g2)
                val total = pieces.sumOf { it.second }
                if (total == 0) {
                    g2.color = StackColors.RAIL
                    g2.fillRoundRect(0, 0, width, height, height, height)
                    return
                }
                g2.clip(java.awt.geom.RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), height.toFloat(), height.toFloat()))
                var counted = 0
                for ((color, count) in pieces) {
                    val x = width * counted / total
                    counted += count
                    g2.color = color
                    g2.fillRect(x, 0, width * counted / total - x - if (counted < total) JBUI.scale(1) else 0, height)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    // ---------------------------------------------------------------- what each tile lists

    private fun checkList(data: Data, toggleGroup: (CheckStatus) -> Unit): JComponent {
        val checks = data.checks ?: return hint(message(if (data.reading) "page.reading" else "page.unknown"))
        val list = checkRows.apply { removeAll() }
        GROUPS.forEach { (status, key) ->
            val group = checks.filter { it.check.status == status }.sortedBy { it.title.lowercase() }
            if (group.isEmpty()) return@forEach
            val closed = status in data.closedGroups
            list.add(textLink(message("page.checks.group.$key", group.size.toString()), Help(message("help.page.checks.group")),
                if (closed) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown) { toggleGroup(status) })
            if (!closed) group.forEach { list.add(checkRow(it)) }
        }
        val capped = object : JPanel(BorderLayout()) {
            override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(80), minOf(list.preferredSize.height, JBUI.scale(LIST_HEIGHT)))
        }.apply { isOpaque = false; add(checkScroll) }
        return column(row(page.checksLink()), capped)
    }

    private fun checkRow(item: OverviewCheck): JComponent {
        val check = item.check
        val ago = AgeLabel(check.completedAt ?: check.startedAt, page.now()) { ago ->
            when {
                check.description.isNotEmpty() && check.workflow.isEmpty() -> "— ${check.description}"
                check.status == CheckStatus.SKIPPED -> message("page.check.skipped", ago)
                check.status == CheckStatus.PENDING -> message("page.check.running", ago)
                check.duration == null -> ago
                check.status == CheckStatus.PASS -> message("page.check.passed", check.duration.orEmpty())
                else -> message("page.check.failed", check.duration.orEmpty())
            }
        }
        val name = if (check.link.isEmpty()) textLabel(item.title) else webLink(item.title, check.link)
        return ends(row(textLabel("", CheckIcons.of(check.status)), name, ago), if (item.required) Chip.status(message("page.check.required"), StackColors.DRAFT) else null)
    }

    private fun threadList(data: Data): JComponent {
        val open = data.threads?.filter { !it.resolved } ?: return hint(message("page.unknown"))
        if (open.isEmpty()) return hint(message("page.comments.resolved"))
        return column(*open.map { thread ->
            val place = thread.path.substringAfterLast('/') + (ReviewReport.lines(thread)?.let { ":$it" } ?: "")
            row(
                textLink(place, Help(message("help.page.thread.go", thread.path)), AllIcons.General.Balloon) { page.goTo(thread) },
                hint(page.openingOf(thread)),
            )
        }.toTypedArray())
    }

    private fun approvalList(data: Data): JComponent {
        val all = data.pr.reviewers
        if (all.isEmpty()) return hint(message("page.reviewers.none"))
        return column(*reviewerRows(page, all, data.othersOpen) { reviewer ->
            row(textLabel(reviewer.name, page.avatar(reviewer.name)).apply { font = JBFont.label().asBold() },
                hint(message("page.reviewer.said.${(reviewer.state ?: ReviewState.PENDING).name.lowercase()}")))
        }.toTypedArray())
    }

    /** The rounded box around it all: the tiles reach its sides, so what they paint is cut at its corners. */
    private class Frame(content: JComponent) : JPanel(BorderLayout()) {
        init {
            isOpaque = false
            border = com.intellij.ui.RoundedLineBorder(JBColor.border(), JBUI.scale(ARC))
            add(content, BorderLayout.CENTER)
        }

        override fun paintChildren(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                val arc = JBUI.scale(ARC).toFloat()
                g2.clip(java.awt.geom.RoundRectangle2D.Float(1f, 1f, width - 2f, height - 2f, arc, arc))
                super.paintChildren(g2)
            } finally {
                g2.dispose()
            }
        }
    }

    /** How the merge is, as GitHub draws it: a clock while it waits, a tick or a cross in a circle with a halo. */
    private class StatusIcon(private val color: Color) : Icon {
        override fun getIconWidth(): Int = JBUI.scale(36)
        override fun getIconHeight(): Int = JBUI.scale(36)

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                GraphicsUtil.setupAAPainting(g2)
                g2.translate(x, y)
                val unit = iconWidth / 36.0
                g2.scale(unit, unit)
                g2.color = ColorUtil.withAlpha(color, 0.2)
                g2.fillOval(0, 0, 36, 36)
                g2.color = color
                g2.fillOval(6, 6, 24, 24)
                g2.color = Color.WHITE
                g2.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                when (color) {
                    StackColors.READY, StackColors.MERGED -> g2.drawPolyline(intArrayOf(13, 17, 23), intArrayOf(18, 22, 14), 3)
                    StackColors.CLOSED -> { g2.drawLine(14, 14, 22, 22); g2.drawLine(22, 14, 14, 22) }
                    StackColors.DRAFT -> g2.drawLine(13, 18, 23, 18)
                    else -> g2.drawPolyline(intArrayOf(18, 18, 22), intArrayOf(12, 18, 20), 3)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {
        /** Neither the checks nor the conversations change these. */
        private val SURE = setOf(MergeStatus.MERGED, MergeStatus.CLOSED, MergeStatus.DRAFT, MergeStatus.CONFLICTS)
        val GOOD: Icon = AllIcons.General.InspectionsOK
        val BAD: Icon = AllIcons.General.Error
        private const val LIST_HEIGHT = 320
        private const val ARC = 10
        private val REQUIRED = IconLoader.getIcon("/icons/codeOwner.svg", PageStatusBox::class.java)

        /** Who is asked or gave a verdict and, behind a link, who only commented. [who]: how each one is named. */
        fun reviewerRows(page: PrPage, all: List<PrReviewer>, othersOpen: Boolean, who: (PrReviewer) -> JComponent): List<JComponent> {
            fun line(reviewer: PrReviewer): JComponent {
                val said = textLabel("", reviewIcon(reviewer.state)).apply { toolTipText = reviewText(reviewer.state) }
                val shield = textLabel("", REQUIRED).apply { showHelp(Help(message("help.page.reviewer.required"))) }
                return ends(who(reviewer), if (reviewer.required) row(shield, said) else said)
            }
            val (others, main) = all.partition { it.additional }
            if (main.isEmpty() || others.isEmpty()) return all.map(::line)
            val text = if (others.size == 1) message("page.reviewers.additional.one") else message("page.reviewers.additional", others.size.toString())
            val link = textLink(text, Help(message("help.page.reviewers.additional")),
                if (othersOpen) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight) { page.toggleOtherReviewers() }
            return main.map(::line) + row(link) + if (othersOpen) others.map(::line) else emptyList()
        }

        /** What needs looking at first; then as GitHub lists them. */
        private val GROUPS = listOf(
            CheckStatus.FAIL to "fail", CheckStatus.CANCELLED to "cancelled", CheckStatus.PENDING to "pending",
            CheckStatus.SKIPPED to "skipped", CheckStatus.PASS to "pass",
        )

        private fun colorOf(status: MergeStatus): Color = when (status) {
            MergeStatus.MERGED -> StackColors.MERGED
            MergeStatus.READY -> StackColors.READY
            MergeStatus.CLOSED, MergeStatus.CONFLICTS, MergeStatus.CHECKS_FAILED, MergeStatus.CHANGES_REQUESTED -> StackColors.CLOSED
            MergeStatus.DRAFT, MergeStatus.UNKNOWN -> StackColors.DRAFT
            else -> StackColors.QUEUED
        }

        fun reviewIcon(state: ReviewState?): Icon = when (state) {
            ReviewState.APPROVED -> GOOD
            ReviewState.CHANGES_REQUESTED -> BAD
            ReviewState.COMMENTED -> AllIcons.General.Balloon
            else -> DotsIcon(StackColors.QUEUED)
        }

        fun reviewText(state: ReviewState?): String = message("page.reviewer.${(state ?: ReviewState.PENDING).name.lowercase()}")
    }
}
