package com.upstack.gh

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit

/**
 * The last answers of some reads, on disk, to show something at once when a project opens, while GitHub is asked again.
 * They are kept by the whole command: one that asks for other fields does not find an old answer.
 */
@Service(Service.Level.APP)
internal class GhAnswers {
    /** Only a test changes it. */
    internal var folder: Path = PathManager.getSystemDir().resolve("upstack").resolve("answers")

    /** What `gh args` answered the last time, or null. */
    fun last(args: List<String>): GhResult? =
        runCatching { GhResult(args, 0, Files.readString(file(args)), "") }.getOrNull()

    /** Without the disk there is nothing to show the next time, and nothing else fails. */
    fun keep(results: List<GhResult>) {
        runCatching {
            Files.createDirectories(folder)
            for (result in results) {
                if (!result.ok || result.stdout.length > MOST_LENGTH) continue
                // Whole or not at all: two IDEs may share the folder.
                val part = Files.createTempFile(folder, "answer", ".part")
                Files.writeString(part, result.stdout)
                Files.move(part, file(result.args), StandardCopyOption.REPLACE_EXISTING)
            }
            forgetOld()
        }
    }

    /** How much there is, in bytes. */
    fun size(): Long = runCatching { Files.list(folder).use { files -> files.mapToLong { Files.size(it) }.sum() } }.getOrDefault(0)

    /** Deletes all of them. false: some could not be. */
    fun forgetAll(): Boolean = runCatching {
        if (Files.isDirectory(folder)) Files.list(folder).use { files -> files.toList() }.forEach(Files::deleteIfExists)
    }.isSuccess

    private fun forgetOld() {
        val limit = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(DAYS)
        Files.list(folder).use { files ->
            files.filter { Files.getLastModifiedTime(it).toMillis() < limit }.forEach(Files::deleteIfExists)
        }
    }

    private fun file(args: List<String>): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(args.joinToString("\u0000").toByteArray())
        return folder.resolve(HexFormat.of().formatHex(hash) + ".json")
    }

    companion object {
        private const val DAYS = 30L
        private const val MOST_LENGTH = 2_000_000

        fun getInstance(): GhAnswers = service()
    }
}
