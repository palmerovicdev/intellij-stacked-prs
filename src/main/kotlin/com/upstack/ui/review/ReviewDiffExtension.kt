package com.upstack.ui.review

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffExtension
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.upstack.UpstackBundle.message
import com.upstack.stack.LineNote
import com.upstack.stack.ReviewDiff
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewSide
import com.upstack.stack.ReviewThread
import com.upstack.ui.kit.StackColors
import java.awt.event.MouseEvent

/** What goes between the lines of a file: its conversations, and what was written and waits to be sent. */
internal class ReviewDecoration(
    val file: ReviewFile,
    /** The ones of now: the viewer may be made again, with one column or two, after they changed. */
    var threads: List<ReviewThread>,
    var notes: List<LineNote> = emptyList(),
    /** The file is on screen, in two columns. */
    val onMarks: (ReviewMarks) -> Unit = {},
    val onThread: ((ReviewThread, MouseEvent) -> Unit)? = null,
    val onNote: ((LineNote) -> Unit)? = null,
    /** null means the current diff tool does not expose distinct left/right editors. */
    val onUnplacedCount: (Int?) -> Unit,
)

/** The two editors of a file, as it was and as it is, with its [decoration] between their lines. */
internal class ReviewMarks(private val decoration: ReviewDecoration, val left: Editor, val right: Editor, val viewer: Disposable) {
    private var shown: Disposable? = null

    /** Draws the decoration as it is now. The file does not move. */
    fun show() {
        val sides = listOf(left, right)
        val before = sides.map(::position)
        shown?.let(Disposer::dispose)
        val layer = Disposer.newDisposable(viewer, "Upstack conversations").also { shown = it }
        val positions = ReviewDiff.positionThreads(decoration.file, decoration.threads, left.document.lineCount, right.document.lineCount)
        val threads = positions.anchored.map { (thread, line) ->
            (thread.side == ReviewSide.RIGHT) to ReviewInlay(line, ReviewInlays.textOf(thread), StackColors.QUEUED,
                decoration.onThread?.let { open -> { event -> open(thread, event) } })
        }
        val notes = decoration.notes.filter { !it.lost }.map { note ->
            note.new to ReviewInlay(note.to - 1, message("changes.note.waits") + "\n" + note.body, StackColors.CURRENT,
                decoration.onNote?.let { open -> { _ -> open(note) } })
        }
        val (new, old) = (threads + notes).partition { it.first }
        ReviewInlays.install(left, old.map { it.second }, layer)
        ReviewInlays.install(right, new.map { it.second }, layer)
        sides.zip(before).forEach { (editor, position) -> restore(editor, position) }
        decoration.onUnplacedCount(positions.unplaced.size)
    }

    /** The first line on screen, and how far over it the screen starts. */
    private fun position(editor: Editor): Pair<Int, Int> {
        val top = editor.scrollingModel.verticalScrollOffset
        val line = editor.xyToLogicalPosition(java.awt.Point(0, top)).line
        return line to top - editor.logicalPositionToXY(LogicalPosition(line, 0)).y
    }

    private fun restore(editor: Editor, position: Pair<Int, Int>) {
        val top = editor.logicalPositionToXY(LogicalPosition(position.first, 0)).y + position.second
        if (top == editor.scrollingModel.verticalScrollOffset) return
        editor.scrollingModel.disableAnimation()
        try { editor.scrollingModel.scrollVertically(top) } finally { editor.scrollingModel.enableAnimation() }
    }
}

/** Only requests explicitly marked by Upstack receive annotations. */
class ReviewDiffExtension : DiffExtension() {
    override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
        val review = request.getUserData(REVIEW) ?: return
        val sideBySide = viewer as? TwosideTextDiffViewer
        if (sideBySide == null) {
            review.onUnplacedCount(null)
            return
        }
        val marks = ReviewMarks(review, sideBySide.getEditor(Side.LEFT), sideBySide.getEditor(Side.RIGHT), viewer)
        review.onMarks(marks)
        marks.show()
    }

    internal companion object {
        val REVIEW: Key<ReviewDecoration> = Key.create("upstack.review.diff")
    }
}
