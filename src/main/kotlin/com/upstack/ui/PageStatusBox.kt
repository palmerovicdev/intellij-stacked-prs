package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.stack.CheckStatus
import com.upstack.stack.MergeStatus
import com.upstack.stack.OverviewCheck
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.ReviewDecision
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewState
import com.upstack.stack.ReviewThread
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/** What the box at the top of the page opens under its tiles. */
internal enum class StatusPart { MERGE, CHECKS, COMMENTS, APPROVALS }

/**
 * The box at the top of the page of a pull request, as GitHub's: whether it can be merged and why not, and three
 * tiles with how the checks, the conversations and the approvals are. A click on one lists what it counts.
 */
internal class PageStatusBox(private val page: PrPage, private val onOpen: (StatusPart?) -> Unit) {

    data class Data(
        val pr: PullRequestOverview, val checks: List<OverviewCheck>?, val threads: List<ReviewThread>?,
        val open: StatusPart?, val closedGroups: Set<CheckStatus>,
    )

    // The same list for every refresh, with other rows: it stays scrolled where it was.
    private val checkRows = Column().apply { border = JBUI.Borders.empty() }
    private val checkScroll = JBScrollPane(checkRows, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
        border = JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
    }

    fun build(data: Data, toggleGroup: (CheckStatus) -> Unit): JComponent {
        val status = MergeStatus.of(data.pr, data.checks, data.threads)
        val key = status.name.lowercase()
        val headline = ends(
            column(
                textLabel(message("page.merge.$key"), DotsIcon(colorOf(status))).apply { font = JBFont.h4().asBold() },
                WrappingText(message("page.merge.$key.detail", data.pr.base), textColor = com.intellij.util.ui.NamedColorUtil.getInactiveTextColor()),
                gap = 2,
            ),
            JPanel(BorderLayout()).apply {
                isOpaque = false
                add(JButton(message("page.merge.view")).apply {
                    showHelp(Help(message("help.page.merge.view")))
                    addActionListener { onOpen(StatusPart.MERGE.takeIf { data.open != it }) }
                }, BorderLayout.NORTH)
            },
        )
        val tiles = JPanel(GridLayout(1, 3, JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(checksTile(data))
            add(commentsTile(data))
            add(approvalsTile(data))
        }
        val content = column(headline, tiles, gap = 10)
        when (data.open) {
            StatusPart.MERGE -> content.add(mergeList(data))
            StatusPart.CHECKS -> content.add(checkList(data, toggleGroup))
            StatusPart.COMMENTS -> content.add(threadList(data))
            StatusPart.APPROVALS -> content.add(approvalList(data.pr))
            null -> Unit
        }
        return box(content)
    }

    // ---------------------------------------------------------------- tiles

    private fun checksTile(data: Data): JComponent {
        val checks = data.checks
        val by = checks.orEmpty().groupingBy { it.check.status }.eachCount()
        val failed = (by[CheckStatus.FAIL] ?: 0) + (by[CheckStatus.CANCELLED] ?: 0)
        val running = by[CheckStatus.PENDING] ?: 0
        val detail = when {
            checks == null -> message("page.unknown")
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
            threads == null -> message("page.unknown")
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
            listOf(color to pr.approvals + changes, StackColors.RAIL to missing))
    }

    internal inner class Tile(val part: StatusPart, title: String, val detail: String, private val open: StatusPart?, segments: List<Pair<Color, Int>>) :
        JPanel(BorderLayout(0, JBUI.scale(6))) {
        init {
            isOpaque = false
            isFocusable = true
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            val selected = open == part
            border = javax.swing.BorderFactory.createCompoundBorder(
                com.intellij.ui.RoundedLineBorder(if (selected) StackColors.CURRENT else JBColor.border(), JBUI.scale(8)), JBUI.Borders.empty(6, 8),
            )
            add(ends(column(textLabel(title).apply { font = JBFont.label().asBold() }, hint(detail), gap = 0),
                textLabel("", if (selected) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight)), BorderLayout.CENTER)
            add(Bar(segments), BorderLayout.SOUTH)
            getAccessibleContext().accessibleName = "$title, $detail"
            showHelp(Help(message("help.page.tile.${part.name.lowercase()}")))
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) { if (SwingUtilities.isLeftMouseButton(e)) toggle() }
            })
            for (key in listOf(KeyEvent.VK_SPACE, KeyEvent.VK_ENTER)) {
                registerKeyboardAction({ toggle() }, KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
            }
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

    /** Each thing merging depends on, and how it is. */
    private fun mergeList(data: Data): JComponent {
        val pr = data.pr
        val required = data.checks.orEmpty().filter { it.required }
        val open = data.threads.orEmpty().count { !it.resolved }
        val lines = buildList {
            add(when (pr.mergeable) {
                "CONFLICTING" -> BAD to message("page.need.conflicts", pr.base)
                "MERGEABLE" -> GOOD to message("page.need.no.conflicts", pr.base)
                else -> WAIT to message("page.need.mergeable.unknown")
            })
            add(when (pr.decision) {
                ReviewDecision.APPROVED -> GOOD to message("page.need.approved")
                ReviewDecision.CHANGES_REQUESTED -> BAD to message("page.need.changes")
                ReviewDecision.REVIEW_REQUIRED -> WAIT to message("page.need.review", (pr.missingApprovals ?: 1).toString())
                null -> GOOD to message("page.need.no.review")
            })
            add(when {
                data.checks == null -> WAIT to message("page.need.checks.unknown")
                required.any { it.check.needsAttention } -> BAD to message("page.need.checks.failed", required.count { it.check.needsAttention }.toString())
                required.any { it.check.status == CheckStatus.PENDING } ->
                    WAIT to message("page.need.checks.running", required.count { it.check.status == CheckStatus.PENDING }.toString())
                required.isEmpty() -> GOOD to message("page.need.checks.none")
                else -> GOOD to message("page.need.checks.passed", required.size.toString())
            })
            if (open > 0) add((if (pr.requiresResolution) BAD else GOOD) to message(if (pr.requiresResolution) "page.need.threads" else "page.need.threads.optional", open.toString()))
            if (pr.mergeState == "BEHIND") add(BAD to message("page.need.behind", pr.base))
        }
        val list = column(*lines.map { (icon, text) -> WrappingText(text, icon) }.toTypedArray())
        list.add(webLink(message("page.open.github"), pr.url))
        return list
    }

    private fun checkList(data: Data, toggleGroup: (CheckStatus) -> Unit): JComponent {
        val checks = data.checks ?: return hint(message("page.unknown"))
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
        val icon = when (check.status) {
            CheckStatus.PASS -> GOOD
            CheckStatus.SKIPPED -> AllIcons.RunConfigurations.TestIgnored
            CheckStatus.PENDING -> WAIT
            else -> BAD
        }
        return ends(row(textLabel("", icon), name, ago), if (item.required) Chip.status(message("page.check.required"), StackColors.DRAFT) else null)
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

    private fun approvalList(pr: PullRequestOverview): JComponent {
        if (pr.reviewers.isEmpty()) return hint(message("page.reviewers.none"))
        return column(*pr.reviewers.map { row(textLabel(it.name, page.avatar(it.name)), textLabel("", reviewIcon(it.state)), hint(reviewText(it.state))) }.toTypedArray())
    }

    companion object {
        val GOOD: Icon = AllIcons.General.InspectionsOK
        val BAD: Icon = AllIcons.General.Error
        val WAIT: Icon = AllIcons.General.Warning
        private const val LIST_HEIGHT = 320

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
