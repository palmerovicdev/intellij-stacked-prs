package com.upstack.stack

import java.time.Duration
import java.time.Instant

/** The pull request the conversations belong to, as the copied text names it. Unknown parts are left out. */
data class ReviewSubject(val number: Int, val title: String?, val head: String?, val base: String?, val url: String?)

enum class HunkKind { CONTEXT, ADDED, REMOVED }

/** A line of a diff hunk: [oldLine] on the base side, [newLine] on the head side; [commented] when the conversation is on it. */
data class HunkLine(val kind: HunkKind, val oldLine: Int?, val newLine: Int?, val text: String, val commented: Boolean = false) {
    val prefix: Char get() = when (kind) { HunkKind.ADDED -> '+'; HunkKind.REMOVED -> '-'; HunkKind.CONTEXT -> ' ' }
}

/**
 * What the review comments window copies: first the pull request, then each conversation with its
 * file and lines, the code it is on and every comment. Markdown, to paste into an assistant that has
 * not seen the pull request.
 */
object ReviewReport {

    /** Lines of code shown before the commented ones, as GitHub does. */
    const val CONTEXT = 3

    private const val DELETED_AUTHOR = "ghost"
    private val HEADER = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")
    // `suggestion:-0+0` is the older form, with the range it replaces.
    private val SUGGESTION = Regex("""(`{3,})suggestion(?::[-+0-9]*)?""")

    fun conversations(subject: ReviewSubject, threads: List<ReviewThread>, now: Instant): String {
        val head = buildList {
            add(buildString {
                append("Review comments on #").append(subject.number)
                subject.title?.takeIf { it.isNotBlank() }?.let { append(" \"").append(it).append('"') }
                if (subject.head != null && subject.base != null) append(" (").append(subject.head).append(" → ").append(subject.base).append(')')
            })
            subject.url?.let(::add)
        }.joinToString("\n")
        return (listOf(head) + threads.map { conversation(it, now) }).joinToString("\n\n")
    }

    /** One comment of [thread], with the file and lines it talks about. */
    fun comment(thread: ReviewThread, comment: ReviewComment, now: Instant): String = listOf(
        location(thread),
        authorLine(comment, now),
        clean(comment.body),
        comment.url,
    ).joinToString("\n")

    /** The lines of [thread] as `88-92` or `140`, the current ones when GitHub still places it; null for a comment on the whole file. */
    fun lines(thread: ReviewThread): String? {
        val placed = thread.line != null
        val end = thread.line ?: thread.originalLine ?: return null
        val start = if (placed) thread.startLine else thread.originalStartLine
        return if (start == null || start == end) "$end" else "$start-$end"
    }

    /**
     * The code of [thread]: the commented lines and the [context] lines before them, out of the first
     * comment's hunk. The hunk is the code as it was when commented, so it is matched by the original lines.
     */
    fun excerpt(thread: ReviewThread, context: Int = CONTEXT): List<HunkLine> {
        val lines = parseHunk(thread.comments.firstOrNull()?.diffHunk ?: return emptyList())
        val end = thread.originalLine ?: thread.line ?: return lines.takeLast(context + 1)
        val start = (if (thread.originalLine != null) thread.originalStartLine else thread.startLine) ?: end
        val marked = lines.map { line ->
            val number = if (thread.side == ReviewSide.LEFT) line.oldLine.takeIf { line.kind != HunkKind.ADDED }
            else line.newLine.takeIf { line.kind != HunkKind.REMOVED }
            line.copy(commented = number != null && number in start..end)
        }
        val first = marked.indexOfFirst { it.commented }
        if (first < 0) return lines.takeLast(context + 1)
        return marked.subList(maxOf(0, first - context), marked.indexOfLast { it.commented } + 1)
    }

    /** "3 days ago"; null when it is not known. */
    fun ago(time: Instant?, now: Instant): String? {
        time ?: return null
        val elapsed = Duration.between(time, now)
        val minutes = elapsed.toMinutes()
        val days = elapsed.toDays()
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> plural(minutes, "minute")
            elapsed.toHours() < 24 -> plural(elapsed.toHours(), "hour")
            days < 30 -> plural(days, "day")
            days < 365 -> plural(days / 30, "month")
            else -> plural(days / 365, "year")
        }
    }

    fun parseHunk(hunk: String): List<HunkLine> {
        val rows = hunk.lines()
        val header = HEADER.find(rows.firstOrNull() ?: return emptyList()) ?: return emptyList()
        var old = header.groupValues[1].toInt()
        var new = header.groupValues[2].toInt()
        return rows.drop(1).mapNotNull { row ->
            when (row.firstOrNull()) {
                '+' -> HunkLine(HunkKind.ADDED, null, new++, row.substring(1))
                '-' -> HunkLine(HunkKind.REMOVED, old++, null, row.substring(1))
                '\\' -> null
                else -> HunkLine(HunkKind.CONTEXT, old++, new++, row.drop(1))
            }
        }
    }

    /** A piece of a comment: its text, or a suggested change (GitHub's ```` ```suggestion ```` block, the lines that replace the commented ones). */
    sealed interface BodyPart {
        data class Text(val text: String) : BodyPart
        data class Suggestion(val lines: List<String>) : BodyPart
    }

    /** [body] split into its text and its suggested changes, in order. Other code blocks stay in the text. */
    fun parts(body: String): List<BodyPart> {
        val parts = mutableListOf<BodyPart>()
        val text = mutableListOf<String>()
        fun flush() {
            val joined = text.dropWhile { it.isBlank() }.joinToString("\n").trimEnd()
            if (joined.isNotEmpty()) parts += BodyPart.Text(joined)
            text.clear()
        }
        val rows = clean(body).lines()
        var index = 0
        while (index < rows.size) {
            val open = SUGGESTION.matchEntire(rows[index].trim())
            if (open == null) {
                text += rows[index++]
                continue
            }
            flush()
            val fence = open.groupValues[1].length
            val lines = mutableListOf<String>()
            index++
            while (index < rows.size && !closes(rows[index], fence)) lines += rows[index++]
            index++
            parts += BodyPart.Suggestion(lines)
        }
        flush()
        return parts
    }

    fun state(thread: ReviewThread): String =
        listOfNotNull(if (thread.resolved) "resolved" else "unresolved", "outdated".takeIf { thread.outdated }).joinToString(", ")

    private fun conversation(thread: ReviewThread, now: Instant): String = buildList {
        add("### ${location(thread)} (${state(thread)})")
        val code = excerpt(thread)
        if (code.isNotEmpty()) {
            val texts = code.map { "${it.prefix}${it.text}" }
            val fence = fenceFor(texts)
            add("")
            add("${fence}diff")
            addAll(texts)
            add(fence)
        }
        thread.comments.forEach { comment ->
            add("")
            add(authorLine(comment, now))
            add(clean(comment.body))
        }
        thread.comments.firstOrNull()?.url?.let {
            add("")
            add(it)
        }
    }.joinToString("\n")

    /** GitHub keeps the line breaks as typed: on Windows, `\r\n`. */
    private fun clean(body: String): String = body.replace("\r\n", "\n").trimEnd()

    private fun closes(row: String, fence: Int): Boolean = row.trim().let { it.length >= fence && it.all { char -> char == '`' } }

    private fun location(thread: ReviewThread): String = thread.path + (lines(thread)?.let { ":$it" } ?: "")

    private fun authorLine(comment: ReviewComment, now: Instant): String =
        "**@${comment.author ?: DELETED_AUTHOR}**" + (ago(comment.createdAt, now)?.let { " ($it)" } ?: "") + ":"

    /** Three backticks, or one more than the longest run inside [texts], so the block cannot be closed early. */
    private fun fenceFor(texts: List<String>): String {
        val longest = texts.maxOfOrNull { text -> Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0 } ?: 0
        return "`".repeat(maxOf(3, longest + 1))
    }

    private fun plural(count: Long, unit: String) = "$count $unit${if (count == 1L) "" else "s"} ago"
}
