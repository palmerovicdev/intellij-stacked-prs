package com.upstack.ui

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.actions.PullRequestDataKeys
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestStackRead
import com.upstack.stack.PullRequestStackReader
import com.upstack.stack.ReviewDiffRead
import com.upstack.stack.ReviewDiffReader
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewFileRead
import com.upstack.stack.ReviewSnapshot
import com.upstack.stack.ReviewThread
import com.upstack.stack.StackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Font
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeCellRenderer

/** A PR-scoped tool-window tab. The snapshot is complete before files or conversations are published. */
internal class PullRequestDetailPanel(
    private val project: Project,
    private val pr: OpenPullRequest,
    private val target: PrTarget,
    /** Goes to another layer of its stack, in this same tab. */
    private val onNavigate: (OpenPullRequest) -> Unit = {},
) : JPanel(BorderLayout()), Disposable, UiDataProvider {
    private val service = StackService.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val root = DefaultMutableTreeNode(message("prs.detail.files"))
    private val treeModel = DefaultTreeModel(root)
    private val tree = Tree(treeModel)
    private val status = JBLabel(message("review.changes.loading"))
    private val conversations = JButton(message("prs.detail.conversations"))
    private var snapshot: ReviewSnapshot? = null
    private var loadJob: Job? = null
    private var fileJob: Job? = null
    private var stackJob: Job? = null
    private var generation = 0
    private val runGh: suspend (List<String>) -> GhResult = { args ->
        withContext(Dispatchers.IO) { GhCli.run(StackFlows.workDirFor(service, target), args) }
    }

    internal val titleText get() = pr.title
    internal val branchesText get() = "${pr.base} ← ${pr.head}"
    internal val filePaths get() = snapshot?.files?.mapNotNull { it.newPath ?: it.oldPath } ?: emptyList()
    internal val conversationsText get() = formatThreads(snapshot?.threads.orEmpty())
    internal val statusText get() = status.text

    init {
        val heading = JBTextArea("${pr.title} #${pr.number}").apply {
            isEditable = false
            isOpaque = false
            lineWrap = true
            wrapStyleWord = true
            font = font.deriveFont(Font.BOLD, font.size2D + JBUI.scale(3))
            border = JBUI.Borders.empty(8, 8, 4, 8)
        }
        val header = JPanel(BorderLayout()).apply {
            add(heading, BorderLayout.NORTH)
            add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                border = JBUI.Borders.empty(4, 8, 10, 8)
                stackPill()?.let { add(it, BorderLayout.WEST) }
                add(JBLabel(branchesText), BorderLayout.CENTER)
            }, BorderLayout.CENTER)
        }
        if (pr.stack != null) {
            DumbAwareAction.create { goTo(1) }.registerCustomShortcutSet(CustomShortcutSet.fromString(UP), this)
            DumbAwareAction.create { goTo(-1) }.registerCustomShortcutSet(CustomShortcutSet.fromString(DOWN), this)
        }
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.cellRenderer = object : JPanel(BorderLayout()), TreeCellRenderer {
            private val label = object : ColoredTreeCellRenderer() {
                override fun customizeCellRenderer(tree: javax.swing.JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
                    val entry = (value as? DefaultMutableTreeNode)?.userObject ?: return
                    append(if (entry is FileNode) entry.name else entry.toString(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    icon = if (entry is FileNode) FileTypeManager.getInstance().getFileTypeByFileName(entry.name).icon else com.intellij.icons.AllIcons.Nodes.Folder
                }
            }
            private val badge = JBLabel().apply { icon = com.intellij.icons.AllIcons.General.Balloon; border = JBUI.Borders.emptyLeft(6) }
            init { isOpaque = false; add(label, BorderLayout.CENTER); add(badge, BorderLayout.EAST) }
            override fun getTreeCellRendererComponent(tree: javax.swing.JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean): java.awt.Component {
                label.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, hasFocus)
                val count = ((value as? DefaultMutableTreeNode)?.userObject as? FileNode)?.comments ?: 0
                badge.isVisible = count > 0
                badge.text = count.toString()
                return this
            }
        }
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val node = tree.getPathForLocation(event.x, event.y)?.lastPathComponent as? DefaultMutableTreeNode ?: return false
                val file = (node.userObject as? FileNode)?.file ?: return false
                openFile(file)
                return true
            }
        }.installOn(tree)
        val refresh = JButton(message("checks.refresh")).apply { addActionListener { reload() } }
        conversations.isEnabled = false
        conversations.addActionListener {
            val text = JBTextArea(conversationsText).apply { isEditable = false; lineWrap = true; wrapStyleWord = true; caretPosition = 0 }
            JBPopupFactory.getInstance().createComponentPopupBuilder(ScrollPaneFactory.createScrollPane(text), text)
                .setTitle(message("prs.detail.conversations")).setResizable(true).setRequestFocus(true)
                .createPopup().showInCenterOf(this)
        }
        // The conversations one by one, to copy them with their file, lines and code.
        val copyComments = JButton(message("action.Upstack.ReviewComments.text")).apply {
            showHelp(Help(message("action.Upstack.ReviewComments.description"), listOf(Help.gh(GhCommands.reviewThreads(target.github, target.number)))))
            addActionListener { StackFlows.showReviewComments(project, target) }
        }
        val footer = JPanel(BorderLayout()).apply {
            add(status, BorderLayout.CENTER)
            add(JPanel().apply { add(conversations); add(copyComments); add(refresh) }, BorderLayout.SOUTH)
        }
        add(header, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(tree, true), BorderLayout.CENTER)
        add(footer, BorderLayout.SOUTH)
        reload()
    }

    /** What takes the focus when the tab opens, so the shortcuts work right away. */
    internal val focusComponent: JComponent get() = tree

    /** Where the pull request is in its stack; a click lists the layers, as on its card. */
    private fun stackPill(): JComponent? {
        val help = stackHelp(pr) ?: return null
        return Chip.stack(requireNotNull(pr.stack)).apply {
            showHelp(Help(message("help.prs.stack.detail", help.text), help.commands))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (!SwingUtilities.isLeftMouseButton(event)) return
                    StackNavigator(pr, { if (it.number != pr.number) onNavigate(it) }, runGh).popup(target.github).showUnderneathOf(this@apply)
                }
            })
        }
    }

    /** One layer up (away from the base) or down. The stack is read each time: it may have changed on GitHub. */
    internal fun goTo(step: Int) {
        if (stackJob?.isActive == true) return
        stackJob = scope.launch {
            val read = try { PullRequestStackReader.read(target.github, pr.number, runGh) }
            catch (_: GhNotFoundException) { status.text = message("prs.no.gh"); return@launch }
            val stack = (read as? PullRequestStackRead.Success)?.stack
            val layer = stack?.neighbor(pr.number, step)
            when {
                layer != null -> onNavigate(layer)
                stack == null -> status.text = stackProblem(read)
                else -> status.text = message(if (step > 0) "prs.stack.top" else "prs.stack.bottom")
            }
        }
    }

    override fun uiDataSnapshot(sink: DataSink) { sink[PullRequestDataKeys.TARGET] = target }

    private fun reload() {
        generation++
        loadJob?.cancel()
        fileJob?.cancel()
        snapshot = null
        root.removeAllChildren()
        treeModel.reload()
        conversations.isEnabled = false
        status.text = message("review.changes.loading")
        loadJob = scope.launch {
            val result = try { ReviewDiffReader.read(target.github, target.number, target.url, runGh) }
            catch (_: GhNotFoundException) { status.text = message("prs.no.gh"); return@launch }
            when (result) {
                is ReviewDiffRead.Failure -> status.text = message("review.changes.error", result.message)
                is ReviewDiffRead.Success -> {
                    snapshot = result.snapshot
                    buildTree(result.snapshot)
                    conversations.isEnabled = result.snapshot.threads.isNotEmpty()
                    status.text = if (result.snapshot.files.isEmpty()) message("review.changes.no.files") else message("prs.detail.file.count", result.snapshot.files.size)
                }
            }
        }
    }

    private data class FileNode(val name: String, val file: ReviewFile, val comments: Int)

    private fun buildTree(data: ReviewSnapshot) {
        data.files.forEach { file ->
            val path = file.newPath ?: file.oldPath ?: return@forEach
            val parts = path.split('/')
            var parent = root
            parts.dropLast(1).forEach { part ->
                val existing = (0 until parent.childCount).map { parent.getChildAt(it) as DefaultMutableTreeNode }
                    .firstOrNull { it.userObject == part }
                parent = existing ?: DefaultMutableTreeNode(part).also { parent.add(it) }
            }
            val count = data.threads.filter { it.path == file.newPath || it.path == file.oldPath }.sumOf { it.comments.size }
            parent.add(DefaultMutableTreeNode(FileNode(parts.last(), file, count)))
        }
        treeModel.reload()
        var row = 0
        while (row < tree.rowCount) { tree.expandRow(row); row++ }
    }

    private fun openFile(file: ReviewFile) {
        val current = snapshot ?: return
        fileJob?.cancel()
        val version = ++generation
        val path = file.newPath ?: file.oldPath ?: return
        status.text = message("review.changes.loading.file", path)
        fileJob = scope.launch {
            val contents = try {
                coroutineScope {
                    val left = async { ReviewDiffReader.readContent(target.github, file.oldPath, current.mergeBase, runGh) }
                    val right = async { ReviewDiffReader.readContent(target.github, file.newPath, current.revisions.head, runGh) }
                    left.await() to right.await()
                }
            } catch (_: GhNotFoundException) { status.text = message("prs.no.gh"); return@launch }
            val failure = listOf(contents.first, contents.second).filterIsInstance<ReviewFileRead.Failure>().firstOrNull()
            if (failure != null) { status.text = message("review.changes.error", failure.message); return@launch }
            val type = FileTypeManager.getInstance().getFileTypeByFileName(path)
            val factory = DiffContentFactory.getInstance()
            val request = SimpleDiffRequest(path,
                factory.create(project, (contents.first as ReviewFileRead.Text).content, type),
                factory.create(project, (contents.second as ReviewFileRead.Text).content, type),
                message("review.changes.base"), message("review.changes.head"))
            request.putUserData(ReviewDiffExtension.REVIEW, ReviewDecoration(file, current.threads) { unplaced ->
                if (version == generation) status.text = when {
                    unplaced == null -> message("prs.detail.unsupported")
                    unplaced > 0 -> message("prs.detail.unplaced", unplaced)
                    else -> message("review.changes.loaded", path)
                }
            })
            status.text = message("review.changes.loaded", path)
            DiffManager.getInstance().showDiff(project, request)
        }
    }

    private fun formatThreads(threads: List<ReviewThread>): String = threads.joinToString("\n\n") { thread ->
        val location = thread.line ?: thread.originalLine
        val state = message(if (thread.resolved) "review.thread.resolved" else "review.thread.unresolved")
        val outdated = if (thread.outdated) " · ${message("review.changes.outdated")}" else ""
        val comments = thread.comments.joinToString("\n\n") { "${it.author ?: message("review.thread.deleted.author")}:\n${it.body}" }
        "${thread.path}:${location ?: "—"} · ${thread.side} · $state$outdated\n$comments"
    }

    override fun dispose() { generation++; scope.cancel() }

    private companion object {
        // The ones GitHub uses on the page of a stacked pull request.
        const val UP = "shift K"
        const val DOWN = "shift J"
    }
}
