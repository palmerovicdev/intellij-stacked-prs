package com.upstack.stack

import java.time.Instant

/** What a line of a job's log is, from the markers the runner writes (`##[error]`, `##[group]`, `[command]`…). */
enum class LogKind { TEXT, GROUP, COMMAND, ERROR, WARNING, NOTICE }

/** One line of a step's log, without its timestamp, colours or marker. */
data class LogLine(val kind: LogKind, val text: String) {
    /** As GitHub shows it: an error, warning or notice says what it is. */
    val shown: String
        get() = when (kind) {
            LogKind.ERROR -> "Error: $text"
            LogKind.WARNING -> "Warning: $text"
            LogKind.NOTICE -> "Notice: $text"
            else -> text
        }
}

/**
 * The log of one step. [lines]: the last ones, at most [JobLogs.MAX_LINES]; [omitted]: how many
 * came before them. [errors]: every `##[error]` of the step, also of the lines left out.
 */
data class StepLog(val lines: List<LogLine>, val omitted: Int = 0, val errors: List<String> = emptyList()) {

    /** The number of the first line kept, counting the step's lines from 1 as GitHub does. */
    val firstNumber: Int get() = omitted + 1

    val text: String get() = lines.joinToString("\n") { it.shown }

    companion object {
        val EMPTY = StepLog(emptyList())
    }
}

/**
 * Splits the log of a job into its steps. GitHub no longer gives the log of each step (gh prints
 * every line as `UNKNOWN STEP`), so each step starts where the runner says one does, within the
 * seconds the step ran:
 * - the first step (*Set up job*) at the first line;
 * - a *Post …* step at `Post job cleanup.`;
 * - *Complete job* at `Evaluate and set job outputs` or `Cleaning up orphan processes`;
 * - any other step at its `##[group]Run …`.
 *
 * Steps share seconds (a failed step, its post steps and *Complete job* can all end in the same
 * one), so the times only bound where to look. A step whose start is not found gets no lines: they
 * stay with the step before, rather than taking those of another step.
 */
object JobLogs {

    const val MAX_LINES = 1000

    private val TIMESTAMP = Regex("""^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.\d+)?Z ?""")
    // The colours of the runner. `gh run view --log` prints their ESC as the two characters `^[`.
    private val ANSI = Regex("""(?:\u001B|\^\[)\[[0-9;?]*[A-Za-z]""")
    private const val BOM = "﻿"
    private const val END_GROUP = "##[endgroup]"

    /** A line of the log: the second it was written (null if it does not say) and its text. */
    private class Raw(val second: Long?, val text: String)

    /**
     * The log of each step of [steps], by [JobStep.number]: every step is in the map, the ones that
     * did not run with no lines. [output]: `gh run view --job JOB --log` (`JOB<TAB>STEP<TAB>line`) or
     * the job's log as GitHub serves it (one timestamped line each).
     */
    fun split(output: String, steps: List<JobStep>, max: Int = MAX_LINES): Map<Int, StepLog> {
        val lines = parse(output)
        val ran = steps.filter { it.ran }
        val starts = arrayOfNulls<Int>(ran.size)
        var from = -1
        ran.forEachIndexed { index, step ->
            val start = if (index == 0) 0.takeIf { lines.isNotEmpty() } else startOf(lines, from + 1, step, isPostOf(step, steps))
            if (start != null) {
                starts[index] = start
                from = start
            }
        }
        val split = steps.associateTo(LinkedHashMap()) { it.number to StepLog.EMPTY }
        var end = lines.size
        for (index in ran.indices.reversed()) {
            val start = starts[index] ?: continue
            split[ran[index].number] = logOf(lines.subList(start, end), max)
            end = start
        }
        return split
    }

    /** The first line from [from] where [step] starts, within the seconds it ran; null if there is none. */
    private fun startOf(lines: List<Raw>, from: Int, step: JobStep, post: Boolean): Int? {
        val starts = startsOf(step.name, post)
        val notBefore = step.startedAt?.epochSecond
        val notAfter = step.completedAt?.epochSecond
        for (index in from until lines.size) {
            val line = lines[index]
            val second = line.second
            // The lines go in time order: past the step's end, it did not start.
            if (second != null && notAfter != null && second > notAfter) return null
            if (!starts(line.text)) continue
            if (second != null && notBefore != null && second < notBefore) continue
            return index
        }
        return null
    }

    /**
     * The runner names the clean-up of an action `Post ` + the name of its step: a step of the
     * workflow can also be called `Post …` (`name: Post coverage comment`), and that one starts
     * with its `Run` line like any other.
     */
    private fun isPostOf(step: JobStep, steps: List<JobStep>): Boolean {
        if (!step.name.startsWith("Post ")) return false
        val main = step.name.removePrefix("Post ")
        return steps.takeWhile { it !== step }.any { it.name == main }
    }

    private fun startsOf(name: String, post: Boolean): (String) -> Boolean = when {
        post -> { text -> text == "Post job cleanup." }
        name == "Complete job" -> { text -> text.startsWith("Evaluate and set job outputs") || text.startsWith("Cleaning up orphan processes") }
        else -> { text -> text.startsWith("##[group]Run ") }
    }

    private fun parse(output: String): List<Raw> {
        var second: Long? = null
        return output.lineSequence().mapNotNull { raw ->
            val line = raw.removePrefix(BOM)
            // A line of the log as GitHub serves it starts with its time; one of gh, with its columns.
            val columns = !TIMESTAMP.containsMatchIn(line) && line.split('\t', limit = 3).size == 3
            var text = if (columns) line.split('\t', limit = 3)[2].removePrefix(BOM) else line
            TIMESTAMP.find(text)?.let { match ->
                second = runCatching { Instant.parse(match.groupValues[1] + "Z").epochSecond }.getOrNull() ?: second
                text = text.substring(match.range.last + 1)
            }
            text = text.removePrefix(BOM).replace(ANSI, "").trimEnd()
            when {
                text.startsWith(END_GROUP) -> null
                // The end of the output, or an empty line gh printed outside the log.
                !columns && line.isBlank() -> null
                else -> Raw(second, text)
            }
        }.toList()
    }

    private fun logOf(raw: List<Raw>, max: Int): StepLog {
        val all = raw.map { lineOf(it.text) }
        val kept = all.takeLast(max)
        return StepLog(kept, all.size - kept.size, all.filter { it.kind == LogKind.ERROR }.map { it.text })
    }

    private fun lineOf(text: String): LogLine {
        MARKERS.forEach { (marker, kind) -> if (text.startsWith(marker)) return LogLine(kind, text.removePrefix(marker)) }
        return LogLine(LogKind.TEXT, text)
    }

    private val MARKERS = listOf(
        "##[group]" to LogKind.GROUP,
        "##[error]" to LogKind.ERROR,
        "##[warning]" to LogKind.WARNING,
        "##[notice]" to LogKind.NOTICE,
        "##[command]" to LogKind.COMMAND,
        "[command]" to LogKind.COMMAND,
        "##[debug]" to LogKind.TEXT,
        "##[section]" to LogKind.TEXT,
    )
}
