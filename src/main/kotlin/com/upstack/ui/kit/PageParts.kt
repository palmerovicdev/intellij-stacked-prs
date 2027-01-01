package com.upstack.ui.kit

import com.intellij.ide.BrowserUtil
import com.intellij.ide.DataManager
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.JBColor
import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.WrapLayout
import com.upstack.UpstackBundle.message
import com.upstack.actions.UpstackAction
import com.upstack.stack.ReviewReport
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.KeyboardFocusManager
import java.awt.LayoutManager
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.Instant
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.plaf.basic.BasicToggleButtonUI

/** Swing's switch that makes a label or a button show `<html>…` as text: what people write on GitHub is never markup. */
internal const val HTML_DISABLE = "html.disable"

internal fun textLabel(text: String, icon: Icon? = null): JBLabel = JBLabel().apply {
    putClientProperty(HTML_DISABLE, true)
    this.text = text
    this.icon = icon
}

internal fun hint(text: String): JBLabel = textLabel(text).apply {
    font = JBFont.small()
    foreground = NamedColorUtil.getInactiveTextColor()
}

internal fun textLink(text: String, help: Help, icon: Icon? = null, action: () -> Unit): ActionLink = ActionLink("") { action() }.apply {
    putClientProperty(HTML_DISABLE, true)
    this.text = text
    if (icon != null) this.icon = icon
    showHelp(help)
}

/** Opens [url] in the browser. */
internal fun webLink(text: String, url: String): ActionLink = textLink(text, Help(message("help.page.open", url))) { BrowserUtil.browse(url) }

/** Where the keyboard is, in what the look and feel does not draw it. */
internal fun JComponent.paintFocus(g: Graphics) {
    if (!isFocusOwner) return
    val g2 = g.create() as Graphics2D
    try {
        GraphicsUtil.setupAAPainting(g2)
        g2.color = JBUI.CurrentTheme.Focus.focusColor()
        val arc = JBUI.scale(6)
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
    } finally {
        g2.dispose()
    }
}

/** Painted again when the keyboard comes and goes, for [paintFocus]. */
internal fun JComponent.followFocus() = addFocusListener(object : FocusListener {
    override fun focusGained(e: FocusEvent) = repaint()
    override fun focusLost(e: FocusEvent) = repaint()
})

/** It is pressed as a button is: a click, Enter or Space. */
internal fun JComponent.onPress(run: () -> Unit) {
    isFocusable = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    followFocus()
    addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) { if (SwingUtilities.isLeftMouseButton(e)) run() }
    })
    for (key in listOf(KeyEvent.VK_SPACE, KeyEvent.VK_ENTER)) registerKeyboardAction({ run() }, KeyStroke.getKeyStroke(key, 0), JComponent.WHEN_FOCUSED)
}

internal fun iconLink(icon: Icon, name: String, help: Help, action: (JComponent) -> Unit): ActionLink = object : ActionLink("") {
    override fun paintComponent(g: Graphics) { super.paintComponent(g); paintFocus(g) }
}.apply {
    followFocus()
    this.icon = icon
    accessibleContext.accessibleName = name
    addActionListener { action(this) }
    showHelp(help)
}

internal fun row(vararg parts: JComponent, gap: Int = 8): JPanel = JPanel(HorizontalLayout(JBUI.scale(gap))).apply {
    isOpaque = false
    parts.forEach(::add)
}

internal fun column(vararg parts: JComponent, gap: Int = 6): JPanel = JPanel(VerticalLayout(JBUI.scale(gap))).apply {
    isOpaque = false
    parts.forEach(::add)
}

/** [start] takes the room [end] leaves. */
internal fun ends(start: JComponent, end: JComponent?): JPanel = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
    isOpaque = false
    add(start, BorderLayout.CENTER)
    end?.let { add(it, BorderLayout.EAST) }
}

/** The box GitHub draws around a comment, a conversation or the description. */
internal fun box(content: JComponent): JPanel = JPanel(BorderLayout()).apply {
    isOpaque = false
    border = BorderFactory.createCompoundBorder(RoundedLineBorder(JBColor.border(), JBUI.scale(10)), JBUI.Borders.empty(8, 12))
    add(content, BorderLayout.CENTER)
}

/** Its parts in a line, and in as many as they need when the window is narrow. */
internal class WrapRow(vararg parts: JComponent) : JPanel(WrapLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4))) {
    init {
        isOpaque = false
        parts.forEach(::add)
    }

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val changed = width != this.width
        super.setBounds(x, y, width, height)
        if (changed) revalidate()
    }
}

/** "opened 3 minutes ago": counted again each time the page refreshes. */
internal class AgeLabel(private val time: Instant?, now: Instant, private val say: (String) -> String = { it }) : JBLabel() {
    init {
        font = JBFont.small()
        foreground = NamedColorUtil.getInactiveTextColor()
        putClientProperty(HTML_DISABLE, true)
        refresh(now)
    }

    fun refresh(now: Instant) {
        val shown = say(ReviewReport.ago(time, now).orEmpty())
        if (shown != text) text = shown
    }
}

/** A text area of the page. Its caret moves the page only while it is written in: otherwise the page would open at it. */
internal open class PageTextArea(text: String = "", rows: Int = 0, columns: Int = 0) : JBTextArea(text, rows, columns) {
    init {
        font = JBFont.label()
        // As in a web page: Tab goes on to the buttons, and the lists of Markdown are made with their own one.
        setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null)
        setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null)
    }

    override fun scrollRectToVisible(rect: Rectangle) {
        if (isFocusOwner) super.scrollRectToVisible(rect)
    }
}

/** One of a few choices side by side: the chosen one is filled. A toggle button of the IDE looks the same either way. */
internal class ChoiceButton(text: String, chosen: Boolean = false) : JToggleButton(text, chosen) {
    init {
        isOpaque = false
        isContentAreaFilled = false
        isRolloverEnabled = true
        border = JBUI.Borders.empty(4, 10)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    override fun updateUI() = setUI(BasicToggleButtonUI())

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(8)
            if (isSelected || model.isRollover) {
                g2.color = if (isSelected) JBUI.CurrentTheme.ActionButton.pressedBackground() else JBUI.CurrentTheme.ActionButton.hoverBackground()
                g2.fillRoundRect(0, 0, width, height, arc, arc)
            }
            if (isFocusOwner) {
                g2.color = JBUI.CurrentTheme.Focus.focusColor()
                g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
            }
            // Drawn here: the button's own painting cuts the text when the screen's font is a hair wider than its size.
            UISettings.setupAntialiasing(g2)
            g2.font = font
            g2.color = if (isSelected) JBUI.CurrentTheme.Label.foreground() else NamedColorUtil.getInactiveTextColor()
            val metrics = g2.fontMetrics
            g2.drawString(text, (width - metrics.stringWidth(text)) / 2, (height - metrics.height) / 2 + metrics.ascent)
        } finally {
            g2.dispose()
        }
    }
}

/** A field that grows with its text, with no width of its own. */
internal class GrowingArea(placeholder: String) : PageTextArea() {
    init {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = placeholder
        getAccessibleContext().accessibleName = placeholder
        border = BorderFactory.createCompoundBorder(RoundedLineBorder(JBColor.border(), JBUI.scale(8)), JBUI.Borders.empty(5, 8))
        // Tab goes to the next control, as in any form.
        setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null)
        setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null)
    }

    override fun getPreferredSize(): Dimension =
        if (width <= 0) Dimension(JBUI.scale(80), rowHeight + insets.top + insets.bottom)
        else super.getPreferredSize().apply { width = JBUI.scale(80) }

    override fun getMinimumSize(): Dimension = preferredSize
}

/**
 * A place of the page that is made again only when what it shows changes: a refresh that brings nothing new
 * touches nothing, and one that does keeps the keyboard where it was if the field is still there.
 */
internal class Slot : JPanel(BorderLayout()) {
    private var shown: Any? = null

    init {
        isOpaque = false
    }

    fun show(data: Any, build: () -> JComponent) {
        if (data == shown) return
        shown = data
        keepingFocus(this) {
            removeAll()
            add(build(), BorderLayout.CENTER)
        }
    }
}

/** Runs [change], which may take components out of [container] and put them back, and gives the focus back to the one that had it. */
internal fun keepingFocus(container: Container, change: () -> Unit) {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner?.takeIf { SwingUtilities.isDescendingFrom(it, container) }
    change()
    container.revalidate()
    container.repaint()
    if (owner != null && SwingUtilities.isDescendingFrom(owner, container)) owner.requestFocusInWindow()
}

internal fun componentsOf(component: Component): Sequence<Component> = sequence {
    yield(component)
    if (component is Container) component.components.forEach { yieldAll(componentsOf(it)) }
}

/** The page: [top], [bottom] and, on their right or, in a narrow window, between them, [side]. */
internal class PagePanel(private val top: JComponent, private val side: JComponent, private val bottom: JComponent) : JPanel(), Scrollable {
    init {
        layout = object : LayoutManager {
            override fun addLayoutComponent(name: String?, comp: Component?) = Unit
            override fun removeLayoutComponent(comp: Component?) = Unit
            override fun minimumLayoutSize(parent: Container): Dimension = Dimension(0, 0)
            override fun preferredLayoutSize(parent: Container): Dimension = Dimension(JBUI.scale(300), arrange(parent.width, false))
            override fun layoutContainer(parent: Container) { arrange(parent.width, true) }
        }
        listOf(top, side, bottom).forEach(::add)
    }

    /** With its side folded to one line, the rest takes the whole width under it. */
    var sideFolded = false
        set(value) {
            field = value
            revalidate()
        }

    val isWide: Boolean get() = width >= JBUI.scale(WIDE)

    private fun arrange(width: Int, apply: Boolean): Int {
        val pad = JBUI.scale(PAD)
        val gap = JBUI.scale(GAP)
        fun place(part: JComponent, x: Int, y: Int, room: Int): Int {
            if (apply) part.setBounds(x, y, room, part.height)
            val height = part.preferredSize.height
            if (apply) part.setBounds(x, y, room, height)
            return y + height
        }
        if (width >= JBUI.scale(WIDE)) {
            val sideWidth = JBUI.scale(SIDE)
            if (sideFolded) {
                val under = place(side, width - pad - sideWidth, pad, sideWidth) + gap
                return place(bottom, pad, place(top, pad, under, width - 2 * pad) + gap, width - 2 * pad) + pad
            }
            val main = width - 2 * pad - 2 * gap - sideWidth
            val below = place(bottom, pad, place(top, pad, pad, main) + gap, main)
            return maxOf(below, place(side, width - pad - sideWidth, pad, sideWidth)) + pad
        }
        val main = maxOf(1, width - 2 * pad)
        return place(bottom, pad, place(side, pad, place(top, pad, pad, main) + gap, main) + gap, main) + pad
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width
    override fun getScrollableTracksViewportWidth(): Boolean = true
    override fun getScrollableTracksViewportHeight(): Boolean = false

    private companion object {
        const val WIDE = 780
        const val SIDE = 230
        const val PAD = 12
        const val GAP = 14
    }
}

/** [section]: what starts over it, with its name or with none. With [children] it opens them, and does nothing itself. */
internal class MenuItem(
    val text: String, val help: Help, val icon: Icon? = null, val section: String? = null, val children: List<MenuItem> = emptyList(), val run: () -> Unit,
)

/** The options behind a "…", each with its help on hover. [at]: where the mouse was; null: under [anchor]. */
internal fun showMenu(anchor: JComponent, items: List<MenuItem>, at: Point? = null) {
    val group = menuGroup(items)
    JBPopupFactory.getInstance().createActionGroupPopup(
        null, group, DataManager.getInstance().getDataContext(anchor), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true,
    ).apply { if (at == null) showUnderneathOf(anchor) else show(RelativePoint(anchor, at)) }
}

/** As the other, in the middle of the window, where there is nothing to open it from. */
internal fun showMenu(project: Project, title: String, items: List<MenuItem>) = JBPopupFactory.getInstance().createActionGroupPopup(
    title, menuGroup(items), DataManager.getInstance().getDataContext(WindowManager.getInstance().getFrame(project)?.rootPane), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true,
).showCenteredInCurrentWindow(project)

private fun menuGroup(items: List<MenuItem>): DefaultActionGroup = DefaultActionGroup().apply {
    for (item in items) {
        item.section?.let { addSeparator(it.ifEmpty { null }) }
        if (item.children.isNotEmpty()) add(menuGroup(item.children).apply {
            isPopup = true
            templatePresentation.setText(item.text, false)
            templatePresentation.icon = item.icon
            templatePresentation.showHelp(item.help)
        }) else add(object : UpstackAction(item.icon) {
            init { templatePresentation.setText(item.text, false) }
            override fun help(e: AnActionEvent): Help = item.help
            override fun updateState(e: AnActionEvent) { e.presentation.isEnabled = item.help.off == null }
            override fun actionPerformed(e: AnActionEvent) = item.run()
        })
    }
}
