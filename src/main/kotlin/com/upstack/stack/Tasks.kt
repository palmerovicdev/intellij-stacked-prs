package com.upstack.stack

/**
 * A check of a Markdown, `- [ ] one`, as it was read: enough to find it again in a text that somebody may have changed.
 * [line]: its whole line, as if it was not ticked. [nth]: which one it is of the [same] lines that are equal.
 */
data class Task(val checked: Boolean, private val line: String, private val nth: Int, private val same: Int) {
    internal fun among(found: List<Tasks.Found>): Tasks.Found? = found.filter { it.line == line }.takeIf { it.size == same }?.get(nth)
}

/** What came of ticking a check in the text there is now. */
sealed interface Ticked {
    /** The whole text, with that mark changed and nothing else. */
    data class Text(val text: String) : Ticked

    /** Somebody did it before. */
    data object Already : Ticked

    /** Its line is not there any more, or it cannot be told which one it is. */
    data object Lost : Ticked
}

/** The checks of a text, and how one of them changes without touching anything else. */
object Tasks {
    /** [at]: where its mark is, between the brackets. */
    internal class Found(val at: Int, val checked: Boolean, val line: String)

    private fun find(body: String): List<Found> = ReviewMarkdown.checks(body).map { at ->
        val start = body.lastIndexOf('\n', at) + 1
        val end = body.indexOf('\n', at).let { if (it < 0) body.length else it }
        Found(at, body[at] != ' ', body.substring(start, at) + " " + body.substring(at + 1, end).trimEnd())
    }

    /** The checks of [body] that are seen as such, in order. Not what looks like one in some code. */
    fun of(body: String): List<Task> {
        val found = find(body)
        return found.mapIndexed { at, it ->
            Task(it.checked, it.line, found.take(at).count { other -> other.line == it.line }, found.count { other -> other.line == it.line })
        }
    }

    /** Ticks [task] in [body], the text there is now, or unticks it. Only its mark changes. */
    fun tick(body: String, task: Task, checked: Boolean): Ticked {
        // One more or one less of the same: it is not known which one this was.
        val found = task.among(find(body)) ?: return Ticked.Lost
        if (found.checked == checked) return Ticked.Already
        return Ticked.Text(body.replaceRange(found.at, found.at + 1, if (checked) "x" else " "))
    }
}
