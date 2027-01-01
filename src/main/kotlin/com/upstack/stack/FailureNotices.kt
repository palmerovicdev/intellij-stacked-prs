package com.upstack.stack

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.Environment
import com.upstack.gh.GhExit
import com.upstack.gh.GhResult
import com.upstack.gh.Tool
import git4idea.repo.GitRepository

/** Por que no salio una escritura, y lo que la arregla. */
internal class FailureNotices(private val project: Project, private val service: StackService) {
    private val rebases get() = service.rebases
    private val windows get() = StackWindows.getInstance(project)

    suspend fun report(operation: Operation, result: GhResult, repository: GitRepository?) {
        val showLog = Notifier.action(message("notification.show.log")) { windows.showLog() }
        val stop = repository?.let { rebases.stoppedAt(it) }
        // Solo de gh: un `git branch` que falla al recuperar una rama tambien la nombra.
        val missing = if (operation.calls.any { it.tool == Tool.GH }) missingIn(result, repository) else emptyList()
        when {
            (result.exitCode == GhExit.CONFLICT || result.exitCode == GhExit.REBASE_ACTIVE) && stop != null ->
                Notifier.warning(
                    project, message("conflict.title"),
                    stop.otherWorktree?.let { message("conflict.rebase.worktree", it) }
                        ?: stop.branch?.let { message("conflict.rebase.layer", it) } ?: message("conflict.rebase"),
                    Notifier.action(message("action.resolve.conflicts")) { rebases.resolveConflicts() },
                    Notifier.action(message("action.rebase.continue")) { rebases.resume() },
                    Notifier.action(message("action.rebase.abort")) { rebases.abort() },
                    showLog,
                )
            result.exitCode == GhExit.CONFLICT ->
                Notifier.warning(
                    project, message("conflict.title"), message("conflict.sync"),
                    Notifier.action(message("action.rebase.stack")) { rebases.start() },
                    showLog,
                )
            result.exitCode == GhExit.LOCK_FAILED ->
                Notifier.warning(project, operation.title, message("error.locked"), showLog)
            result.exitCode == GhExit.STACKS_UNAVAILABLE ->
                Notifier.error(project, operation.title, message("error.unavailable"), showLog)
            result.exitCode == GhExit.MODIFY_RECOVERY ->
                Notifier.error(project, operation.title, message("error.modify"), showLog)
            // Sin sesion, lo que arregla el fallo es entrar, no leer el error de gh.
            result.needsLogin -> Environment.loginHost(repository?.let(service::githubOf)).let { host ->
                Notifier.error(
                    project, message("operation.failed", operation.title), message("error.signed.out", host),
                    Notifier.action(message("action.log.in")) { windows.logIn(host) },
                    showLog,
                )
            }
            // gh-stack no salta una capa sin rama: falla al buscarla, con un error de git que no lo dice.
            missing.isNotEmpty() ->
                Notifier.error(
                    project, message("operation.failed", operation.title),
                    message("error.missing.branch", missing.joinToString(", ") { it.branch }),
                    Notifier.action(message(if (missing.size == 1) "action.restore.branch" else "action.restore.branches")) {
                        service.restoreBranches(missing, repository)
                    },
                    showLog,
                )
            else ->
                Notifier.error(project, message("operation.failed", operation.title), Notifier.html(result.errorText), showLog)
        }
    }

    /** Las capas sin rama del estado en pantalla que nombra el error de [result]. */
    private fun missingIn(result: GhResult, repository: GitRepository?): List<MissingBranch> {
        val state = service.state.value as? StackState.Loaded ?: return emptyList()
        if (repository == null || state.repo.root != repository.root || state.missing.isEmpty()) return emptyList()
        // git las nombra entre comillas, sueltas o como `refs/heads/rama`.
        val words = result.errorText.split(ERROR_SEPARATORS).flatMapTo(HashSet()) { listOf(it, it.removePrefix(HEADS)) }
        return state.missing.filter { it.branch in words }
    }

    private companion object {
        const val HEADS = "refs/heads/"
        val ERROR_SEPARATORS = Regex("""[\s'"`:]+""")
    }
}
