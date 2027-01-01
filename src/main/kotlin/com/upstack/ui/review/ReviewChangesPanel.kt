package com.upstack.ui.review

import com.intellij.codeInsight.hint.HintManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextArea
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.ListPrFlows
import com.upstack.actions.PrFlows
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.stack.FileChanges
import com.upstack.stack.LineNote
import com.upstack.stack.NewerFiles
import com.upstack.stack.NewerRead
import com.upstack.stack.NotesRead
import com.upstack.stack.PrSize
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.ReviewBlob
import com.upstack.stack.ReviewDiffRead
import com.upstack.stack.ReviewDiffReader
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewFileRead
import com.upstack.stack.ReviewNotes
import com.upstack.stack.ReviewNotesReader
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewSide
import com.upstack.stack.ReviewSnapshot
import com.upstack.stack.ReviewThread
import com.upstack.stack.ReviewThreadRead
import com.upstack.stack.ReviewThreadReader
import com.upstack.stack.StackService
import com.upstack.stack.ViewedFiles
import com.upstack.stack.WriteOutcome
import com.upstack.ui.kit.BannerSlot
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.ConversationPopup
import com.upstack.ui.page.ConversationWrites
import com.upstack.ui.pr.PageTab
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseEvent
import java.time.Instant
import javax.swing.Action
import javax.swing.SwingUtilities

/**
 * The files a pull request changes, and the changes of the selected one with the conversations under their lines. The
 * files can be filtered and folded, and marked as viewed: the marks are the ones of GitHub.
 */
internal class ReviewChangesPanel(
    project: Project,
    private val target: PrTarget,
    /** The file to show once the changes are read (from the review comments); else the first one. */
    focusFile: String? = null,
    /** *Submit Review*, which takes the comments that wait with it. */
    private val submitReview: () -> Unit = { ListPrFlows.submitReview(project, target) },
    /** The conversations the page has just read, which are not asked for again when it opens. */
    private var known: List<ReviewThread>? = null,
    /** Shows the conversations of the pull request, also the ones that have no line here, on the given one if any. */
    private val showThreads: (ReviewThread?) -> Unit = { PrFlows.showPage(project, target, PageTab.THREADS) },
) : ChangesView(project, focusFile) {
    private val service = StackService.getInstance(project)
    private val memory = PullRequestMemory.getInstance(project)
    private val runGh: suspend (List<String>) -> GhResult = { args ->
        GhReads.getInstance(project).read(PrFlows.workDirFor(service, target), args)
    }

    private val viewedBox = JBCheckBox(message("changes.viewed"))
    private val comment = textLink(message("changes.comment"), Help(message("help.changes.comment.column"))) { commentOnLines() }
    private val elsewhere = textLink("", Help(message("help.changes.elsewhere")), AllIcons.General.Balloon) { showThreads(null) }
    private val notes = ReviewNotes.getInstance(project)
    private val banner = BannerSlot()
    private val news = BannerSlot()
    private val writes = ConversationWrites(project, target, ::showConversation, ::readThreads)
    /** The conversation that is open over its line. */
    private var conversation: ConversationPopup? = null
    private val nextThread = textLink("", Help(message("help.changes.conversation.next")), AllIcons.General.Balloon) { nextConversation() }
    /** The conversation *Next conversation* went to last, and the one it goes to once its file is on screen. */
    private var visited: String? = null
    private var goingTo: ReviewThread? = null

    private var snapshot: ReviewSnapshot? = null
    private var viewed: ViewedFiles? = null
    private var viewedProblem: String? = null
    /** The marks asked for and not yet on GitHub: one goes at a time. */
    private val marking = ArrayDeque<Pair<String, Boolean>>()
    private var marked: Pair<String, Boolean>? = null

    private var loadJob: Job? = null
    private var aheadJob: Job? = null
    /** What [readAhead] is asking for now: opening one of these files waits for them instead of asking again. */
    private var arriving: Pair<List<ReviewBlob>, Job>? = null
    /** What is not as it was in the last review, for these commits; and whether only that is seen. */
    private var newer: Pair<Pair<String, String>, NewerRead>? = null
    internal var onlyNew = false
        private set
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

    internal data class LineRange(val path: String, val new: Boolean, val from: Int, val to: Int) {
        override fun toString(): String = path.substringAfterLast('/') + ":" + if (from == to) "$to" else "$from-$to"
    }

    // For the tests, which see no window without a screen: what it shows and its options.
    internal val viewedFiles: Set<String> get() = viewed?.viewed.orEmpty()
    internal val canMark: Boolean get() = viewedBox.isEnabled
    /** The conversations of the file on screen. */
    internal val threadsHere: List<ReviewThread> get() = decoration?.threads.orEmpty()
    /** The comments that wait under the lines of the file on screen. */
    internal val notesHere: List<LineNote> get() = decoration?.notes.orEmpty()
    internal val waitingText: String get() = banner.text.orEmpty()
    internal val sides: Pair<Editor, Editor>? get() = marks?.let { it.left to it.right }
    internal val filesInMemory: Boolean get() = aheadJob?.isCompleted ?: false
    internal fun replyArea(threadId: String): JBTextArea = writes.replyOf(threadId).area
    internal fun sendReply(threadId: String) = writes.reply(threadId, replyArea(threadId))
    internal fun resolve(thread: ReviewThread) = writes.resolve(thread, !thread.resolved)
    internal val newsText: String get() = news.text.orEmpty()
    internal fun toggleViewed() = viewedBox.doClick()

    override val refreshAction: Action =
        ViewAction(message("checks.refresh"), Help(message("help.changes.refresh"), readCommands())) { reload() }

    override val seen: Set<String> get() = viewedFiles
    override val seenBefore: Set<String> get() = viewed?.changed.orEmpty()
    override val line: Int get() = marks?.right?.caretModel?.logicalPosition?.line ?: 0
    override val branch: String? get() = target.listBranch ?: target.selection?.layer?.branch
    override val folder: VirtualFile? get() = branch?.let { head -> service.repositoryFor(target.github)?.takeIf { it.currentBranchName == head }?.root }
    override val baseTitle: String get() = if (onlyNew) message("changes.new.base") else super.baseTitle

    private val all: FileChanges? get() = snapshot?.let { FileChanges(it.mergeBase, it.revisions.head, it.files) }

    /** Everything or, as if the reviewed commit were the base, only what is new since the last review. */
    override val changes: FileChanges? get() = if (onlyNew) newFiles?.let { files -> FileChanges(newer!!.first.first, newer!!.first.second, files) } ?: all else all

    private val newFiles: List<ReviewFile>? get() = (newer?.second as? NewerRead.Success)?.files?.takeIf { it.isNotEmpty() }

    /** At the left there is then the reviewed commit, and what is said of the base has no line there. */
    private fun threadsOf(file: ReviewFile): List<ReviewThread> = snapshot?.threads.orEmpty().filter { it.path == file.oldPath || it.path == file.newPath }
        .map { if (onlyNew && it.side == ReviewSide.LEFT) it.copy(line = null) else it }

    init {
        // Space marks it, as Enter and the arrows move: without leaving the list.
        files.registerKeyboardAction({ if (viewedBox.isEnabled) viewedBox.doClick() }, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE, 0), WHEN_FOCUSED)
        viewedBox.apply {
            isOpaque = false
            isFocusable = false
            addActionListener { files.selectedValue?.let { mark(it.path, isSelected) } }
        }
        comment.autoHideOnDisable = false
        elsewhere.isVisible = false
        build(listOf(viewedBox, comment, nextThread), over = news, under = banner, foot = elsewhere)
        updateComment()
        showWaiting()
        ReviewNotes.listen(project, target.url, this) { SwingUtilities.invokeLater { if (!isDisposed) notesChanged() } }
        memory.changes(target.url)?.let(::loaded)
        reload()
    }

    private fun readCommands(): List<String> = with(target) {
        listOf(GhCommands.prRevisions(url), GhCommands.prFiles(github, number), GhCommands.reviewThreads(github, number), GhCommands.viewedFiles(github, number)).map(Help::gh)
    }

    // ---------------------------------------------------------------- reading

    private fun reload() {
        loadJob?.cancel(null)
        startReading()
        loadJob = edt.launch {
            val marks = async { try { runGh(GhCommands.viewedFiles(target.github, target.number)) } catch (_: GhNotFoundException) { null } }
            val threads = known.also { known = null }
            val result = try { ReviewDiffReader.read(target.github, target.number, target.url, snapshot, threads, runGh) }
            catch (_: GhNotFoundException) { showError(message("state.gh.missing")); return@launch }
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
            readNews()
        }
    }

    // ---------------------------------------------------------------- only what is new

    private suspend fun readNews() {
        val review = viewed?.lastReview
        val now = all
        if (review == null || now == null) { newer = null; onlyNew = false; return showNews() }
        val key = review.commit to now.head
        // The commits are the same: so is what changed between them.
        if (newer?.first != key || newer?.second is NewerRead.Failure) {
            val read = try { NewerFiles.read(target.github, review.commit, now.head, now.files, runGh) } catch (_: GhNotFoundException) { return }
            val before = changes
            newer = key to read
            if (newFiles == null) onlyNew = false
            if (changes != before) showChanges()
        }
        showNews()
    }

    private fun showNews() {
        val review = viewed?.lastReview
        val read = newer?.second
        val count = newFiles?.size ?: 0
        when {
            review == null || read == null -> news.clear()
            read is NewerRead.Failure -> news.show(message("changes.new.failed", read.message), EditorNotificationPanel.Status.Warning)
            count == 0 -> news.clear()
            else -> news.show(if (onlyNew) message("changes.new.only") else message("changes.new.some", count, ReviewReport.ago(review.at, Instant.now()).orEmpty()), EditorNotificationPanel.Status.Info,
                BannerSlot.Option(message(if (onlyNew) "changes.new.all" else "changes.new.these")) { seeNew(!onlyNew) }, dismiss = false)
        }
        revalidate()
    }

    /** Only what is not as it was in the last review, against that version; or everything again. */
    internal fun seeNew(only: Boolean) {
        onlyNew = only && newFiles != null
        showChanges()
        showNews()
        updateComment()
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
        edt.launch {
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
        aheadJob = edt.launch {
            fileJob?.join()
            val whole = FileChanges(read.mergeBase, read.revisions.head, read.files)
            val blobs = read.files.filter { it.pieces != null }.take(MOST_AHEAD).flatMap { blobsOf(it, whole) }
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

    override suspend fun beforeReading(file: ReviewFile) {
        val now = changes ?: return
        arriving?.let { (some, read) -> if (blobsOf(file, now).any(some::contains)) read.join() }
    }

    override suspend fun contents(blobs: List<ReviewBlob>): Map<ReviewBlob, ReviewFileRead> = memory.contents(target.github, blobs, runGh)

    private fun loaded(read: ReviewSnapshot) {
        val isOther = snapshot?.revisions?.head != read.revisions.head
        snapshot = read
        // What was new is of other commits: everything, until it is read again.
        if (isOther) { newer = null; onlyNew = false; showNews() }
        showChanges()
        showConversation()
        followNotes(read)
    }

    /** The comments that wait go to where their lines are in these commits. */
    private fun followNotes(read: ReviewSnapshot) {
        val waiting = notes.of(target.url)
        if (waiting.all { it.commit == read.revisions.head && !it.lost }) return
        edt.launch {
            // The file that is being opened is likely one of theirs.
            fileJob?.join()
            val found = try { ReviewNotesReader.follow(read, waiting) { memory.contents(target.github, it, runGh) } } catch (_: GhNotFoundException) { return@launch }
            // Not read: they stay as they were, and sending them looks for their lines again and says why it cannot.
            if (found is NotesRead.Success) notes.move(target.url, found.notes)
        }
    }

    override fun onSame(what: Shown) = decorate(threadsOf(what.file))
    override fun onOpening() { elsewhere.isVisible = false }

    override fun onPut(what: Shown, request: SimpleDiffRequest) {
        val path = what.file.path
        marks = null
        gutters = emptyList()
        updateComment()
        val mine = ReviewDecoration(what.file, threadsOf(what.file), notesOf(path), { now ->
            if (shown === what && !isDisposed) {
                marks = now
                inOld = false
                listOf(now.left to true, now.right to false).forEach { (side, old) ->
                    side.contentComponent.addFocusListener(object : FocusAdapter() {
                        override fun focusGained(event: FocusEvent) { inOld = old }
                    })
                }
                // The lines of an old version are not the ones of the pull request: GitHub takes no comment there.
                gutters = if (onlyNew) emptyList() else listOf(now.left to false, now.right to true).map { (side, new) ->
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
        elsewhere.isVisible = false
        request.putUserData(ReviewDiffExtension.REVIEW, mine)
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

    private fun notesOf(path: String): List<LineNote> = notes.of(target.url).filter { it.path == path && it.commit == shown?.head && !it.lost && (it.new || !onlyNew) }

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
        if (text.isEmpty()) return banner.clear()
        if (text == banner.text) return
        banner.show(text, if (lost.isEmpty()) EditorNotificationPanel.Status.Info else EditorNotificationPanel.Status.Warning,
            BannerSlot.Option(message("changes.notes.submit")) { submitReview() },
            BannerSlot.Option(message("changes.notes.see")) { showMenu(banner, notes.of(target.url).map(::menuItem)) }, dismiss = false)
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
        PrFlows.writeOnGitHub(project, target, title, commandFor(lines, head, body), waits = true) { outcome ->
            SwingUtilities.invokeLater {
                when (outcome) {
                    WriteOutcome.Done -> {
                        commentDrafts -= lines
                        sent()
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
        comment.isEnabled = marks != null && file != null && !onlyNew
        comment.showHelp(if (onlyNew) Help(message("help.changes.new.comment"), off = message("changes.new.only")) else if (!comment.isEnabled) Help(message("help.changes.comment.column"))
        else Help(message("help.changes.comment"), listOf(Help.gh(commandFor(LineRange(file!!.path, true, 1, 1), shown!!.head, "BODY").map { if (it == "line=1") "line=LINE" else it }))))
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
        PrFlows.writeOnGitHub(project, target, title,
            GhCommands.markViewed(target.github, id, path, value), changes = false, waits = true) { outcome ->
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

    /** The unresolved conversations that have a line, as one finds them going down the files. */
    private fun openConversations(): List<Pair<ReviewFile, ReviewThread>> {
        return changes?.files.orEmpty().flatMap { file ->
            threadsOf(file).filter { !it.resolved && !it.outdated && it.line != null }.sortedBy { it.line }.map { file to it }
        }
    }

    /** Goes to the one after the last it went to or, if there is none, to the first one from this file on. */
    internal fun nextConversation() {
        val all = openConversations()
        val order = changes?.files.orEmpty().map { it.path }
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

    override fun updateFile() {
        super.updateFile()
        val open = openConversations().size
        nextThread.isVisible = open > 0
        nextThread.text = message("changes.conversation.next", open.toString())
        val file = files.selectedValue
        viewedBox.isEnabled = file != null && viewed != null
        viewedBox.isSelected = file != null && file.path in viewedFiles
        viewedBox.toolTipText = Help(
            viewedProblem?.let { message("help.changes.viewed.unknown", it) }
                ?: if (file != null && file.path in viewed?.changed.orEmpty()) message("help.changes.viewed.changed") else message("help.changes.viewed"),
            listOfNotNull(viewed?.let { file?.let { at -> Help.gh(GhCommands.markViewed(target.github, it.id, at.path, !viewedBox.isSelected)) } }),
        ).html
    }

    private companion object {
        const val MENU_TEXT = 60
        /** Texts in one question: GitHub takes about as long for these as for one. */
        const val AT_ONCE = 20
        /** Files that are read before they are opened. */
        const val MOST_AHEAD = 100
    }
}
