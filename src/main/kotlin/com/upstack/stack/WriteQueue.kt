package com.upstack.stack

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.gh.GhExit
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.gh.RepositoryCommands
import com.upstack.gh.Tool
import com.upstack.settings.UpstackProjectSettings
import git4idea.repo.GitRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.nio.file.Path

/** Las escrituras, de una en una: con progreso, registro en la pestana Log y refresco del IDE al terminar. */
internal class WriteQueue(private val project: Project, private val cs: CoroutineScope, private val service: StackService) {
    private val lock = Mutex()
    private val failures = FailureNotices(project, service)
    private val _running = MutableStateFlow<String?>(null)
    val running: StateFlow<String?> = _running.asStateFlow()

    fun execute(operation: Operation): Job = cs.launch {
        // El argumento, escrito: sin el, lo que se compila contra 2026.3 no existe en 2026.2
        // (BinaryCompatibilityTest). Igual en cada `Job.cancel(null)`.
        if (operation.waits) lock.lock(null)
        else if (!lock.tryLock(null)) {
            Notifier.warning(project, operation.title, message("operation.busy", _running.value.orEmpty()))
            return@launch
        }
        val repository = operation.repository ?: service.repository()
        var stoppedOnConflicts = false
        try {
            _running.value = operation.title
            val workDir = operation.workDir ?: repository?.root?.toNioPath() ?: return@launch
            var last: GhResult? = null
            var leftBehind = false
            // Lo mismo que hace el IDE antes de un checkout o un rebase: git ve lo que hay en disco.
            if (operation.local) withContext(Dispatchers.EDT) { FileDocumentManager.getInstance().saveAllDocuments() }
            val failure = withBackgroundProgress(project, operation.title, cancellable = true) {
                var completed = 0
                try {
                    val calls = ArrayDeque(operation.calls)
                    while (true) {
                        val call = calls.removeFirstOrNull() ?: break
                        val result = run(repository, workDir, call)
                        // What is read from now on has this; a read that had started may not.
                        GhReads.getInstance(project).run {
                            written()
                            if (RepositoryCommands.changesProperties(call.args)) {
                                forgetKept()
                                IssueMemory.getInstance(project).forgetChoices()
                            }
                        }
                        if (!result.ok) return@withBackgroundProgress result
                        last = result
                        leftBehind = leftBehind || result.leftStackBehind
                        if (++completed == operation.calls.size) operation.then?.invoke(result)?.let(calls::addAll)
                    }
                    null
                } finally {
                    val undo = operation.cleanup(completed)
                    if (undo.isNotEmpty()) withContext(NonCancellable) { undo.forEach { run(repository, workDir, it) } }
                }
            }
            if (leftBehind) {
                Notifier.warning(
                    project, message("op.submit.kept"), message("op.submit.kept.text"),
                    Notifier.action(message("notification.show.log")) { StackWindows.getInstance(project).showLog() },
                )
            }
            if (failure == null) {
                if (repository != null && operation.calls.any { it.tool == Tool.GH && GhCommands.pushesStack(it.args) }) {
                    service.rebases.pushed(repository.root)
                }
                if (!leftBehind) operation.successMessage?.let { Notifier.info(project, it) }
                operation.onSuccess?.invoke()
                last?.let { operation.onOutput?.invoke(it) }
            } else {
                stoppedOnConflicts = failure.exitCode == GhExit.CONFLICT && repository != null && service.rebases.inProgress(repository)
                if (operation.onFailure?.invoke(failure) != true) failures.report(operation, failure, repository)
            }
        } catch (e: GhNotFoundException) {
            if (e.tool == Tool.GH) service.ghMissing()
            Notifier.error(project, operation.title, message(if (e.tool == Tool.GH) "state.gh.missing" else "state.git.missing"))
        } finally {
            // Lo que se conto antes ya no vale: hasta el repaso que pide syncIde, no se sabe.
            if (operation.local) {
                service.rebases.forgetConflicts()
                withContext(NonCancellable) { repository?.let(::syncIde) }
            }
            _running.value = null
            lock.unlock(null)
            service.requestRefresh()
        }
        // Despues de syncIde: el dialogo espera al repaso de cambios que ve los conflictos nuevos.
        if (stoppedOnConflicts && repository?.let { service.rebases.stoppedAt(it)?.otherWorktree } == null) {
            withContext(Dispatchers.EDT) { service.rebases.resolveConflicts(opened = true) }
        }
    }

    private suspend fun run(repository: GitRepository?, workDir: Path, call: GhCall): GhResult {
        if (call.tool != Tool.GH) return GhCli.run(workDir, call.args, service.log, call.tool)
        val remote = if (call.acceptsRemote && repository != null) service.preferredRemote(repository) else null
        val result = GhCli.run(workDir, call.args + remoteArgs(remote), service.log)
        if (remote != null || repository == null || !call.acceptsRemote || !result.isRemoteAmbiguous) return result

        // Varios remotos y ninguno por defecto: gh-stack solo lo resuelve en una terminal
        // interactiva. Se pregunta aqui, se recuerda y se repite el comando.
        val chosen = withContext(Dispatchers.EDT) { StackWindows.getInstance(project).chooseRemote(repository) } ?: return result
        UpstackProjectSettings.getInstance(project).remote = chosen
        return GhCli.run(workDir, call.args + remoteArgs(chosen), service.log)
    }

    private fun remoteArgs(remote: String?): List<String> = if (remote == null) emptyList() else listOf("--remote", remote)

    /** Git cambio por fuera del IDE: ramas, ficheros del arbol de trabajo, cambios locales. */
    private fun syncIde(repository: GitRepository) {
        VfsUtil.markDirtyAndRefresh(true, true, true, repository.root)
        repository.update()
        VcsDirtyScopeManager.getInstance(project).dirDirtyRecursively(repository.root)
    }
}
