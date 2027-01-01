package com.upstack.ui.kit

import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBUI
import com.upstack.stack.PrLabel
import java.awt.Component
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

/** In one line. */
internal fun chipRow(chips: List<JComponent>): JComponent = JPanel(HorizontalLayout(JBUI.scale(CHIP_GAP))).apply {
    isOpaque = false
    chips.forEach(::add)
}

private const val CHIP_GAP = 4

/** In as many lines as they need in [width]. */
internal fun chipRows(chips: List<JComponent>, width: Int): JComponent {
    val gap = JBUI.scale(CHIP_GAP)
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
            add(chipRow(row).apply { alignmentX = Component.LEFT_ALIGNMENT })
        }
    }
}

/** [text] as it fits in one line of [width] of [label]. */
internal fun fitText(text: String, width: Int, label: JLabel): String {
    val measure: (String) -> Int = { label.text = it; label.preferredSize.width }
    return TextWrap.fit(text, width, 1, measure).lines.firstOrNull().orEmpty()
}

internal fun shortDate(time: Instant): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(time.atZone(ZoneId.systemDefault()))
