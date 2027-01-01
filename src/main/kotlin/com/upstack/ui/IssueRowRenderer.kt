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
import com.upstack.stack.IssueRow
import java.awt.BorderLayout
import java.awt.Component
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer

/** The cards of the issues, as wide as the window: measured again when it changes. */
internal class IssueCards(private val rows: CollectionListModel<IssueRow>) : JBList<IssueRow>(rows) {
    private var measuredWidth = -1
    /** What each group says over its first issue, by the identifier of that one. */
    var headings: Map<String, String> = emptyMap()

    init {
        val renderer = IssueRowRenderer()
        cellRenderer = ListCellRenderer<IssueRow> { list, row, index, selected, focus ->
            val card = renderer.getListCellRendererComponent(list, row, index, selected, focus)
            val heading = headings[row.id] ?: return@ListCellRenderer card
            JPanel(BorderLayout()).apply {
                background = RenderingUtil.getBackground(list, false)
                add(hint(heading).apply { font = JBFont.label().asBold(); border = JBUI.Borders.empty(10, 10, 4, 10) }, BorderLayout.NORTH)
                add(card, BorderLayout.CENTER)
            }
        }
        setExpandableItemsEnabled(false)
        toolTipText = ""
    }

    override fun getScrollableTracksViewportWidth() = true

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        if (width != measuredWidth) {
            measuredWidth = width
            rows.allContentsChanged()
        }
    }

    override fun getToolTipText(event: MouseEvent): String? {
        val index = locationToIndex(event.point)
        if (index < 0 || getCellBounds(index, index)?.contains(event.point) != true) return null
        val issue = model.getElementAt(index)
        return "<html><b>#${issue.number} ${StringUtil.escapeXmlEntities(issue.title)}</b><br>${StringUtil.escapeXmlEntities(message("help.issues.card"))}</html>"
    }
}

/** An issue as the cards of the pull requests: its title and how it is, when and who, and what classifies it. */
internal class IssueRowRenderer : ListCellRenderer<IssueRow> {
    override fun getListCellRendererComponent(list: JList<out IssueRow>, value: IssueRow, index: Int, isSelected: Boolean, cellHasFocus: Boolean): Component {
        val width = (list.width - list.insets.left - list.insets.right - JBUI.scale(20)).coerceAtLeast(1)
        val primary = RenderingUtil.getForeground(list, isSelected)
        val secondary = if (isSelected) primary else NamedColorUtil.getInactiveTextColor()
        val end = JPanel(HorizontalLayout(JBUI.scale(8))).apply {
            isOpaque = false
            if (value.comments > 0) add(Chip.reviewComments(value.comments, secondary))
            add(Chip.status(value.state.text, value.state.color))
        }
        val title = textLabel("", if (value.pinned) AllIcons.General.Pin_tab else null).apply { font = JBFont.label().asBold(); foreground = primary }
        title.text = fitText(value.title, (width - end.preferredSize.width - JBUI.scale(8)).coerceAtLeast(1), title)
        val about = listOfNotNull("#${value.number}", value.createdAt?.let { message("prs.created", shortDate(it)) }, value.author?.let { message("prs.author", it) },
            value.milestone?.title).joinToString(" · ")
        val subtitle = textLabel("").apply { font = JBFont.small(); foreground = secondary; text = fitText(about, width, this) }
        val chips = listOfNotNull<JComponent>(
            value.type?.let { Chip.status(it.name, StackColors.CURRENT) },
            if (value.blocked) Chip.status(message("issue.blocked"), StackColors.CLOSED) else null,
            value.children.takeIf { it.second > 0 }?.let { (done, all) -> Chip.status(message("issue.children", done, all), StackColors.DRAFT) },
            value.pulls.takeIf { it.isNotEmpty() }?.let { pulls -> textLabel(pulls.joinToString(" ") { "#${it.number}" }, AllIcons.Vcs.Merge).apply { font = JBFont.small(); foreground = secondary } },
        ) + labelChips(value.labels, width) +
            listOfNotNull(value.assignees.takeIf { it.isNotEmpty() }?.let { textLabel(it.joinToString(), AllIcons.General.User).apply { font = JBFont.small(); foreground = secondary } })
        return card(list, isSelected, ends(title, end), subtitle, *(if (chips.isEmpty()) emptyArray() else arrayOf(chipRows(chips, width))))
    }
}
