package com.upstack.ui.review

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.MessageDiffRequest
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhNotFoundException
import com.upstack.stack.FileChanges
import com.upstack.stack.ReviewBlob
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewFileRead
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.PageView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.event.DocumentEvent

/** The files that change between two commits, which can be filtered and folded, and the changes of the selected one. */
internal abstract class ChangesView(protected val project: Project, /** The file to show once the changes are read; else the first one. */ private var focusFile: String?) : PageView() {
    protected val edt = scope + Dispatchers.EDT
    protected val model = CollectionListModel<ReviewFile>()
    protected val files = JBList(model)
    private val filter = SearchTextField(false)
    private val fold = textLink("", Help(message("help.changes.fold"))) { folded = !folded }
    private val filesScroll = JBScrollPane(files, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER)
    private val place = textLabel("")
    private val editor = textLink(message("changes.editor"), Help(message("help.changes.editor.none"))) { openInEditor() }
    private val previous = iconLink(AllIcons.Actions.PreviousOccurence, message("changes.previous"), Help(message("help.changes.previous"))) { step(-1) }
    private val next = iconLink(AllIcons.Actions.NextOccurence, message("changes.next"), Help(message("help.changes.next"))) { step(1) }
    protected val status = textLabel("").apply { font = JBFont.small() }
    private val nextFile = textLink("", Help(message("help.changes.next"))) { step(1) }
    protected val diff = DiffManager.getInstance().createRequestPanel(project, this, null)

    /** What is on screen: the same file of the same commits is not put again. */
    protected var shown: Shown? = null
        private set
    protected var fileJob: Job? = null
        private set
    private var generation = 0
    private var resetting = false

    protected data class Shown(val file: ReviewFile, val base: String, val head: String, val left: String, val right: String)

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
    internal val headText: String get() = fold.text
    internal val nextText: String get() = nextFile.text.takeIf { nextFile.isVisible }.orEmpty()
    internal fun filterBy(text: String) { filter.text = text }

    override val focused: JComponent get() = files

    /** What is seen; null while it is not read. */
    protected abstract val changes: FileChanges?
    /** What the left side is, when the file was called the same. */
    protected open val baseTitle: String get() = message("review.changes.base")
    protected open val headTitle: String get() = message("review.changes.head")
    /** The branch they are of, and its folder when it is the one that is checked out. */
    protected abstract val branch: String?
    protected abstract val folder: VirtualFile?
    /** The ones that were seen and, of the others, the ones that changed since. */
    protected open val seen: Set<String> get() = emptySet()
    protected open val seenBefore: Set<String> get() = emptySet()

    protected abstract suspend fun contents(blobs: List<ReviewBlob>): Map<ReviewBlob, ReviewFileRead>
    /** Before [file] is read. */
    protected open suspend fun beforeReading(file: ReviewFile) {}
    /** The file on screen is other, and its text comes. */
    protected open fun onOpening() {}
    /** [what] is the same one that was on screen. */
    protected open fun onSame(what: Shown) {}
    protected open fun onPut(what: Shown, request: SimpleDiffRequest) {}
    /** The line to go to in the editor, from 0. */
    protected open val line: Int get() = 0

    /** Called once by who is made, when its parts are. [options]: of the file, before *Open in Editor*. [under]: under the files. [foot]: after the status. */
    protected fun build(options: List<JComponent>, over: JComponent? = null, under: JComponent? = null, foot: JComponent? = null) {
        files.apply {
            setExpandableItemsEnabled(false)
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            cellRenderer = FileRenderer()
            visibleRowCount = ROWS
            emptyText.clear()
            accessibleContext.accessibleName = message("review.changes.files")
            addListSelectionListener { if (!it.valueIsAdjusting && !resetting) selectedValue?.let(::openFile) }
        }
        filter.apply {
            textEditor.emptyText.text = message("changes.filter")
            textEditor.accessibleContext.accessibleName = message("changes.filter")
            addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = showFiles()
            })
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
        listOf(previous, next).forEach { it.autoHideOnDisable = false }
        val head = ends(row(fold), JPanel(BorderLayout()).apply {
            isOpaque = false
            add(filter, BorderLayout.CENTER)
            preferredSize = Dimension(JBUI.scale(FILTER_WIDTH), filter.preferredSize.height)
        })
        val top = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            isOpaque = false
            add(head, BorderLayout.NORTH)
            add(filesScroll, BorderLayout.CENTER)
            // The arrows of the file beside its name.
            val file = JPanel(BorderLayout(JBUI.scale(8), 0)).apply { isOpaque = false; add(row(previous, next), BorderLayout.WEST); add(place, BorderLayout.CENTER) }
            add(ends(file, row(*(options + editor).toTypedArray(), gap = 12)).apply { border = JBUI.Borders.empty(6, 0) }, BorderLayout.SOUTH)
        }
        layout = BorderLayout(0, JBUI.scale(4))
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            over?.let { add(it, BorderLayout.NORTH) }
            add(top, BorderLayout.CENTER)
            under?.let { add(it, BorderLayout.SOUTH) }
        }, BorderLayout.NORTH)
        add(diff.component, BorderLayout.CENTER)
        add(ends(if (foot == null) row(status) else row(status, foot), nextFile), BorderLayout.SOUTH)
        updateHead()
        updateFile()
    }

    // ---------------------------------------------------------------- reading

    /** What is being read of a file is not waited for any more. */
    protected fun startReading() {
        generation++
        fileJob?.cancel(null)
        status.text = message(if (changes == null) "review.changes.loading" else "changes.again")
        if (changes == null) diff.setRequest(MessageDiffRequest(message("review.changes.loading")))
    }

    /** [changes] are others. */
    protected fun showChanges() {
        // The file asked for, once: then the one that was open, if it is still there.
        val asked = focusFile ?: files.selectedValue?.path
        focusFile = null
        showFiles(asked)
        if (changes?.files?.isEmpty() == true) {
            status.text = message("review.changes.no.files")
            diff.setRequest(MessageDiffRequest(message("review.changes.no.files")))
        }
    }

    protected fun blobsOf(file: ReviewFile, of: FileChanges): List<ReviewBlob> =
        listOfNotNull(file.oldPath?.let { ReviewBlob(it, of.base) }, file.newPath?.let { ReviewBlob(it, of.head) })

    /** The files the filter leaves, with [select] selected or, if it is not there, the one that was. */
    private fun showFiles(select: String? = files.selectedValue?.path) {
        val words = filter.text.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        val left = changes?.files.orEmpty().filter { file -> words.all { it in file.path.lowercase() } }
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

    protected fun openFile(file: ReviewFile) {
        val current = changes ?: return
        files.ensureIndexIsVisible(files.selectedIndex)
        updateFile()
        shown?.let { now ->
            if (now.file == file && now.base == current.base && now.head == current.head && loadedFile == file.path) {
                status.text = ""
                onSame(now)
                return
            }
        }
        fileJob?.cancel(null)
        val version = ++generation
        loadedFile = null
        shown = null
        onOpening()
        status.text = message("review.changes.loading.file", file.path)
        fileJob = edt.launch {
            beforeReading(file)
            val contents = try { contents(blobsOf(file, current)) } catch (_: GhNotFoundException) { showError(message("state.gh.missing")); return@launch }
            if (version != generation) return@launch
            val failure = contents.values.filterIsInstance<ReviewFileRead.Failure>().firstOrNull()
            if (failure != null) { showError(failure.message); return@launch }
            fun text(path: String?, commit: String) = path?.let { (contents[ReviewBlob(it, commit)] as? ReviewFileRead.Text)?.content }.orEmpty()
            put(Shown(file, current.base, current.head, text(file.oldPath, current.base), text(file.newPath, current.head)))
        }
    }

    private fun put(what: Shown) {
        val path = what.file.path
        val type = FileTypeManager.getInstance().getFileTypeByFileName(path)
        val content = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(null, content.create(project, what.left, type), content.create(project, what.right, type),
            what.file.oldPath?.takeIf { it != path } ?: baseTitle, headTitle)
        shown = what
        loadedFile = path
        status.text = ""
        onPut(what, request)
        diff.setRequest(request)
    }

    protected fun showError(error: String) {
        val text = message("review.changes.error", error.ifBlank { message("review.changes.error.unknown") })
        status.text = text
        // What was read before stays.
        if (shown == null) diff.setRequest(MessageDiffRequest(text))
    }

    // ---------------------------------------------------------------- showing

    private fun localFile(): VirtualFile? = files.selectedValue?.newPath?.let { path -> folder?.findFileByRelativePath(path) }

    private fun openInEditor() {
        localFile()?.let { OpenFileDescriptor(project, it, line, 0).navigate(true) }
    }

    protected open fun updateHead() {
        val all = changes?.files
        val marked = all.orEmpty().count { it.path in seen }
        fold.icon = if (folded) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown
        fold.text = when {
            all == null -> message("changes.files")
            marked == 0 -> message("changes.files.count", all.size.toString())
            else -> message("changes.files.viewed", all.size.toString(), marked.toString())
        }
    }

    protected open fun updateFile() {
        val file = files.selectedValue
        place.text = file?.let { if (it.oldPath != null && it.newPath != null && it.oldPath != it.newPath) "${it.oldPath} → ${it.newPath}" else it.path }.orEmpty()
        place.toolTipText = null
        val local = localFile()
        editor.isEnabled = local != null
        editor.showHelp(Help(if (local == null) message("help.changes.editor.none") else message("help.changes.editor", file?.path.orEmpty(), branch.orEmpty())))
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
        if (changes == null) { focusFile = path; return }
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
            val done = file.path in seen
            fun of(color: Color, bold: Boolean = false) = SimpleTextAttributes(if (bold) SimpleTextAttributes.STYLE_BOLD else SimpleTextAttributes.STYLE_PLAIN, if (selected && focused) text else color)
            val (letter, color) = when (file.status) {
                "added" -> "A" to StackColors.READY
                "removed" -> "D" to StackColors.CLOSED
                "renamed", "copied" -> "R" to StackColors.CURRENT
                else -> "M" to StackColors.QUEUED
            }
            left.clear()
            left.append(if (done) "✓ " else if (file.path in seenBefore) "• " else "   ", of(if (done) StackColors.READY else StackColors.QUEUED))
            left.append("$letter  ", of(color, bold = true))
            left.append(file.path.substringAfterLast('/'), of(if (done) UIUtil.getContextHelpForeground() else text, bold = !done))
            val folder = file.path.substringBeforeLast('/', "")
            if (folder.isNotEmpty()) left.append("  $folder", of(UIUtil.getContextHelpForeground()))
            right.clear()
            if (file.additions > 0) right.append("+${file.additions}", of(StackColors.READY))
            if (file.deletions > 0) right.append(" −${file.deletions}", of(StackColors.CLOSED))
            // The getter makes it: inside a component the name alone is its field, still null.
            getAccessibleContext().accessibleName = "$letter ${file.path}"
            toolTipText = Help(file.path).html
            return this
        }
    }

    private companion object {
        const val ROWS = 8
        const val FILTER_WIDTH = 200
        const val DIFF_PLACE = "Upstack.Review"
        const val FOLDED_ONCE = "upstack.review.folded.once"
    }
}
