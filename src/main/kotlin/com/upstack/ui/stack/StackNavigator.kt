package com.upstack.ui.stack

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.PullRequestStack
import com.upstack.stack.PullRequestStackRead
import com.upstack.stack.PullRequestStackReader
import com.upstack.stack.PullRequestState
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.indexAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * The layers of the stack of [current], as GitHub lists them from the stack pill of a pull request: the top one first
 * and the base branch at the end. Read from GitHub when it opens, so the stack need not be local; meanwhile it shows what
 * was read the last time. Choosing one checks out its branch.
 */
internal class StackNavigator(
    private val current: OpenPullRequest,
    private val onChosen: (OpenPullRequest) -> Unit,
    /** The command choosing a layer runs, for its help. */
    private val commandOf: (OpenPullRequest) -> String,
    private val memory: PullRequestMemory,
    private val runGh: suspend (List<String>) -> GhResult,
) : JPanel(BorderLayout()), Disposable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val rows = CollectionListModel<OpenPullRequest>()
    private val base = JBLabel().apply {
        icon = DotsIcon(StackColors.RAIL)
        border = JBUI.Borders.empty(4, 10, 8, 10)
        isVisible = false
    }
    private var popup: JBPopup? = null

    internal val list = object : JBList<OpenPullRequest>(rows) {
        override fun getToolTipText(event: MouseEvent): String? {
            val pr = rowAt(event) ?: return null
            return Help(message("help.prs.stack.layer", pr.head, pr.number.toString(), pr.title), listOf(commandOf(pr))).html
        }
    }
    internal val baseText: String? get() = base.text.takeIf { base.isVisible }

    init {
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.setExpandableItemsEnabled(false)
        list.toolTipText = ""
        list.cellRenderer = LayerRenderer(current.number)
        list.emptyText.text = message("prs.stack.loading")
        list.accessibleContext.accessibleName = message("prs.stack.layers")
        list.registerKeyboardAction({ choose(list.selectedValue) }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(event: MouseEvent) { rowAt(event)?.let { list.setSelectedValue(it, false) } }
            override fun mouseClicked(event: MouseEvent) { if (SwingUtilities.isLeftMouseButton(event)) choose(rowAt(event)) }
        }
        list.addMouseListener(mouse)
        list.addMouseMotionListener(mouse)
        add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER)
        add(base, BorderLayout.SOUTH)
    }

    /** Room for the layers from the start, up to eight: the popup does not jump when they arrive. */
    override fun getPreferredSize(): Dimension {
        val layers = (if (rows.isEmpty) current.stack?.size ?: 1 else rows.size).coerceIn(1, 8)
        val row = list.cellRenderer.getListCellRendererComponent(list, current, 0, false, false).preferredSize.height
        val insets = list.insets
        return Dimension(JBUI.scale(440), layers * row + insets.top + insets.bottom + base.preferredSize.height)
    }

    fun popup(github: GitHubRepo): JBPopup {
        val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(this, list)
            .setTitle(message("prs.stack.title", (current.stack?.number ?: 0).toString()))
            .setRequestFocus(true).setResizable(true).setMovable(true)
            .createPopup()
        Disposer.register(popup, this)
        this.popup = popup
        load(github)
        return popup
    }

    internal fun load(github: GitHubRepo) {
        memory.stack(github, current)?.let(::showLayers)
        scope.launch {
            val read = try { PullRequestStackReader.read(github, current.number, runGh) }
            catch (_: GhNotFoundException) { PullRequestStackRead.Failure(message("state.gh.missing")) }
            if (read is PullRequestStackRead.Success) memory.keep(github, current, read.stack)
            show(read)
        }
    }

    private fun show(read: PullRequestStackRead) {
        val stack = (read as? PullRequestStackRead.Success)?.stack
        when {
            stack != null -> showLayers(stack)
            // What was read the last time stays, and says that it is from then.
            read is PullRequestStackRead.Failure && !rows.isEmpty -> {
                base.text = message("prs.stack.old", base.text)
                base.toolTipText = Help(stackProblem(read)).html
            }
            else -> {
                rows.removeAll()
                base.isVisible = false
                list.emptyText.text = stackProblem(read)
            }
        }
    }

    private fun showLayers(stack: PullRequestStack) {
        val layers = stack.layers.asReversed()
        if (rows.items == layers && base.text == stack.base) return
        // Whoever is choosing keeps the one they are on.
        val chosen = list.selectedValue?.number ?: current.number
        rows.replaceAll(layers)
        list.selectedIndex = rows.items.indexOfFirst { it.number == chosen }.takeIf { it >= 0 } ?: rows.items.indexOfFirst { it.number == current.number }
        base.text = stack.base
        base.isVisible = true
        popup?.takeIf { it.isVisible }?.pack(false, true)
        list.ensureIndexIsVisible(list.selectedIndex.coerceAtLeast(0))
    }

    private fun rowAt(event: MouseEvent): OpenPullRequest? = list.indexAt(event.point)?.let(rows::getElementAt)

    private fun choose(pr: OpenPullRequest?) {
        if (pr == null) return
        popup?.closeOk(null)
        onChosen(pr)
    }

    override fun dispose() = scope.cancel()

    /** The state, the title and, under it, the number and the branch. The pull request it was opened from is in bold. */
    private class LayerRenderer(private val current: Int) : ListCellRenderer<OpenPullRequest> {
        override fun getListCellRendererComponent(
            list: JList<out OpenPullRequest>, value: OpenPullRequest, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
        ): Component {
            val primary = RenderingUtil.getForeground(list, isSelected)
            fun label(shown: String) = JLabel().apply {
                putClientProperty("html.disable", true)
                text = shown
            }
            val title = label(value.title).apply {
                font = if (value.number == current) JBFont.label().asBold() else JBFont.label()
                foreground = primary
            }
            val branch = label("#${value.number} · ${value.head}").apply {
                font = JBFont.small()
                foreground = if (isSelected) primary else NamedColorUtil.getInactiveTextColor()
            }
            return JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                background = RenderingUtil.getBackground(list, isSelected)
                border = JBUI.Borders.empty(5, 10)
                // The list is as wide as the popup: a long title ends in … instead of scrolling sideways.
                preferredSize = Dimension(1, title.preferredSize.height + branch.preferredSize.height + insets.top + insets.bottom)
                add(JLabel(DotsIcon(stateColor(value))), BorderLayout.WEST)
                add(JPanel(BorderLayout()).apply {
                    isOpaque = false
                    add(title, BorderLayout.NORTH)
                    add(branch, BorderLayout.SOUTH)
                }, BorderLayout.CENTER)
                accessibleContext.accessibleName = "#${value.number} ${value.title}"
            }
        }
    }
}

private fun stateColor(pr: OpenPullRequest) = when (pr.state) {
    PullRequestState.MERGED -> StackColors.MERGED
    PullRequestState.CLOSED -> StackColors.CLOSED
    PullRequestState.OPEN -> if (pr.draft) StackColors.DRAFT else StackColors.READY
}

/** Why [read] has no layers to show. */
private fun stackProblem(read: PullRequestStackRead): String = when (read) {
    is PullRequestStackRead.Success -> message("prs.stack.none")
    is PullRequestStackRead.Failure -> read.message?.let { message("prs.stack.failed", it) } ?: message("prs.stack.invalid")
}

/** What the stack pill of [pr] says on hover: where it is, what a click does and the command it reads with. */
internal fun stackHelp(pr: OpenPullRequest): Help? {
    val stack = pr.stack ?: return null
    val commands = GitHubRepo.fromPullRequestUrl(pr.url)?.let { listOf(Help.gh(GhCommands.pullRequestStack(it, pr.number))) }.orEmpty()
    return Help(message("help.prs.stack", stack.position, stack.size, stack.number.toString()), commands)
}
