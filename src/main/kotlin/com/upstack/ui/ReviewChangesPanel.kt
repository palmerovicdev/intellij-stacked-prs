package com.upstack.ui

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.MessageDiffRequest
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.codeInsight.hint.HintManager
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.InlineBanner
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBList
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.ListPrFlows
import com.upstack.actions.PrTarget
import com.upstack.actions.StackFlows
import com.upstack.gh.GhReads
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.stack.LineNote
import com.upstack.stack.NotesRead
import com.upstack.stack.PrSize
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.ReviewBlob
import com.upstack.stack.ReviewDiffRead
import com.upstack.stack.ReviewDiffReader
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewFileRead
import com.upstack.stack.ReviewNotes
import com.upstack.stack.ReviewNotesReader
import com.upstack.stack.ReviewSide
import com.upstack.stack.ReviewSnapshot
import com.upstack.stack.ReviewThread
import com.upstack.stack.ReviewThreadRead
import com.upstack.stack.ReviewThreadReader
import com.upstack.stack.StackService
import com.upstack.stack.ViewedFiles
import com.upstack.stack.WriteOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseEvent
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
    /** *Submit Review*, which takes the comments that wait with it. */
    private val submitReview: () -> Unit = { ListPrFlows.submitReview(project, target) },
    /** Shows the conversations of the pull request, also the ones that have no line here, on the given one if any. */
    private val showThreads: (ReviewThread?) -> Unit = { ReviewCommentsPanel.show(project, target, it?.id) },
) : PageView() {
    private val service = StackService.getInstance(project)
    private val memory = PullRequestMemory.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val runGh: suspend (List<String>) -> GhResult = { args ->
        GhReads.getInstance(project).read(StackFlows.workDirFor(service, target), args)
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
    private val notes = ReviewNotes.getInstance(project)
    private val banner = JPanel(BorderLayout()).apply { isOpaque = false }
    /** What [banner] says now. */
    private var bannerText = ""
    private val writes = ConversationWrites(project, target, ::showConversation, ::readThreads)
    /** The conversation that is open over its line. */
    private var conversation: ConversationPopup? = null
    private val nextThread = textLink("", Help(message("help.changes.conversation.next")), AllIcons.General.Balloon) { nextConversation() }
    /** The conversation *Next conversation* went to last, and the one it goes to once its file is on screen. */
    private var visited: String? = null
    private var goingTo: ReviewThread? = null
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
    private var aheadJob: Job? = null
    /** What [readAhead] is asking for now: opening one of these files waits for them instead of asking again. */
    private var arriving: Pair<List<ReviewBlob>, Job>? = null
    private var generation = 0
    private var resetting = false
    /** What is between the lines of the file on screen, and its two editors when there are two. */
    private var decoration: ReviewDecoration? = null
    private var marks: ReviewMarks? = null
    /** What shows a *+* beside the lines one can comment on, of each side. */
    internal var gutters: List<CommentGutter> = emptyList()
        private set
    /** The side the cursor was last in: a click on *Comment…* takes the focus away from it. */
    private var inOld = false
    /** What was written for some lines and did not reach GitHub, by file, side and lines. */
    private val commentDrafts = HashMap<LineRange, String>()
    private var pageRead: Pair<PrSize, String?>? = null

    private data class Shown(val file: ReviewFile, val mergeBase: String, val head: String, val left: String, val right: String)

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
    internal val threadsHere: List<ReviewThread> get() = decoration?.threads.orEmpty()
    /** The comments that wait under the lines of the file on screen. */
    internal val notesHere: List<LineNote> get() = decoration?.notes.orEmpty()
    internal val waitingText: String get() = bannerText
    internal val sides: Pair<Editor, Editor>? get() = marks?.let { it.left to it.right }
    internal val filesInMemory: Boolean get() = aheadJob?.isCompleted ?: false
    internal fun replyArea(threadId: String): JBTextArea = writes.replyOf(threadId).area
    internal fun sendReply(threadId: String) = writes.reply(threadId, replyArea(threadId))
    internal fun resolve(thread: ReviewThread) = writes.resolve(thread, !thread.resolved)
    internal fun filterBy(text: String) { filter.text = text }
    internal fun toggleViewed() = viewedBox.doClick()

    override val refreshAction: Action =
        ViewAction(message("checks.refresh"), Help(message("help.changes.refresh"), readCommands())) { reload() }

    override val focused: JComponent get() = files

    init {
        build()
        ReviewNotes.listen(project, target.url, this) { SwingUtilities.invokeLater { if (!isDisposed) notesChanged() } }
        memory.changes(target.url)?.let(::loaded)
        reload()
    }

    private fun readCommands(): List<String> = with(target) {
        listOf(GhCommands.prRevisions(url), GhCommands.prFiles(github, number), GhCommands.reviewThreads(github, number), GhCommands.viewedFiles(github, number)).map(Help::gh)
    }

    private fun build() {
        files.apply {
            setExpandableItemsEnabled(false)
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
        val options = row(previous, next, viewedBox, comment, nextThread, editor, gap = 12)
        val top = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            isOpaque = false
            add(head, BorderLayout.NORTH)
            add(filesScroll, BorderLayout.CENTER)
            add(ends(place, options).apply { border = JBUI.Borders.empty(6, 0) }, BorderLayout.SOUTH)
        }
        layout = BorderLayout(0, JBUI.scale(4))
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(top, BorderLayout.CENTER)
            add(banner, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        add(diff.component, BorderLayout.CENTER)
        add(ends(row(status, elsewhere), nextFile), BorderLayout.SOUTH)
        if (!inPage) preferredSize = JBUI.size(WIDTH, HEIGHT)
        elsewhere.isVisible = false
        updateHead()
        updateFile()
        updateComment()
        showWaiting()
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
                    readAhead(result.snapshot)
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

    /**
     * What the page of the pull request read. [changes]: its size and its
     * last commit; if they are others, so are the files, which are read again.
     */
    internal fun feed(threads: List<ReviewThread>, changes: Pair<PrSize, String?>?) {
        val before = pageRead
        pageRead = changes ?: before
        if (before != null && changes != null && before != changes) { reload(); return }
        val current = snapshot ?: return
        if (loadJob?.isActive == true || current.threads == threads) return
        snapshot = current.copy(threads = threads).also { memory.keep(target.url, it) }
        files.selectedValue?.let(::openFile)
        updateFile()
        showConversation()
    }

    /** Only the conversations again, after one changed from here. */
    private fun readThreads(after: () -> Unit) {
        // What is being read may be from before the change.
        if (snapshot == null || loadJob?.isActive == true) { reload(); after(); return }
        scope.launch {
            val read = try { ReviewThreadReader.read(target.github, target.number, runGh) } catch (_: GhNotFoundException) { null }
            if (read is ReviewThreadRead.Success) feed(read.threads, null)
            after()
        }
    }

    /**
     * The files that are not open yet, in the background and many in each question: going to one of them waits for
     * nothing. The ones that do not come, or are too big for GitHub to show, are read when they are opened.
     */
    private fun readAhead(read: ReviewSnapshot) {
        aheadJob?.cancel(null)
        aheadJob = scope.launch {
            fileJob?.join()
            val blobs = read.files.filter { it.pieces != null }.take(MOST_AHEAD).flatMap { blobsOf(it, read) }
            blobs.filter { memory.file(target.github, it.commit, it.path) == null }.chunked(AT_ONCE).forEach { some ->
                val read = launch {
                    // Opening one of them says that there is no gh.
                    try { memory.contents(target.github, some, runGh) } catch (_: GhNotFoundException) { }
                }
                arriving = some to read
                read.join()
            }
        }
    }

    private fun blobsOf(file: ReviewFile, read: ReviewSnapshot): List<ReviewBlob> =
        listOfNotNull(file.oldPath?.let { ReviewBlob(it, read.mergeBase) }, file.newPath?.let { ReviewBlob(it, read.revisions.head) })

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
        showConversation()
        followNotes(read)
    }

    /** The comments that wait go to where their lines are in these commits. */
    private fun followNotes(read: ReviewSnapshot) {
        val waiting = notes.of(target.url)
        if (waiting.all { it.commit == read.revisions.head && !it.lost }) return
        scope.launch {
            // The file that is being opened is likely one of theirs.
            fileJob?.join()
            val found = try { ReviewNotesReader.follow(read, waiting) { memory.contents(target.github, it, runGh) } } catch (_: GhNotFoundException) { return@launch }
            // Not read: they stay as they were, and sending them looks for their lines again and says why it cannot.
            if (found is NotesRead.Success) notes.move(target.url, found.notes)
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
            if (now.file == file && now.mergeBase == current.mergeBase && now.head == current.revisions.head && loadedFile == file.path) {
                status.text = message("review.changes.loaded", file.path)
                decorate(here)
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
            arriving?.let { (some, read) -> if (blobsOf(file, current).any(some::contains)) read.join() }
            val contents = try {
                memory.contents(target.github, blobsOf(file, current), runGh)
            } catch (_: GhNotFoundException) { showError(message("prs.no.gh")); return@launch }
            if (version != generation) return@launch
            val failure = contents.values.filterIsInstance<ReviewFileRead.Failure>().firstOrNull()
            if (failure != null) { showError(failure.message); return@launch }
            fun text(path: String?, commit: String) = path?.let { (contents[ReviewBlob(it, commit)] as? ReviewFileRead.Text)?.content }.orEmpty()
            put(Shown(file, current.mergeBase, current.revisions.head, text(file.oldPath, current.mergeBase), text(file.newPath, current.revisions.head)), here)
        }
    }

    private fun put(what: Shown, threads: List<ReviewThread>) {
        val path = what.file.path
        val type = FileTypeManager.getInstance().getFileTypeByFileName(path)
        val content = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(null, content.create(project, what.left, type), content.create(project, what.right, type),
            what.file.oldPath?.takeIf { it != path } ?: message("review.changes.base"), message("review.changes.head"))
        marks = null
        updateComment()
        val mine = ReviewDecoration(what.file, threads, notesOf(path), { now ->
            if (shown === what && !isDisposed) {
                marks = now
                inOld = false
                listOf(now.left to true, now.right to false).forEach { (side, old) ->
                    side.contentComponent.addFocusListener(object : FocusAdapter() {
                        override fun focusGained(event: FocusEvent) { inOld = old }
                    })
                }
                gutters = listOf(now.left to false, now.right to true).map { (side, new) ->
                    CommentGutter(side, now.viewer, { linesAt(side, new, it) }) { lines -> commentOn(LineRange(path, new, lines.first, lines.last)) }
                }
                updateComment()
                SwingUtilities.invokeLater(::goToConversation)
            }
        }, ::openConversation, ::editNote) { unplaced ->
            if (shown === what && !isDisposed) {
                if (unplaced == null) { marks = null; updateComment() }
                showElsewhere(unplaced)
            }
        }
        decoration = mine
        request.putUserData(ReviewDiffExtension.REVIEW, mine)
        shown = what
        loadedFile = path
        elsewhere.isVisible = false
        status.text = message("review.changes.loaded", path)
        diff.setRequest(request)
    }

    /** One column has no place for the conversations, and neither has a line that is gone. */
    private fun showElsewhere(unplaced: Int?) {
        val count = unplaced ?: decoration?.threads.orEmpty().size
        elsewhere.isVisible = count > 0
        elsewhere.text = message(if (unplaced == null) "changes.elsewhere.column" else "changes.elsewhere", count)
    }

    /** What is between the lines of the file on screen, if it is other: the file and its scroll stay as they are. */
    private fun decorate(threads: List<ReviewThread>) {
        val here = decoration ?: return
        val waiting = notesOf(here.file.path)
        if (here.threads == threads && here.notes == waiting) return
        here.threads = threads
        here.notes = waiting
        marks?.show() ?: showElsewhere(null)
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
        val (left, right) = sides ?: return null
        val file = shown?.file ?: return null
        val new = if (file.oldPath != null && file.newPath != null) !inOld else file.newPath != null
        val at = if (new) right else left
        return selectedLines(at)?.let { LineRange(file.path, new, it.first, it.last) }
            ?: at.caretModel.logicalPosition.line.let { LineRange(file.path, new, it + 1, it + 1) }
    }

    /** From 1. */
    private fun selectedLines(editor: Editor): IntRange? {
        val (document, selection) = editor.document to editor.selectionModel
        if (!selection.hasSelection()) return null
        val from = document.getLineNumber(selection.selectionStart)
        val end = document.getLineNumber(selection.selectionEnd)
        // A selection that ends where a line starts has nothing of it.
        val to = if (end > from && document.getLineStartOffset(end) == selection.selectionEnd) end - 1 else end
        return from + 1..to + 1
    }

    /** What a comment at [line] would be on: the selection, when it is in it; null where GitHub takes none. */
    private fun linesAt(editor: Editor, new: Boolean, line: Int): IntRange? {
        val file = shown?.file ?: return null
        if ((if (new) file.newPath else file.oldPath) == null) return null
        return listOfNotNull(selectedLines(editor)?.takeIf { line in it }, line..line).firstOrNull { file.takes(new, it.first, it.last) }
    }

    private fun commentOnLines() {
        chosenLines()?.let(::commentOn)
    }

    private fun commentOn(lines: LineRange) {
        val now = shown ?: return
        val place = (if (lines.new) marks?.right else marks?.left) ?: return
        if (!now.file.takes(lines.new, lines.from, lines.to)) {
            HintManager.getInstance().showErrorHint(place, message("changes.comment.far"))
            return
        }
        val says = LineNote.lines(if (lines.new) now.right else now.left).let { it.subList(minOf(lines.from - 1, it.size), minOf(lines.to, it.size)) }
        val dialog = commentDialog(lines, now.head, says, commentDrafts[lines].orEmpty(), waiting = false)
        when (dialog.choice) {
            LineCommentDialog.Choice.KEEP -> {
                commentDrafts -= lines
                notes.add(target.url, lines.path, lines.new, lines.from, lines.to, says, dialog.text, now.head)
            }
            LineCommentDialog.Choice.SEND -> send(lines, now.head, dialog.text)
            else -> Unit
        }
    }

    private fun commentDialog(lines: LineRange, head: String, says: List<String>, draft: String, waiting: Boolean): LineCommentDialog =
        // GitHub puts a suggestion in the file as it is: there is nowhere to put one for lines that are gone.
        LineCommentDialog(project, writes.web, "$lines", draft, says.takeIf { lines.new && it.isNotEmpty() }, waiting) { commandFor(lines, head, it) }.also { it.show() }

    // ---------------------------------------------------------------- what waits for the review

    private fun notesOf(path: String): List<LineNote> = notes.of(target.url).filter { it.path == path && it.commit == shown?.head && !it.lost }

    private fun notesChanged() {
        showWaiting()
        decoration?.let { decorate(it.threads) }
        // Under review there is no other place where one sees how many there are.
        revalidate()
    }

    /** How many comments wait, and what to do with them. */
    private fun showWaiting() {
        val waiting = notes.of(target.url)
        val lost = waiting.filter { it.lost }
        val text = listOfNotNull(
            if (waiting.isEmpty()) null else message("changes.notes.waiting", waiting.size),
            if (lost.isEmpty()) null else message("changes.notes.lost", lost.size),
        ).joinToString(" ")
        if (text == bannerText) return
        bannerText = text
        banner.removeAll()
        if (waiting.isNotEmpty()) {
            val status = if (lost.isEmpty()) EditorNotificationPanel.Status.Info else EditorNotificationPanel.Status.Warning
            banner.add(InlineBanner(text, status).showCloseButton(false).apply {
                addAction(message("changes.notes.submit"), null) { submitReview() }
                addAction(message("changes.notes.see"), null) { showMenu(banner, notes.of(target.url).map(::menuItem)) }
            })
        }
        banner.revalidate()
        banner.repaint()
    }

    private fun menuItem(note: LineNote): MenuItem {
        val says = note.body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        return MenuItem("${note.place}  ${if (says.length > MENU_TEXT) says.take(MENU_TEXT) + "…" else says}",
            Help(message(if (note.lost) "help.changes.notes.see.lost" else "help.changes.notes.see", note.path)),
            if (note.lost) AllIcons.General.Warning else AllIcons.General.Balloon) { if (!note.lost) showFile(note.path); editNote(note) }
    }

    private fun editNote(asked: LineNote) {
        // The one there is now: its lines or its text may be others since it was drawn.
        val note = notes.of(target.url).firstOrNull { it.id == asked.id } ?: return
        val lines = LineRange(note.path, note.new, note.from, note.to)
        val dialog = commentDialog(lines, note.commit, note.lines, note.body, waiting = true)
        when (dialog.choice) {
            LineCommentDialog.Choice.KEEP -> notes.rewrite(target.url, note.id, dialog.text)
            LineCommentDialog.Choice.SEND -> send(lines, note.commit, dialog.text) { notes.forget(target.url, listOf(note.id)) }
            LineCommentDialog.Choice.DISCARD -> notes.forget(target.url, listOf(note.id))
            null -> Unit
        }
    }

    // ---------------------------------------------------------------- conversations

    private fun openConversation(thread: ReviewThread, event: MouseEvent) {
        val open = ConversationPopup(writes, thread.id, showThreads)
        conversation = open
        open.show(thread)
        open.popup { if (conversation === open) conversation = null }.show(RelativePoint(event))
    }

    /** The one that is open, as it is now. */
    private fun showConversation() {
        val open = conversation ?: return
        open.show(snapshot?.threads?.firstOrNull { it.id == open.id })
    }

    private fun commandFor(lines: LineRange, head: String, body: String): List<String> =
        GhCommands.commentOnLines(target.github, target.number, head, lines.path, lines.new, lines.from, lines.to, body)

    /** [sent]: once GitHub has it. */
    internal fun send(lines: LineRange, head: String, body: String, sent: () -> Unit = {}) {
        // Until GitHub has it: opening the same lines again brings it back.
        commentDrafts[lines] = body
        val title = message("op.changes.comment", "$lines")
        StackFlows.writeOnGitHub(project, target, title, commandFor(lines, head, body)) { outcome ->
            SwingUtilities.invokeLater {
                when (outcome) {
                    WriteOutcome.Done -> {
                        commentDrafts -= lines
                        sent()
                        target.onListChanged?.invoke()
                        if (!isDisposed) readThreads {}
                    }
                    is WriteOutcome.Refused -> Notifier.error(project, title, Notifier.html(outcome.error))
                    WriteOutcome.NotRun -> Unit
                }
            }
        }
    }

    private fun updateComment() {
        val file = shown?.file
        comment.isEnabled = marks != null && file != null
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
        val line = marks?.right?.caretModel?.logicalPosition?.line ?: 0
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
        StackFlows.writeOnGitHub(project, target, title,
            GhCommands.markViewed(target.github, id, path, value)) { outcome ->
            SwingUtilities.invokeLater {
                marked = null
                if (isDisposed) return@invokeLater
                if (outcome != WriteOutcome.Done) {
                    marking.removeAll { it.first == path }
                    viewed = viewed?.with(path, !value)
                    // Not in the status: the next file is being shown there. One that did not run has already said why.
                    if (outcome is WriteOutcome.Refused) Notifier.error(project, title, Notifier.html(outcome.error))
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

    /** The unresolved conversations that have a line, as one finds them going down the files. */
    private fun openConversations(): List<Pair<ReviewFile, ReviewThread>> {
        val read = snapshot ?: return emptyList()
        return read.files.flatMap { file ->
            read.threads.filter { !it.resolved && !it.outdated && it.line != null && (it.path == file.newPath || it.path == file.oldPath) }.sortedBy { it.line }.map { file to it }
        }
    }

    /** Goes to the one after the last it went to or, if there is none, to the first one from this file on. */
    internal fun nextConversation() {
        val all = openConversations()
        val order = snapshot?.files.orEmpty().map { it.path }
        val here = order.indexOf(files.selectedValue?.path)
        val last = all.indexOfFirst { it.second.id == visited && it.first.path == files.selectedValue?.path }
        val (file, thread) = (if (last >= 0) all.getOrNull(last + 1) else all.firstOrNull { order.indexOf(it.first.path) >= here }) ?: all.firstOrNull() ?: return
        visited = thread.id
        goingTo = thread
        showFile(file.path)
        goToConversation()
    }

    /** Puts it in the middle, if its file is on screen. */
    private fun goToConversation() {
        val thread = goingTo ?: return
        val now = marks ?: return
        if (isDisposed || decoration?.threads?.any { it.id == thread.id } != true) return
        goingTo = null
        val editor = if (thread.side == ReviewSide.LEFT) now.left else now.right
        editor.caretModel.moveToLogicalPosition(LogicalPosition(((thread.line ?: 1) - 1).coerceIn(0, maxOf(0, editor.document.lineCount - 1)), 0))
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
    }

    private fun updateFile() {
        val open = openConversations().size
        nextThread.isVisible = open > 0
        nextThread.text = message("changes.conversation.next", open.toString())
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
            toolTipText = Help(file.path).html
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
        private const val MENU_TEXT = 60
        /** Texts in one question: GitHub takes about as long for these as for one. */
        private const val AT_ONCE = 20
        /** Files that are read before they are opened. */
        private const val MOST_AHEAD = 100
        private const val DIFF_PLACE = "Upstack.Review"
        private const val FOLDED_ONCE = "upstack.review.folded.once"
    }
}
