package com.upstack.ui.page

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import com.upstack.UpstackBundle.message
import com.upstack.stack.Named
import com.upstack.stack.References
import com.upstack.stack.ReviewMarkdown
import com.upstack.stack.Task
import com.upstack.stack.Tasks
import com.upstack.ui.kit.Copying
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.showMenu
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent
import javax.swing.text.AttributeSet
import javax.swing.text.View
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.StyleSheet
import kotlin.math.ceil

/**
 * A review comment as GitHub shows it ([ReviewMarkdown]): bold, `code` on its own background,
 * code blocks, lists, quotes, links that open in the browser and images as chips. Selectable.
 * As [WrappingText]: no width of its own, and as tall as its text at the width it is given. The issues and pull requests
 * it names open here: [nameOf] says what the one at an address is. [onTick]: its checks are ticked where they are read.
 */
internal class MarkdownView(
    markdown: String, private val repository: String? = null, private val nameOf: (address: String) -> Named? = { null },
    onTick: ((Task, Boolean) -> Unit)? = null,
) : JEditorPane() {
    private val tasks = if (onTick == null) emptyList() else Tasks.of(markdown)

    init {
        isEditable = false
        isOpaque = false
        border = JBUI.Borders.empty()
        editorKit = HTMLEditorKitBuilder().withWordWrapViewFactory().withStyleSheet(styles()).build()
        putClientProperty(HONOR_DISPLAY_PROPERTIES, true)
        font = JBFont.label()
        foreground = UIUtil.getLabelForeground()
        text = "<html>${titled(ReviewMarkdown.html(markdown, repository, checks = tasks.isNotEmpty()))}</html>"
        toolTipText = ""
        // Only web addresses reach the browser, whatever the HTML says.
        addHyperlinkListener { event ->
            val address = event.url?.toString() ?: event.description
            if (event.eventType != HyperlinkEvent.EventType.ACTIVATED || address == null) return@addHyperlinkListener
            val task = taskAt(address)
            if (task != null) onTick?.invoke(task, !task.checked) else if (isPage(address)) GitHubLinks.open(this, address)
            else if (ReviewMarkdown.isWeb(address)) BrowserUtil.browse(address)
        }
        addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val address = linkAt(Point(x, y))?.takeIf(ReviewMarkdown::isWeb) ?: return
                showMenu(this@MarkdownView, menu(address), Point(x, y))
            }
        })
    }

    /** The issue or pull request at [address], of this GitHub, has its page here. */
    private fun isPage(address: String): Boolean =
        repository != null && References.parse(address)?.let { repository.startsWith("https://${it.repo.host}/", ignoreCase = true) } == true

    private fun taskAt(address: String): Task? =
        if (address.startsWith(ReviewMarkdown.TASK)) address.removePrefix(ReviewMarkdown.TASK).toIntOrNull()?.let(tasks::getOrNull) else null

    /** As on GitHub, a number that is alone in its line of a list says also its title and how it is. */
    private fun titled(html: String): String = ALONE.replace(html) { match ->
        val (start, address, number, end) = match.destructured
        val (title, state) = nameOf(address)?.said ?: return@replace match.value
        "$start<a href=\"$address\">${StringUtil.escapeXmlEntities(title)}</a> <span class=\"about\">$number · ${StringUtil.escapeXmlEntities(state)}</span>$end"
    }

    private fun linkAt(point: Point): String? {
        val at = viewToModel2D(point)
        if (at < 0 || modelToView2D(at)?.let { point.y > it.maxY || point.y < it.minY } != false) return null
        val link = (document as? HTMLDocument)?.getCharacterElement(at)?.attributes?.getAttribute(HTML.Tag.A) as? AttributeSet
        return link?.getAttribute(HTML.Attribute.HREF) as? String
    }

    private fun menu(address: String): List<MenuItem> = listOfNotNull(
        if (isPage(address)) MenuItem(message("links.open"), Help(message("help.links.open")), AllIcons.Actions.Edit) { GitHubLinks.open(this, address) } else null,
        MenuItem(message(if (isPage(address)) "page.open.github" else "links.browse"), Help(message("help.page.open", address)), AllIcons.Ide.External_link_arrow) { BrowserUtil.browse(address) },
        MenuItem(message("page.menu.link"), Help(message("help.page.menu.link", address)), AllIcons.Actions.Copy) { Copying.copy(address) },
    )

    override fun getToolTipText(event: MouseEvent): String? {
        val address = linkAt(event.point) ?: return null
        taskAt(address)?.let { return Help(message(if (it.checked) "help.links.untick" else "help.links.tick")).html }
        if (!isPage(address)) return Help(message("help.page.open", address)).html
        val said = nameOf(address)?.said
        return Help(if (said == null) message("help.links.open") else message("help.links.named", said.first, said.second)).html
    }

    /** What it shows, as text. */
    val shownText: String
        get() = document.getText(0, document.length).trim()

    /** What was measured last. Each layout asks several times, and measuring lays the whole text out again. */
    private var measured: Measured? = null

    private data class Measured(val width: Int, val font: Font, val length: Int, val height: Int)

    // Another theme or another size of letter makes its views again. It is also called while the class is being made.
    override fun updateUI() {
        super.updateUI()
        measured = null
    }

    override fun getPreferredSize(): Dimension {
        val insets = insets
        val available = (if (width > 0) width else JBUI.scale(MIN_WIDTH)) - insets.left - insets.right
        measured?.takeIf { it.width == available && it.font == font && it.length == document.length }?.let {
            return Dimension(JBUI.scale(MIN_WIDTH), it.height + insets.top + insets.bottom)
        }
        val root = getUI().getRootView(this)
        root.setSize(available.coerceAtLeast(1).toFloat(), Int.MAX_VALUE.toFloat())
        val height = ceil(root.getPreferredSpan(View.Y_AXIS)).toInt()
        measured = Measured(available, font, document.length, height)
        return Dimension(JBUI.scale(MIN_WIDTH), height + insets.top + insets.bottom)
    }

    override fun getMinimumSize(): Dimension = preferredSize

    // Its caret is not seen: it moves nothing unless its text is being selected.
    override fun scrollRectToVisible(rect: Rectangle) {
        if (isFocusOwner) super.scrollRectToVisible(rect)
    }

    // Its height depends on its width: once it has a new one, the column lays it out again.
    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val changed = width != this.width
        super.setBounds(x, y, width, height)
        if (changed) revalidate()
    }

    private fun styles(): StyleSheet {
        val background = UIUtil.getPanelBackground()
        val text = UIUtil.getLabelForeground()
        val code = hex(ColorUtil.mix(background, text, CODE_SHADE))
        val block = hex(ColorUtil.mix(background, text, BLOCK_SHADE))
        val chip = StackColors.WARNING
        val editorFont = EditorColorsManager.getInstance().globalScheme.editorFontName
        val small = JBFont.small().size
        val gap = JBUI.scale(GAP)
        return StyleSheet().apply {
            addRule("body { margin: 0; padding: 0; }")
            addRule("p { margin: 0 0 ${gap}px 0; }")
            addRule("b, strong { font-weight: bold; } i, em { font-style: italic; } s, del, strike { text-decoration: line-through; }")
            addRule("ul, ol { margin: 0 0 ${gap}px ${JBUI.scale(18)}px; }")
            addRule("li { margin: 0 0 ${JBUI.scale(2)}px 0; }")
            addRule("h1, h2, h3, h4, h5, h6 { margin: 0 0 ${gap}px 0; font-weight: bold; }")
            addRule("h1 { font-size: ${JBFont.label().size + JBUI.scale(4)}pt; } h2 { font-size: ${JBFont.label().size + JBUI.scale(2)}pt; }")
            addRule("code, kbd { font-family: '$editorFont'; font-size: ${small}pt; background-color: $code; }")
            addRule("pre { font-family: '$editorFont'; font-size: ${small}pt; background-color: $block; padding: ${gap}px; margin: 0 0 ${gap}px 0; }")
            addRule("blockquote { margin: 0 0 ${gap}px 0; padding: 0 0 0 ${JBUI.scale(10)}px; color: ${hex(NamedColorUtil.getInactiveTextColor())}; " +
                "border-left: ${JBUI.scale(3)}px solid ${hex(JBColor.border())}; }")
            addRule("a { color: ${hex(JBUI.CurrentTheme.Link.Foreground.ENABLED)}; }")
            addRule("a.task { color: ${hex(text)}; text-decoration: none; } span.about { color: ${hex(NamedColorUtil.getInactiveTextColor())}; }")
            addRule("span.chip { color: ${hex(chip)}; background-color: ${hex(ColorUtil.mix(background, chip, CHIP_SHADE))}; " +
                "font-size: ${small}pt; font-weight: bold; }")
            addRule("table { border-collapse: collapse; margin: 0 0 ${gap}px 0; } th, td { padding: ${JBUI.scale(2)}px ${JBUI.scale(6)}px; " +
                "border: 1px solid ${hex(JBColor.border())}; }")
        }
    }

    private fun hex(color: Color): String = "#" + ColorUtil.toHex(color)

    private companion object {
        val ALONE = Regex("""(<li[^>]*>\s*(?:<p>)?\s*(?:<a class="task"[^>]*>[☐☑]</a> |[☐☑] )?)<a href="([^"]+)">([^<]*#\d+|GH-\d+)</a>(\s*(?:</p>\s*)?(?:</li>|<[uo]l))""")
        const val MIN_WIDTH = 80
        const val GAP = 6
        const val CODE_SHADE = 0.12
        const val BLOCK_SHADE = 0.07
        const val CHIP_SHADE = 0.18
    }
}
