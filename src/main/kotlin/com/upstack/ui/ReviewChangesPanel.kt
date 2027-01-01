package com.upstack.ui

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.MessageDiffRequest
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.stack.PrSize
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.ResolveOutcome
import com.upstack.stack.ReviewDiffRead
import com.upstack.stack.ReviewDiffReader
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewFileRead
import com.upstack.stack.ReviewSnapshot
import com.upstack.stack.ReviewThread
import com.upstack.stack.StackService
import com.upstack.stack.ViewedFiles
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
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/**
 * The files a pull request changes, and the changes of the selected one with the conversations under their lines. The
 * files can be filtered and folded, and marked as viewed: the marks are the ones of GitHub.
 */
internal class ReviewChangesPanel(
    private val project: Project,
    private val target: PrTarget,
    /** The file to show once the changes are read (from the review comments); else the first one. */
    private var focusFile: String? = null,
    /** In the page of the pull request: as tall as it is given. */
    private val inPage: Boolean = false,
    /** Shows the conversations of the pull request, also the ones that have no line here, on the given one if any. */
    private val showThreads: (ReviewThread?) -> Unit = { ReviewCommentsPanel.show(project, target, it?.id) },
) : PageView() {
    private val service = StackService.getInstance(project)
    private val memory = PullRequestMemory.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val runGh: suspend (List<String>) -> GhResult = { args ->
        withContext(Dispatchers.IO) { GhCli.run(StackFlows.workDirFor(service, target), args) }
    }

    private val model = CollectionListModel<ReviewFile>()
    private val files = JBList(model)
    private val filter = SearchTextField(false)
    private val fold = textLink("", Help(message("help.changes.fold"))) { folded = !folded }
    private val filesScroll = JBScrollPane(files, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER)
    private val place = textLabel("")
    private val viewedBox = JBCheckBox(message("changes.viewed"))
    private val comment = textLink(message("changes.comment"), Help(message("help.changes.comment.column"))) { commentOnLines() }
    private val editor = textLink(message("changes.editor"), Help(message("help.changes.editor.none"))) { openInEditor() }
    private val previous = iconLink(AllIcons.Actions.PreviousOccurence, message("changes.previous"), Help(message("help.changes.previous"))) { step(-1) }
    private val next = iconLink(AllIcons.Actions.NextOccurence, message("changes.next"), Help(message("help.changes.next"))) { step(1) }
    private val status = textLabel("").apply { font = JBFont.small() }
    private val nextFile = textLink("", Help(message("help.changes.next"))) { step(1) }
    private val elsewhere = textLink("", Help(message("help.changes.elsewhere")), AllIcons.General.Balloon) { showThreads(null) }
    private val diff = DiffManager.getInstance().createRequestPanel(project, this, null)

    private var snapshot: ReviewSnapshot? = null
    private var viewed: ViewedFiles? = null
    private var viewedProblem: String? = null
    /** The marks asked for and not yet on GitHub: one goes at a time. */
    private val marking = ArrayDeque<Pair<String, Boolean>>()
    private var marked: Pair<String, Boolean>? = null

    /** What is on screen: the same file of the same commits is not put again. */
    private var shown: Shown? = null
    private var loadJob: Job? = null
    private var fileJob: Job? = null
    private var generation = 0
    private var resetting = false
    /** The two sides on screen. */
    private var editors: Pair<Editor, Editor>? = null
    /** The side the cursor was last in: a click on *Comment…* takes the focus away from it. */
    private var inOld = false
    /** What was written for some lines and did not reach GitHub, by file, side and lines. */
    private val commentDrafts = HashMap<LineRange, String>()
    private var pageSize: PrSize? = null

    private data class Shown(val file: ReviewFile, val mergeBase: String, val head: String, val threads: List<ReviewThread>, val left: String, val right: String)

    internal data class LineRange(val path: String, val new: Boolean, val from: Int, val to: Int) {
        override fun toString(): String = path.substringAfterLast('/') + ":" + if (from == to) "$to" else "$from-$to"
    }

    private var folded = false
        set(value) {
            field = value
            filesScroll.isVisible = !value
            filter.isVisible = !value
            updateHead()
            revalidate()
        }

    // For the tests, which see no window without a screen: what it shows and its options.
    internal var loadedFile: String? = null
        private set
    internal val statusText: String get() = status.text
    internal val fileLoadCompleted: Boolean get() = fileJob?.isCompleted ?: true
    internal val shownFiles: List<String> get() = model.items.map { it.path }
    internal val viewedFiles: Set<String> get() = viewed?.viewed.orEmpty()
    internal val canMark: Boolean get() = viewedBox.isEnabled
    internal val headText: String get() = fold.text
    internal val nextText: String get() = nextFile.text.takeIf { nextFile.isVisible }.orEmpty()
    /** The conversations of the file on screen. */
    internal val threadsHere: List<ReviewThread> get() = shown?.threads.orEmpty()
    internal fun filterBy(text: String) { filter.text = text }
    internal fun toggleViewed() = viewedBox.doClick()

    override val refreshAction: Action =
        ViewAction(message("checks.refresh"), Help(message("help.changes.refresh"), readCommands())) { reload() }

    override val focused: JComponent get() = files

    init {
        build()
        memory.changes(target.url)?.let(::loaded)
        reload()
    }

    private fun readCommands(): List<String> = with(target) {
        listOf(GhCommands.prRevisions(url), GhCommands.prFiles(github, number), GhCommands.reviewThreads(github, number), GhCommands.viewedFiles(github, number)).map(Help::gh)
    }

    private fun build() {
        files.apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            cellRenderer = FileRenderer()
            visibleRowCount = ROWS
            emptyText.clear()
            accessibleContext.accessibleName = message("review.changes.files")
            addListSelectionListener { if (!it.valueIsAdjusting && !resetting) selectedValue?.let(::openFile) }
            // Space marks it, as Enter and the arrows move: without leaving the list.
            registerKeyboardAction({ if (viewedBox.isEnabled) viewedBox.doClick() }, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE, 0), WHEN_FOCUSED)
        }
        filter.apply {
            textEditor.emptyText.text = message("changes.filter")
            textEditor.accessibleContext.accessibleName = message("changes.filter")
            addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = showFiles()
            })
        }
        viewedBox.apply {
            isOpaque = false
            isFocusable = false
            addActionListener { files.selectedValue?.let { mark(it.path, isSelected) } }
        }
        // One or two columns, and the whole file or only what changes, are in the bar of the diff, and the IDE remembers
        // them for this view. It starts with the whole file: here, the first time, only what changes.
        PropertiesComponent.getInstance().let {
            if (!it.getBoolean(FOLDED_ONCE)) {
                TextDiffSettings.getSettings(DIFF_PLACE).isExpandByDefault = false
                it.setValue(FOLDED_ONCE, true)
            }
        }
        diff.putContextHints(DiffUserDataKeys.PLACE, DIFF_PLACE)
        filesScroll.border = JBUI.Borders.empty()
        // Off, they stay in their place and say why; the editor goes away, as it is for a branch that is here.
        listOf(previous, next, comment).forEach { it.autoHideOnDisable = false }
        val head = ends(row(fold), JPanel(BorderLayout()).apply {
            isOpaque = false
            add(filter, BorderLayout.CENTER)
            preferredSize = Dimension(JBUI.scale(FILTER_WIDTH), filter.preferredSize.height)
        })
        val options = row(previous, next, viewedBox, comment, editor, gap = 12)
        val top = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            isOpaque = false
            add(head, BorderLayout.NORTH)
            add(filesScroll, BorderLayout.CENTER)
            add(ends(place, options).apply { border = JBUI.Borders.empty(6, 0) }, BorderLayout.SOUTH)
        }
        layout = BorderLayout(0, JBUI.scale(4))
        add(top, BorderLayout.NORTH)
        add(diff.component, BorderLayout.CENTER)
        add(ends(row(status, elsewhere), nextFile), BorderLayout.SOUTH)
        if (!inPage) preferredSize = JBUI.size(WIDTH, HEIGHT)
        elsewhere.isVisible = false
        updateHead()
        updateFile()
        updateComment()
    }

    override fun dispose() {
        super.dispose()
        scope.cancel()
    }

    // ---------------------------------------------------------------- reading

    private fun reload() {
        generation++
        loadJob?.cancel(null)
        fileJob?.cancel(null)
        status.text = message(if (snapshot == null) "review.changes.loading" else "changes.again")
        if (snapshot == null) diff.setRequest(MessageDiffRequest(message("review.changes.loading")))
        loadJob = scope.launch {
            val marks = async { try { runGh(GhCommands.viewedFiles(target.github, target.number)) } catch (_: GhNotFoundException) { null } }
            val result = try { ReviewDiffReader.read(target.github, target.number, target.url, runGh) }
            catch (_: GhNotFoundException) { showError(message("prs.no.gh")); return@launch }
            when (result) {
                is ReviewDiffRead.Failure -> showError(result.message)
                is ReviewDiffRead.Success -> {
                    memory.keep(target.url, result.snapshot)
                    loaded(result.snapshot)
                }
            }
            val read = marks.await()
            val parsed = read?.let { ViewedFiles.parse(it.stdout) }
            viewedProblem = if (parsed != null) null else read?.errorText.orEmpty().ifBlank { message("review.changes.error.unknown") }
            if (parsed != null) viewed = withPending(parsed)
            updateHead()
            updateFile()
            files.repaint()
        }
    }

    /** What the page of the pull request read. [size]: if it is another one, so are the files, which are read again. */
    internal fun feed(threads: List<ReviewThread>, size: PrSize?) {
        val before = pageSize
        pageSize = size ?: before
        if (before != null && size != null && before != size) { reload(); return }
        val current = snapshot ?: return
        if (loadJob?.isActive == true || current.threads == threads) return
        snapshot = current.copy(threads = threads).also { memory.keep(target.url, it) }
        files.selectedValue?.let(::openFile)
    }

    private fun loaded(read: ReviewSnapshot) {
        val before = files.selectedValue?.path
        snapshot = read
        // The file asked for, once: then the one that was open, if it is still there.
        val asked = focusFile ?: before
        focusFile = null
        showFiles(asked)
        if (read.files.isEmpty()) {
            status.text = message("review.changes.no.files")
            diff.setRequest(MessageDiffRequest(message("review.changes.no.files")))
        }
    }

    /** The files the filter leaves, with [select] selected or, if it is not there, the one that was. */
    private fun showFiles(select: String? = files.selectedValue?.path) {
        val words = filter.text.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        val left = snapshot?.files.orEmpty().filter { file -> words.all { it in file.path.lowercase() } }
        resetting = true
        try {
            if (model.items != left) model.replaceAll(left)
            files.visibleRowCount = left.size.coerceIn(1, ROWS)
            val index = indexOf(select).takeIf { it >= 0 } ?: 0
            if (left.isEmpty()) files.clearSelection() else files.selectedIndex = index
        } finally {
            resetting = false
        }
        updateHead()
        revalidate()
        files.selectedValue?.let(::openFile) ?: updateFile()
    }

    private fun openFile(file: ReviewFile) {
        val current = snapshot ?: return
        files.ensureIndexIsVisible(files.selectedIndex)
        updateFile()
        val here = current.threads.filter { it.path == file.oldPath || it.path == file.newPath }
        shown?.let { now ->
            if (now.file == file && now.mergeBase == current.mergeBase && now.head == current.revisions.head) {
                if (now.threads != here || loadedFile != file.path) put(now.copy(threads = here)) else status.text = message("review.changes.loaded", file.path)
                return
            }
        }
        fileJob?.cancel(null)
        val version = ++generation
        loadedFile = null
        shown = null
        elsewhere.isVisible = false
        status.text = message("review.changes.loading.file", file.path)
        fileJob = scope.launch {
            val contents = try {
                coroutineScope {
                    val left = async { content(file.oldPath, current.mergeBase) }
                    val right = async { content(file.newPath, current.revisions.head) }
                    left.await() to right.await()
                }
            } catch (_: GhNotFoundException) { showError(message("prs.no.gh")); return@launch }
            if (version != generation) return@launch
            val failure = listOf(contents.first, contents.second).filterIsInstance<ReviewFileRead.Failure>().firstOrNull()
            if (failure != null) { showError(failure.message); return@launch }
            put(Shown(file, current.mergeBase, current.revisions.head, here, (contents.first as ReviewFileRead.Text).content, (contents.second as ReviewFileRead.Text).content))
        }
    }

    private suspend fun content(path: String?, commit: String): ReviewFileRead {
        if (path != null) memory.file(target.github, commit, path)?.let { return ReviewFileRead.Text(it) }
        return ReviewDiffReader.readContent(target.github, path, commit, runGh).also {
            if (path != null && it is ReviewFileRead.Text) memory.keepFile(target.github, commit, path, it.content)
        }
    }

    private fun put(what: Shown) {
        val path = what.file.path
        val type = FileTypeManager.getInstance().getFileTypeByFileName(path)
        val content = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(null, content.create(project, what.left, type), content.create(project, what.right, type),
            what.file.oldPath?.takeIf { it != path } ?: message("review.changes.base"), message("review.changes.head"))
        editors = null
        updateComment()
        request.putUserData(ReviewDiffExtension.REVIEW, ReviewDecoration(what.file, what.threads, { left, right ->
            if (shown === what && !isDisposed) {
                editors = left to right
                inOld = false
                listOf(left to true, right to false).forEach { (side, old) ->
                    side.contentComponent.addFocusListener(object : FocusAdapter() {
                        override fun focusGained(event: FocusEvent) { inOld = old }
                    })
                }
                updateComment()
            }
        }, showThreads) { unplaced ->
            if (shown === what && !isDisposed) {
                status.text = message("review.changes.loaded", path)
                if (unplaced == null) { editors = null; updateComment() }
                // One column has no place for them, and neither has a line that is gone.
                val count = unplaced ?: what.threads.size
                elsewhere.isVisible = count > 0
                elsewhere.text = message(if (unplaced == null) "changes.elsewhere.column" else "changes.elsewhere", count)
            }
        })
        shown = what
        loadedFile = path
        elsewhere.isVisible = false
        status.text = message("review.changes.loaded", path)
        diff.setRequest(request)
    }

    private fun showError(error: String) {
        val text = message("review.changes.error", error.ifBlank { message("review.changes.error.unknown") })
        status.text = text
        // What was read before stays.
        if (shown == null) diff.setRequest(MessageDiffRequest(text))
    }

    // ---------------------------------------------------------------- lines

    /** The lines selected, or the one of the cursor, in the side it is in: in the file as it is unless one went to the other. */
    internal fun chosenLines(): LineRange? {
        val (left, right) = editors ?: return null
        val file = shown?.file ?: return null
        val new = if (file.oldPath != null && file.newPath != null) !inOld else file.newPath != null
        val at = if (new) right else left
        val document = at.document
        val selection = at.selectionModel
        if (!selection.hasSelection()) return at.caretModel.logicalPosition.line.let { LineRange(file.path, new, it + 1, it + 1) }
        val from = document.getLineNumber(selection.selectionStart)
        val end = document.getLineNumber(selection.selectionEnd)
        // A selection that ends where a line starts has nothing of it.
        val to = if (end > from && document.getLineStartOffset(end) == selection.selectionEnd) end - 1 else end
        return LineRange(file.path, new, from + 1, to + 1)
    }

    private fun commentOnLines() {
        val lines = chosenLines() ?: return
        val head = shown?.head ?: return
        val dialog = LineCommentDialog(project, with(target.github) { "https://$host/$owner/$name" }, "$lines", commentDrafts[lines].orEmpty()) { commandFor(lines, head, it) }
        dialog.show()
        if (dialog.isOK) send(lines, head, dialog.text)
    }

    private fun commandFor(lines: LineRange, head: String, body: String): List<String> =
        GhCommands.commentOnLines(target.github, target.number, head, lines.path, lines.new, lines.from, lines.to, body)

    internal fun send(lines: LineRange, head: String, body: String) {
        // Until GitHub has it: opening the same lines again brings it back.
        commentDrafts[lines] = body
        val title = message("op.changes.comment", "$lines")
        StackFlows.writeFromPage(project, target, title, commandFor(lines, head, body)) { outcome ->
            SwingUtilities.invokeLater {
                when (outcome) {
                    ResolveOutcome.Done -> {
                        commentDrafts -= lines
                        target.onListChanged?.invoke()
                        if (!isDisposed) reload()
                    }
                    is ResolveOutcome.Refused -> Notifier.error(project, title, outcome.error)
                    ResolveOutcome.NotRun -> Unit
                }
            }
        }
    }

    private fun updateComment() {
        val file = shown?.file
        comment.isEnabled = editors != null && file != null
        comment.showHelp(if (!comment.isEnabled) Help(message("help.changes.comment.column"))
        else Help(message("help.changes.comment"), listOf(Help.gh(commandFor(LineRange(file!!.path, true, 1, 1), shown!!.head, "BODY").map { if (it == "line=1") "line=LINE" else it }))))
    }

    /** The file of the branch, when it is checked out here. */
    private fun localFile(): VirtualFile? {
        val head = target.listBranch ?: target.selection?.layer?.branch ?: return null
        val repository = service.repositoryFor(target.github)?.takeIf { it.currentBranchName == head } ?: return null
        return files.selectedValue?.newPath?.let(repository.root::findFileByRelativePath)
    }

    private fun openInEditor() {
        val line = editors?.second?.caretModel?.logicalPosition?.line ?: 0
        localFile()?.let { OpenFileDescriptor(project, it, line, 0).navigate(true) }
    }

    // ---------------------------------------------------------------- viewed

    private fun mark(path: String, value: Boolean) {
        val now = viewed ?: return
        viewed = now.with(path, value)
        marking += path to value
        updateHead()
        files.repaint()
        sendMarks()
        // As on GitHub: a file that was viewed gives way to the next one that was not.
        if (value) model.items.let { list ->
            val at = list.indexOfFirst { it.path == path }
            (list.drop(at + 1) + list.take(at)).firstOrNull { it.path !in viewedFiles }?.let { files.selectedIndex = list.indexOf(it) }
        }
        updateFile()
    }

    private fun sendMarks() {
        if (marked != null) return
        val (path, value) = marking.removeFirstOrNull() ?: return
        marked = path to value
        val id = viewed?.id ?: return
        val title = message(if (value) "op.changes.viewed" else "op.changes.unviewed", path)
        StackFlows.writeFromPage(project, target, title,
            GhCommands.markViewed(target.github, id, path, value)) { outcome ->
            SwingUtilities.invokeLater {
                marked = null
                if (isDisposed) return@invokeLater
                if (outcome != ResolveOutcome.Done) {
                    marking.removeAll { it.first == path }
                    viewed = viewed?.with(path, !value)
                    // Not in the status: the next file is being shown there. One that did not run has already said why.
                    if (outcome is ResolveOutcome.Refused) Notifier.error(project, title, outcome.error)
                    updateHead()
                    updateFile()
                    files.repaint()
                }
                sendMarks()
            }
        }
    }

    private fun ViewedFiles.with(path: String, value: Boolean): ViewedFiles =
        copy(viewed = if (value) viewed + path else viewed - path, changed = changed - path)

    private fun withPending(read: ViewedFiles): ViewedFiles = (listOfNotNull(marked) + marking).fold(read) { at, (path, value) -> at.with(path, value) }

    // ---------------------------------------------------------------- showing

    private fun updateHead() {
        val all = snapshot?.files.orEmpty()
        val seen = all.count { it.path in viewedFiles }
        fold.icon = if (folded) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown
        fold.text = when {
            snapshot == null -> message("changes.files")
            seen == 0 -> message("changes.files.count", all.size.toString())
            else -> message("changes.files.viewed", all.size.toString(), seen.toString())
        }
    }

    private fun updateFile() {
        val file = files.selectedValue
        place.text = file?.let { if (it.oldPath != null && it.newPath != null && it.oldPath != it.newPath) "${it.oldPath} → ${it.newPath}" else it.path }.orEmpty()
        place.toolTipText = null
        viewedBox.isEnabled = file != null && viewed != null
        viewedBox.isSelected = file != null && file.path in viewedFiles
        viewedBox.toolTipText = Help(
            viewedProblem?.let { message("help.changes.viewed.unknown", it) }
                ?: if (file != null && file.path in viewed?.changed.orEmpty()) message("help.changes.viewed.changed") else message("help.changes.viewed"),
            listOfNotNull(viewed?.let { file?.let { at -> Help.gh(GhCommands.markViewed(target.github, it.id, at.path, !viewedBox.isSelected)) } }),
        ).html
        val local = localFile()
        editor.isEnabled = local != null
        editor.showHelp(Help(if (local == null) message("help.changes.editor.none") else message("help.changes.editor", file?.path.orEmpty(), target.listBranch ?: target.selection?.layer?.branch.orEmpty())))
        val following = files.selectedIndex.takeIf { it >= 0 }?.let { model.items.getOrNull(it + 1) }
        nextFile.isVisible = following != null
        nextFile.text = following?.let { message("changes.next.file", it.path) }.orEmpty()
        previous.isEnabled = files.selectedIndex > 0
        next.isEnabled = following != null
    }

    private fun step(by: Int) {
        val index = files.selectedIndex + by
        if (index in 0 until model.size) files.selectedIndex = index
    }

    /** Shows [path] now if the changes are read, else once they are. */
    internal fun showFile(path: String) {
        if (snapshot == null) { focusFile = path; return }
        if (indexOf(path) < 0) filter.text = ""
        indexOf(path).takeIf { it >= 0 }?.let { files.selectedIndex = it }
    }

    private fun indexOf(path: String?): Int = if (path == null) -1 else model.items.indexOfFirst { it.newPath == path || it.oldPath == path }

    /** `M  name  folder            +15 −4`. */
    private inner class FileRenderer : JPanel(BorderLayout()), ListCellRenderer<ReviewFile> {
        private val left = SimpleColoredComponent().apply { isOpaque = false }
        private val right = SimpleColoredComponent().apply { isOpaque = false }

        init {
            border = JBUI.Borders.empty(1, 6)
            add(left, BorderLayout.CENTER)
            add(right, BorderLayout.EAST)
        }

        override fun getListCellRendererComponent(list: JList<out ReviewFile>, file: ReviewFile, index: Int, selected: Boolean, focused: Boolean): Component {
            background = UIUtil.getListBackground(selected, focused)
            val text = UIUtil.getListForeground(selected, focused)
            val seen = file.path in viewedFiles
            fun of(color: Color, bold: Boolean = false) = SimpleTextAttributes(if (bold) SimpleTextAttributes.STYLE_BOLD else SimpleTextAttributes.STYLE_PLAIN, if (selected && focused) text else color)
            val (letter, color) = when (file.status) {
                "added" -> "A" to StackColors.READY
                "removed" -> "D" to StackColors.CLOSED
                "renamed", "copied" -> "R" to StackColors.CURRENT
                else -> "M" to StackColors.QUEUED
            }
            left.clear()
            left.append(if (seen) "✓ " else if (file.path in viewed?.changed.orEmpty()) "• " else "   ", of(if (seen) StackColors.READY else StackColors.QUEUED))
            left.append("$letter  ", of(color, bold = true))
            left.append(file.path.substringAfterLast('/'), of(if (seen) UIUtil.getContextHelpForeground() else text, bold = !seen))
            val folder = file.path.substringBeforeLast('/', "")
            if (folder.isNotEmpty()) left.append("  $folder", of(UIUtil.getContextHelpForeground()))
            right.clear()
            if (file.additions > 0) right.append("+${file.additions}", of(StackColors.READY))
            if (file.deletions > 0) right.append(" −${file.deletions}", of(StackColors.CLOSED))
            // The getter makes it: inside a component the name alone is its field, still null.
            getAccessibleContext().accessibleName = "$letter ${file.path}"
            return this
        }
    }

    companion object {
        /** [file]: the one to show, as the review comments ask; else the first one. */
        fun show(project: Project, target: PrTarget, file: String? = null) {
            val view = PrWindow.show(project, target.url, message("review.changes.title", target.number.toString()), "Upstack.ReviewChanges") {
                ReviewChangesPanel(project, target, file)
            } as ReviewChangesPanel
            file?.let(view::showFile)
        }

        private const val WIDTH = 1050
        private const val HEIGHT = 650
        private const val ROWS = 8
        private const val FILTER_WIDTH = 200
        private const val DIFF_PLACE = "Upstack.Review"
        private const val FOLDED_ONCE = "upstack.review.folded.once"
    }
}
