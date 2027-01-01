package com.upstack.stack

import java.nio.file.Files
import java.nio.file.Path

/** Los ficheros locales de gh-stack 0.1 y el catalogo compartido desde 0.2. */
internal object StackFiles {
    fun gitDir(root: Path): Path? {
        val dotGit = root.resolve(".git")
        return when {
            Files.isDirectory(dotGit) -> dotGit
            Files.isRegularFile(dotGit) -> runCatching {
                Files.readString(dotGit).lineSequence().firstOrNull { it.startsWith("gitdir:") }
                    ?.removePrefix("gitdir:")?.trim()?.let { root.resolve(it).normalize() }
            }.getOrNull()
            else -> null
        }
    }

    fun stateFile(root: Path, name: String): Path? {
        val dir = gitDir(root) ?: return null
        val shared = commonDir(dir).resolve(name)
        return if (Files.exists(shared)) shared else dir.resolve(name)
    }

    /** The branches that are checked out in the other worktrees of [root], also the one a rebase of theirs moves. */
    fun checkedOutElsewhere(root: Path): Set<String> {
        val own = gitDir(root) ?: return emptySet()
        val common = commonDir(own)
        val linked = common.resolve("worktrees").toFile().listFiles().orEmpty().map { it.toPath() }
        // Not `linked + common`: a Path is a list of its parts, and those are what would be added.
        return linked.plusElement(common).filterNot { isSame(it, own) }
            .flatMap { listOf(it.resolve("HEAD"), it.resolve("rebase-merge/head-name"), it.resolve("rebase-apply/head-name")) }
            .mapNotNullTo(HashSet()) { file ->
                // `ref: refs/heads/feat/a`, or without `ref:` in the ones of a rebase. A detached HEAD is a commit.
                runCatching { Files.readString(file) }.getOrNull()?.trim()?.removePrefix("ref:")?.trim()
                    ?.takeIf { it.startsWith(HEADS) }?.removePrefix(HEADS)
            }
    }

    private fun isSame(one: Path, other: Path): Boolean = runCatching { Files.isSameFile(one, other) }.getOrDefault(false)

    private fun commonDir(dir: Path): Path = runCatching {
        dir.resolve("commondir").takeIf(Files::isRegularFile)
            ?.let { dir.resolve(Files.readString(it).trim()).normalize() }
    }.getOrNull() ?: dir

    private const val HEADS = "refs/heads/"
}
