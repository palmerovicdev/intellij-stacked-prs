package com.upstack.stack

/**
 * A check of a Markdown, `- [ ] one`, as it was read: enough to find it again in a text that somebody may have changed.
 * [line]: its whole line, as if it was not ticked. [nth]: which one it is of the [same] lines that are equal.
 */
data class Task(val checked: Boolean, private val line: String, private val nth: Int, private val same: Int) {
    /** What it says, in one line. */
    val text: String get() = line.substringAfter("[ ] ").replace(Regex("!?\\[([^]]*)]\\([^)]*\\)"), "$1").replace(Regex("[*`]"), "").trim()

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

    internal fun find(body: String): List<Found> = ReviewMarkdown.checks(body).map { at ->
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

/** What is done with a check besides ticking it. What is under it goes with it. */
sealed interface TaskChange {
    /** Another one under it, that says this. */
    data class Add(val text: String) : TaskChange
    data object Up : TaskChange
    data object Down : TaskChange
    data object Remove : TaskChange

    /** It says this now. */
    data class Say(val text: String) : TaskChange
}

/** Adds, moves and takes out checks of a text, and leaves the rest as it is. */
object TaskEdits {
    /** An item of a list: what goes before its mark or its text. */
    private val ITEM = Regex("^[ \\t>]*(?:[-*+]|[0-9]{1,9}[.)])[ \\t]")

    private class Lines(private val body: String) {
        val all: List<IntRange> = buildList {
            var at = 0
            while (at < body.length) {
                val end = body.indexOf('\n', at).let { if (it < 0) body.length else it + 1 }
                add(at until end)
                at = end
            }
        }

        fun text(line: Int): String = body.substring(all[line])
        fun from(line: Int): Int = if (line < all.size) all[line].first else body.length
        private fun indent(line: Int): Int = text(line).indexOfFirst { it !in " \t>" }.coerceAtLeast(0)

        /** The line after the ones that are of the item that starts at [first]: the ones that go further in. */
        fun end(first: Int): Int {
            var end = first + 1
            for (at in first + 1 until all.size) {
                if (text(at).all { it in "> \t\r\n" }) continue
                if (indent(at) <= indent(first)) break
                end = at + 1
            }
            return end
        }

        /** The item of the same list right before the one at [first], or after it. */
        fun beside(first: Int, up: Boolean): Int? {
            fun isItem(at: Int) = ITEM.containsMatchIn(text(at)) && indent(at) == indent(first)
            return if (up) (first - 1 downTo 0).firstOrNull { isItem(it) && end(it) == first } else end(first).takeIf { it < all.size && isItem(it) }
        }
    }

    private fun say(text: String) = text.trim().split(Regex("\\s+")).joinToString(" ")
    private fun newlineOf(body: String) = if ("\r\n" in body) "\r\n" else "\n"

    /** [body], the text there is now, with [change] in [task]. null: it is not there any more, or there is nothing to change places with. */
    fun change(body: String, task: Task, change: TaskChange): String? {
        val one = task.among(Tasks.find(body)) ?: return null
        val lines = Lines(body)
        val first = lines.all.indexOfLast { it.first <= one.at }
        val end = lines.end(first)
        val (start, stop) = lines.from(first) to lines.from(end)
        val newline = newlineOf(body)
        return when (change) {
            TaskChange.Remove -> body.removeRange(start, stop)
            is TaskChange.Say -> body.substring(0, one.at + 2) + say(change.text).let { " $it" } + body.substring(start + lines.text(first).trimEnd('\r', '\n').length)
            is TaskChange.Add -> {
                val line = body.substring(start, one.at) + " ] " + say(change.text)
                body.substring(0, stop) + (if (body.substring(0, stop).endsWith('\n')) line + newline else newline + line) + body.substring(stop)
            }
            TaskChange.Up, TaskChange.Down -> {
                val other = lines.beside(first, up = change == TaskChange.Up) ?: return null
                // The two of them, the one that is above first.
                val (a, b, c) = if (other < first) Triple(lines.from(other), start, stop) else Triple(start, stop, lines.from(lines.end(other)))
                val (above, below) = body.substring(a, b) to body.substring(b, c)
                // The last line of the text has no end, and goes on without it.
                body.substring(0, a) + (if (below.endsWith('\n')) below + above else below + newline + above.trimEnd('\r', '\n')) + body.substring(c)
            }
        }
    }

    /** [body] with a check that says [text] after the last one, or at the end. */
    fun append(body: String, text: String): String {
        Tasks.of(body).lastOrNull()?.let { last -> change(body, last, TaskChange.Add(text))?.let { return it } }
        val rest = body.trimEnd()
        return rest + (if (rest.isEmpty()) "" else newlineOf(body).repeat(2)) + "- [ ] " + say(text)
    }
}
