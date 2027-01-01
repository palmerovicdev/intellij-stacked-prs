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
    internal var limitMs = LIMIT_MS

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

    /** Something was written: a read that started before may not have it, so nobody else joins it. */
    fun written() = synchronized(flights) { epoch++; Unit }

    private suspend fun run(workDir: Path, args: List<String>): Result<GhResult> = turns.withPermit {
        try {
            // Counted from its turn: waiting for the others is not its fault.
            Result.success(withTimeoutOrNull(limitMs) { GhCli.run(workDir, args) }
                ?: GhResult(args, -1, "", message("gh.read.timeout", (limitMs / 1000).toString())))
        } catch (e: GhNotFoundException) {
            Result.failure(e)
        }
    }

    companion object {
        const val MOST = 4
        private const val LIMIT_MS = 60_000L

        fun getInstance(project: Project): GhReads = project.service()
    }
}
