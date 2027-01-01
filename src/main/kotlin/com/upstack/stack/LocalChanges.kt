package com.upstack.stack

import com.upstack.gh.GhResult
import com.upstack.gh.GitCommands

/** The [files] that change from the commit [base] to the commit [head]. */
data class FileChanges(val base: String, val head: String, val files: List<ReviewFile>)

sealed interface LocalRead {
    data class Success(val changes: FileChanges) : LocalRead
    data class Failure(val message: String) : LocalRead
}

/** What a branch changes since it left the one below, read with git. */
object LocalChanges {
    suspend fun read(parent: String, branch: String, run: suspend (List<String>) -> GhResult): LocalRead {
        suspend fun commit(args: List<String>): Pair<String?, String> = run(args).let { it.stdout.trim().takeIf { id -> it.ok && ReviewDiff.isCommitId(id) } to it.errorText }
        val (base, noBase) = commit(GitCommands.mergeBase(parent, branch))
        val (head, noHead) = commit(GitCommands.commitOf(branch))
        if (base == null || head == null) return LocalRead.Failure(if (base == null) noBase else noHead)
        val names = run(GitCommands.changedFiles(base, head, lines = false))
        val lines = run(GitCommands.changedFiles(base, head, lines = true))
        if (!names.ok || !lines.ok) return LocalRead.Failure((if (names.ok) lines else names).errorText)
        val files = files(names.stdout, lines.stdout) ?: return LocalRead.Failure("git diff could not be read")
        return LocalRead.Success(FileChanges(base, head, files))
    }

    /** [names]: `git diff --name-status -z`. [lines]: `git diff --numstat -z`. Both put the two names of a file that moved. */
    internal fun files(names: String, lines: String): List<ReviewFile>? {
        val counts = HashMap<String, Pair<Int, Int>>()
        val rows = lines.split('\u0000').iterator()
        while (rows.hasNext()) {
            val row = rows.next().ifEmpty { null }?.split('\t', limit = 3) ?: continue
            if (row.size != 3) return null
            // One that moved has no name in its row: its two names come after.
            val path = row[2].ifEmpty { if (rows.hasNext()) rows.next(); if (rows.hasNext()) rows.next() else return null }
            counts[path] = (row[0].toIntOrNull() ?: 0) to (row[1].toIntOrNull() ?: 0)
        }
        val files = mutableListOf<ReviewFile>()
        val words = names.split('\u0000').iterator()
        while (words.hasNext()) {
            val status = words.next().ifEmpty { null } ?: continue
            if (!words.hasNext()) return null
            val path = words.next()
            fun file(old: String?, new: String?, status: String) = counts[new ?: old].let { ReviewFile(old, new, status, it?.first ?: 0, it?.second ?: 0) }
            files += when (status.first()) {
                'A' -> file(null, path, "added")
                'D' -> file(path, null, "removed")
                'R', 'C' -> file(path, if (words.hasNext()) words.next() else return null, if (status.first() == 'R') "renamed" else "copied")
                else -> file(path, path, "modified")
            }
        }
        return files
    }
}
