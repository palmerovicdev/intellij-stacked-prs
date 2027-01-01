package com.upstack.stack

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import kotlin.math.abs

/** A comment on lines of a pull request that is not on GitHub yet: it waits for the review. */
data class LineNote(
    /** Among the ones of this project. */
    val id: Long,
    val path: String,
    /** Its lines are of the file with the pull request, and not of the one before it. */
    val new: Boolean,
    /** Both included, from 1. */
    val from: Int,
    val to: Int,
    /** What they say, to know them when the pull request has other commits. */
    val lines: List<String>,
    val body: String,
    /** The last commit of the pull request its lines were seen in. */
    val commit: String,
    /** Its lines are not there any more. */
    val lost: Boolean = false,
) {
    /** `Form.tsx:14`, or `Form.tsx:14-18`. */
    val place: String get() = path.substringAfterLast('/') + ":" + if (from == to) "$to" else "$from-$to"

    /**
     * Looks for its lines in [file], whose side it is on says [text] in [commit]: where they were or, when they moved,
     * the nearest ones that say the same.
     */
    fun follow(commit: String, file: ReviewFile, text: List<String>): LineNote {
        val was = from - 1
        val found = if (lines.isEmpty()) null else (0..text.size - lines.size)
            .filter { at -> lines.indices.all { text[at + it] == lines[it] } && file.takes(new, at + 1, at + lines.size) }
            .minByOrNull { abs(it - was) }
        return if (found == null) copy(lost = true) else copy(path = file.path, from = found + 1, to = found + lines.size, commit = commit, lost = false)
    }

    companion object {
        /** The lines of a side as GitHub counts them: what ends the last one does not start another. */
        fun lines(text: String): List<String> = text.lines().let { if (it.last().isEmpty()) it.dropLast(1) else it }

        /** What GitHub shows as a change to [lines], ready to be written over. */
        fun suggestion(lines: List<String>): String {
            // Longer than any fence in them.
            val fence = "`".repeat(maxOf(2, lines.maxOfOrNull { line -> line.trimStart().takeWhile { it == '`' }.length } ?: 0) + 1)
            return (listOf(fence + "suggestion") + lines + fence).joinToString("\n")
        }
    }
}

/** The comments on lines that wait to be sent with a review, by pull request. They survive closing the project. */
@Service(Service.Level.PROJECT)
@State(name = "UpstackReviewNotes", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ReviewNotes(private val project: Project) : PersistentStateComponent<ReviewNotes.Saved> {
    private val all = LinkedHashMap<String, List<LineNote>>()

    /** The comments that wait for the pull request [url], in the order they were written. */
    @Synchronized
    fun of(url: String): List<LineNote> = all[url].orEmpty()

    fun add(url: String, path: String, new: Boolean, from: Int, to: Int, lines: List<String>, body: String, commit: String) =
        change(url) { it + LineNote((all.values.flatten().maxOfOrNull(LineNote::id) ?: 0) + 1, path, new, from, to, lines, body, commit) }

    fun rewrite(url: String, id: Long, body: String) = change(url) { notes -> notes.map { if (it.id == id) it.copy(body = body) else it } }

    /** They are on GitHub now, or nobody wants them. */
    fun forget(url: String, ids: Collection<Long>) = change(url) { notes -> notes.filter { it.id !in ids } }

    /** Where [moved] are now. What they say is the newest: it may have been written over while their lines were read. */
    fun move(url: String, moved: List<LineNote>) = change(url) { notes ->
        notes.map { note -> moved.firstOrNull { it.id == note.id }?.copy(body = note.body) ?: note }
    }

    private fun change(url: String, change: (List<LineNote>) -> List<LineNote>) {
        synchronized(this) {
            val before = all[url].orEmpty()
            val after = change(before)
            if (after == before) return
            if (after.isEmpty()) all -= url else all[url] = after
        }
        project.messageBus.syncPublisher(TOPIC).notesChanged(url)
    }

    @Synchronized
    override fun getState(): Saved = Saved().apply {
        all.forEach { (url, list) -> list.forEach { notes += SavedNote.of(url, it) } }
    }

    @Synchronized
    override fun loadState(state: Saved) {
        all.clear()
        state.notes.groupBy { it.pullRequest }.forEach { (url, list) -> all[url] = list.map(SavedNote::note) }
    }

    fun interface Listener {
        /** The ones of the pull request [url] are others. */
        fun notesChanged(url: String)
    }

    class Saved {
        @get:XCollection(style = XCollection.Style.v2)
        var notes: MutableList<SavedNote> = ArrayList()
    }

    @Tag("note")
    class SavedNote {
        @get:Attribute var id: Long = 0
        @get:Attribute var pullRequest: String = ""
        @get:Attribute var path: String = ""
        @get:Attribute var new: Boolean = true
        @get:Attribute var from: Int = 1
        @get:Attribute var to: Int = 1
        @get:Attribute var commit: String = ""
        @get:Attribute var lost: Boolean = false
        @get:Attribute var body: String = ""
        @get:XCollection(style = XCollection.Style.v2, elementName = "line", valueAttributeName = "text")
        var lines: MutableList<String> = ArrayList()

        internal fun note() = LineNote(id, path, new, from, to, lines.toList(), body, commit, lost)

        internal companion object {
            fun of(url: String, note: LineNote) = SavedNote().apply {
                id = note.id; pullRequest = url; path = note.path; new = note.new; from = note.from; to = note.to
                commit = note.commit; lost = note.lost; body = note.body; lines = note.lines.toMutableList()
            }
        }
    }

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<Listener> = Topic.create("Upstack comments that wait", Listener::class.java)

        fun getInstance(project: Project): ReviewNotes = project.service()

        /** [run], on the thread that changed them, each time the ones of [url] are others. */
        internal fun listen(project: Project, url: String, owner: Disposable, run: () -> Unit) =
            project.messageBus.connect(owner).subscribe(TOPIC, Listener { if (it == url) run() })
    }
}

/** How looking for the lines of the comments that wait ended. */
sealed interface NotesRead {
    /** [head]: the last commit of the pull request. The ones whose lines are gone say so. */
    data class Success(val head: String, val notes: List<LineNote>) : NotesRead
    data class Failure(val message: String) : NotesRead
}

/** Finds the lines of the comments that wait in the commits the pull request has now. */
object ReviewNotesReader {
    /** In what was read, asking [contents] only for the files with comments of other commits. */
    suspend fun follow(snapshot: ReviewSnapshot, notes: List<LineNote>, contents: suspend (List<ReviewBlob>) -> Map<ReviewBlob, ReviewFileRead>): NotesRead {
        val head = snapshot.revisions.head
        // Of each one that has to be looked for, its file and the side it is on, if it is still there.
        val sides = notes.filter { it.commit != head || it.lost }.associateWith { note ->
            val file = snapshot.files.firstOrNull { it.path == note.path } ?: snapshot.files.firstOrNull { it.oldPath == note.path }
            val path = if (note.new) file?.newPath else file?.oldPath
            if (file == null || path == null) null else file to ReviewBlob(path, if (note.new) head else snapshot.mergeBase)
        }
        val blobs = sides.values.mapNotNull { it?.second }.distinct()
        val texts = if (blobs.isEmpty()) emptyMap() else contents(blobs).mapValues { (_, read) ->
            when (read) {
                is ReviewFileRead.Failure -> return NotesRead.Failure(read.message)
                is ReviewFileRead.Text -> LineNote.lines(read.content)
            }
        }
        return NotesRead.Success(head, notes.map { note ->
            if (note !in sides) return@map note
            val (file, blob) = sides.getValue(note) ?: return@map note.copy(lost = true)
            note.follow(head, file, texts.getValue(blob))
        })
    }
}
