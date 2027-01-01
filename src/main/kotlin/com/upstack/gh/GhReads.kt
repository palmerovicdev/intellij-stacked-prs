package com.upstack.gh

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.UpstackBundle.message
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * What the screens read from GitHub: at most [MOST] `gh` at once, and two screens that ask for the same at the same time
 * share one. What is written does not go through here: it keeps its own order in StackService.
 */
@Service(Service.Level.PROJECT)
internal class GhReads(scope: CoroutineScope) {
    private data class Key(val workDir: Path, val args: List<String>, val epoch: Int)
    private class Flight(val answer: Deferred<Result<GhResult>>, var waiting: Int = 0)

    // One that fails does not stop the others.
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job) + Dispatchers.IO)
    private val turns = Semaphore(MOST)
    private val flights = HashMap<Key, Flight>()
    private var epoch = 0
    /** How many writes there have been: what was read with another number may be from before one of them. */
    val writes: Int get() = synchronized(flights) { epoch }
    internal var limitMs = LIMIT_MS
    private val kept = HashMap<List<String>, Pair<GhResult, Long>>()
    internal var keptMs = KEPT_MS

    /**
     * The answer of `gh args`. When nobody waits for it any more, it is stopped.
     *
     * @throws GhNotFoundException if there is no `gh`.
     */
    suspend fun read(workDir: Path, args: List<String>): GhResult {
        val (key, flight) = synchronized(flights) {
            val key = Key(workDir, args, epoch)
            key to flights.getOrPut(key) { Flight(scope.async(start = CoroutineStart.LAZY) { run(workDir, args) }) }.also { it.waiting++ }
        }
        try {
            return flight.answer.await().getOrThrow()
        } finally {
            synchronized(flights) {
                flight.waiting--
                if (flight.waiting == 0 || flight.answer.isCompleted) {
                    if (flights[key] === flight) flights.remove(key)
                    flight.answer.cancel(null)
                }
            }
        }
    }

    /** As [read], for what hardly changes (the labels, people and milestones of a repository): an answer serves for a while, until something of it is written ([forgetKept]). */
    suspend fun readKept(workDir: Path, args: List<String>): GhResult {
        synchronized(kept) { kept[args]?.takeIf { System.nanoTime() - it.second < TimeUnit.MILLISECONDS.toNanos(keptMs) } }?.let { return it.first }
        return read(workDir, args).also { if (it.ok) synchronized(kept) { kept[args] = it to System.nanoTime() } }
    }

    /** The labels or the milestones of a repository were changed from here. */
    fun forgetKept() = synchronized(kept) { kept.clear() }

    /** Something was written: a read that started before may not have it, so nobody else joins it. */
    fun written() = synchronized(flights) { epoch++; Unit }

    /**
     * As [read], but on its own: it neither waits for its turn nor shares the answer of another. For what reads the repository
     * here, which changes without a write of the plugin.
     */
    suspend fun readAlone(workDir: Path, args: List<String>): GhResult = withTimeoutOrNull(limitMs) { GhCli.run(workDir, args) }
        ?: GhResult(args, -1, "", message("gh.read.timeout", (limitMs / 1000).toString()))

    private suspend fun run(workDir: Path, args: List<String>): Result<GhResult> = turns.withPermit {
        try {
            // Counted from its turn: waiting for the others is not its fault.
            Result.success(readAlone(workDir, args))
        } catch (e: GhNotFoundException) {
            Result.failure(e)
        }
    }

    companion object {
        const val MOST = 4
        private const val LIMIT_MS = 60_000L
        private const val KEPT_MS = 300_000L

        fun getInstance(project: Project): GhReads = project.service()
    }
}
