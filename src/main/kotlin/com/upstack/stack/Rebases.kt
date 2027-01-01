package com.upstack.stack

import com.intellij.CommonBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vcs.AbstractVcsHelper
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GitCommands
import com.upstack.gh.RebaseScope
import com.upstack.gh.Tool
import com.upstack.settings.RestackMode
import com.upstack.settings.UpstackSettings
import git4idea.repo.GitRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** El `gh stack rebase` de la pila: empezarlo, seguirlo o abortarlo, sus conflictos y lo que queda por subir. */
class Rebases internal constructor(private val project: Project, private val cs: CoroutineScope, private val service: StackService) {
    private val _pushPending = MutableStateFlow<Map<VirtualFile, Set<String>>>(emptyMap())

    /**
     * Por raiz de repositorio, las capas que se rebasaron desde el plugin y aun no se subieron.
     * La ventana ofrece *Push Stack* mientras alguna siga distinta de su rama remota.
     */
    val pushPending: StateFlow<Map<VirtualFile, Set<String>>> = _pushPending.asStateFlow()

    /**
     * Las capas recien rebasadas, por raiz, hasta que un refresco lee la pila ya rebasada: con
     * esa lectura pasan a [pushPending]. Antes no: la ventana aun ensena la pila de antes del
     * rebase, y la banda de subir saldria junto a la de rebasar.
     */
    private val rebasedLayers = ConcurrentHashMap<VirtualFile, Set<String>>()

    private val _conflicts = MutableStateFlow<Int?>(null)

    /**
     * Mientras un `gh stack rebase` esta parado en el repositorio que se muestra, cuantos
     * ficheros siguen en conflicto segun [ChangeListManager]; null si no hay rebase parado o
     * si aun no se sabe (el IDE no ha vuelto a mirar los cambios desde la ultima escritura).
     */
    val conflicts: StateFlow<Int?> = _conflicts.asStateFlow()

    /** Lo rebasado en [root] que ninguna lectura de la pila ha visto aun. */
    internal fun unread(root: VirtualFile): Set<String>? = rebasedLayers[root]

    /** La pila rebasada ya se ve: [layers] quedan por subir, si no se subieron entretanto. */
    internal fun read(root: VirtualFile, layers: Set<String>) {
        if (rebasedLayers.remove(root, layers)) _pushPending.update { it + (root to layers) }
    }

    /** Se subio la pila de [root]. */
    internal fun pushed(root: VirtualFile) {
        // Primero lo registrado: una lectura que llegue entre las dos no lo vuelve a publicar.
        rebasedLayers.remove(root)
        _pushPending.update { it - root }
    }

    /** Tras una escritura no se sabe cuantos quedan, hasta que el IDE repase los cambios. */
    internal fun forgetConflicts() { _conflicts.value = null }

    /** gh-stack deja este fichero mientras un `gh stack rebase` espera `--continue`/`--abort`. */
    fun inProgress(repository: GitRepository): Boolean =
        StackFiles.stateFile(repository.root.toNioPath(), REBASE_STATE_FILE)?.let(Files::exists) == true

    /**
     * Donde esta parado el `gh stack rebase`, o null si no lo esta. Solo con lo que dice git: la
     * rama del rebase de git en curso y su `REBASE_HEAD`; de gh-stack, solo que el rebase sigue
     * abierto y sus pilas locales, para saber que capa es esa rama.
     */
    suspend fun stoppedAt(repository: GitRepository): RebaseStop? {
        if (!inProgress(repository)) return null
        val journal = rebaseWorktree(repository)
        val otherWorktree = otherRebaseWorktree(repository, journal)
        val gitDir = StackFiles.gitDir(repository.root.toNioPath())
        val branch = journal?.first ?: REBASE_DIRS.firstNotNullOfOrNull { dir ->
            gitDir?.resolve(dir)?.resolve("head-name")?.takeIf(Files::isRegularFile)
                ?.let { runCatching { Files.readString(it).trim() }.getOrNull() }
        }?.takeIf { it.startsWith(HEADS) }?.removePrefix(HEADS)
        val stack = branch?.let { name -> service.localStacks(repository).map { it.stack }.firstOrNull { name in it.branches } }
        val head = if (otherWorktree != null) null else try {
            GhCli.run(repository.root.toNioPath(), GitCommands.rebaseHead(), tool = Tool.GIT)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val commit = head?.takeIf { it.ok }?.stdout?.trim()?.split(UNIT_SEPARATOR, limit = 2)?.takeIf { it.size == 2 }
        return RebaseStop(
            branch = branch,
            otherWorktree = otherWorktree,
            position = branch?.let { stack?.positionOf(it) },
            layers = stack?.branches?.size,
            commit = commit?.get(0),
            subject = commit?.get(1),
        )
    }

    /** Los ficheros de [root] que el IDE ve en conflicto, en el ultimo repaso de los cambios. */
    private fun conflictedFiles(root: VirtualFile): List<VirtualFile> =
        ChangeListManager.getInstance(project).allChanges
            .filter { it.fileStatus == FileStatus.MERGED_WITH_CONFLICTS }
            .mapNotNull { it.virtualFile }
            .filter { VfsUtilCore.isAncestor(root, it, false) }

    /** El IDE termino de repasar los cambios: cuantos conflictos quedan, si hay rebase parado. */
    internal fun onChangesUpdated() {
        val repository = service.repository()
        _conflicts.value = repository?.takeIf {
            inProgress(it) && otherRebaseWorktree(it, rebaseWorktree(it)) == null
        }?.let { conflictedFiles(it.root).size }
    }

    private fun rebaseWorktree(repository: GitRepository): Pair<String?, String?>? =
        StackFiles.stateFile(repository.root.toNioPath(), REBASE_STATE_FILE)?.let {
            runCatching { StackJson.parseRebaseWorktree(Files.readString(it)) }.getOrNull()
        }

    private fun otherRebaseWorktree(repository: GitRepository, journal: Pair<String?, String?>?): String? =
        journal?.second?.takeIf { path ->
            runCatching { !Files.isSameFile(Path.of(path), repository.root.toNioPath()) }.getOrDefault(true)
        }

    /**
     * `gh stack rebase` con su alcance. Antes, la pregunta de rerere que gh-stack solo hace en
     * una terminal; al terminar, se ofrece subir las ramas, que solo cambiaron en local.
     * [returnTo]: la rama a la que volver si todo va bien.
     */
    fun start(
        scope: RebaseScope = RebaseScope.STACK,
        repository: GitRepository? = service.repository(),
        returnTo: String? = null,
    ): Job = cs.launch {
        val target = repository ?: return@launch
        val rerere = askRerere(target) ?: return@launch
        service.execute(
            Operation(
                title = rebaseTitle(scope),
                calls = rerere + GhCall(GhCommands.rebase(scope), acceptsRemote = true),
                repository = target,
                onSuccess = {
                    rebased(target)
                    if (returnTo != null && returnTo != target.currentBranchName) {
                        withContext(Dispatchers.EDT) { service.checkout(target, returnTo) }
                    }
                },
            )
        )
    }

    /**
     * `--upstack` empieza en la rama actual: si [branch] no lo es, antes se hace checkout, y al
     * terminar se vuelve a la rama de partida. Si el rebase se para en un conflicto, se queda
     * donde gh-stack lo dejo.
     */
    fun startUpstackFrom(repository: GitRepository, branch: String) {
        val original = repository.currentBranchName
        if (original == branch) {
            start(RebaseScope.UPSTACK, repository)
            return
        }
        service.checkout(repository, branch) {
            if (repository.currentBranchName == branch) start(RebaseScope.UPSTACK, repository, returnTo = original)
            else Notifier.warning(project, message("op.rebase.upstack"), message("rebase.checkout.failed", branch))
        }
    }

    fun resume(): Job {
        val repository = service.repository()
        return service.execute(
            Operation(
                message("op.rebase.continue"),
                listOf(GhCall(GhCommands.rebaseContinue())),
                repository,
                onSuccess = { repository?.let(::rebased) },
            )
        )
    }

    fun push(repository: GitRepository? = service.repository()): Job = service.execute(
        Operation(
            message("op.push"),
            listOf(GhCall(GhCommands.push(), acceptsRemote = true)),
            repository,
            successMessage = message("op.push.done"),
        )
    )

    /**
     * Tras un rebase, las ramas solo cambiaron en local: lo siguiente es subirlas. La ventana lo
     * ofrece con el refresco que lee la pila rebasada (ver [rebasedLayers]); el aviso, ya.
     */
    private fun rebased(repository: GitRepository) {
        val layers = (service.state.value as? StackState.Loaded)?.takeIf { it.repo.root == repository.root }
            ?.snapshot?.layers?.filter { !it.isMerged }?.map { it.branch }.orEmpty()
        if (layers.isNotEmpty()) rebasedLayers[repository.root] = layers.toSet()
        Notifier.info(project, message("op.rebase.done"), Notifier.action(message("action.push.stack")) { push(repository) })
    }

    /**
     * Las capas de [state] que se rebasaron aqui y siguen sin subir. Si ya coinciden con su rama
     * remota (un `gh stack push` en la terminal, por ejemplo) no cuentan.
     */
    fun unpushedLayers(state: StackState.Loaded): List<String> {
        val pending = _pushPending.value[state.repo.root] ?: return emptyList()
        val repository = service.repositoryFor(state.repo) ?: return emptyList()
        return state.snapshot.layers
            .filter { !it.isMerged && it.branch in pending && differsFromRemote(repository, it.branch) }
            .map { it.branch }
    }

    /**
     * La rama remota es la de seguimiento o, si no la hay, la del mismo nombre (primero en el
     * remoto elegido). Sin ninguna, no se subio nunca: tambien hay que subirla.
     */
    private fun differsFromRemote(repository: GitRepository, branch: String): Boolean {
        val branches = repository.branches
        val local = branches.findLocalBranch(branch) ?: return false
        val preferred = service.preferredRemote(repository) ?: "origin"
        val remote = repository.getBranchTrackInfo(branch)?.remoteBranch
            ?: branches.remoteBranches.filter { it.nameForRemoteOperations == branch }.minByOrNull { if (it.remote.name == preferred) 0 else 1 }
            ?: return true
        return branches.getHash(local) != branches.getHash(remote)
    }

    private fun rebaseTitle(scope: RebaseScope): @Nls String = when (scope) {
        RebaseScope.STACK -> message("op.rebase")
        RebaseScope.UPSTACK -> message("op.rebase.upstack")
        RebaseScope.DOWNSTACK -> message("op.rebase.downstack")
        RebaseScope.LAYERS -> message("op.rebase.layers")
    }

    /**
     * La pregunta de rerere, hasta que se conteste en este repositorio (ver [Rerere]). Devuelve
     * los comandos que guardan la respuesta, nada si ya estaba contestada, o null si se cancela:
     * entonces no se rebasa, como al interrumpir la pregunta en la terminal.
     */
    private suspend fun askRerere(repository: GitRepository): List<GhCall>? {
        val config = try {
            GhCli.run(repository.root.toNioPath(), GitCommands.rerereConfig(), tool = Tool.GIT)
        } catch (_: GhNotFoundException) {
            return emptyList()
        }
        // 1: ninguna de las dos claves. Cualquier otro fallo es de git, y lo contara el rebase.
        if (config.exitCode !in 0..1 || Rerere.parse(config.stdout) != Rerere.Answer.UNANSWERED) return emptyList()
        val choice = withContext(Dispatchers.EDT) {
            MessageDialogBuilder.yesNoCancel(message("rerere.title"), message("rerere.text"))
                .yesText(message("rerere.enable"))
                .noText(message("rerere.decline"))
                .cancelText(CommonBundle.getCancelButtonText())
                .icon(Messages.getQuestionIcon())
                .show(project)
        }
        return when (choice) {
            Messages.YES -> Rerere.enable()
            Messages.NO -> Rerere.decline()
            else -> null
        }
    }

    /**
     * Un commit del IDE en [roots]. Si cayo en una capa con capas encima, esas se quedaron
     * atras: se ofrece llevarlo hasta ellas con un rebase upstack, o se hace sin preguntar,
     * segun los ajustes.
     */
    fun afterCommit(roots: Collection<VirtualFile>) {
        val mode = UpstackSettings.getInstance().restackAfterCommit
        if (mode == RestackMode.NEVER) return
        cs.launch {
            service.repositories()
                .filter { it.root in roots && service.localStacks(it).isNotEmpty() && !inProgress(it) }
                .forEach { afterCommit(it, mode) }
        }
    }

    private suspend fun afterCommit(repository: GitRepository, mode: RestackMode) {
        val root = repository.root.toNioPath()
        // Se lee otra vez: la pila en pantalla es de antes del commit.
        val view = try {
            GhReads.getInstance(project).readAlone(root, GhCommands.view())
        } catch (_: GhNotFoundException) {
            return
        }
        if (!view.ok) return
        val snapshot = runCatching { StackJson.parseView(view.stdout) }.getOrNull() ?: return
        val layer = snapshot.current?.takeIf { !it.isMerged } ?: return
        if (snapshot.outdatedAbove(layer).isEmpty()) return
        // Ninguna de las de encima tiene el commit, aunque gh-stack solo marque la siguiente.
        val behind = snapshot.activeAbove(layer)

        val clean = isClean(root)
        if (mode == RestackMode.ALWAYS && clean) {
            start(RebaseScope.UPSTACK, repository)
            return
        }
        val text = buildString {
            append(message("restack.text", layer.branch, behind.joinToString(", ") { it.branch }, snapshot.trunk))
            if (!clean) append("<br>").append(message("restack.dirty"))
        }
        Notifier.info(
            project, message("restack.title", behind.size), text,
            Notifier.action(message("action.rebase.upstack")) { startUpstackFrom(repository, layer.branch) },
            Notifier.action(message("action.restack.always")) {
                UpstackSettings.getInstance().restackAfterCommit = RestackMode.ALWAYS
                startUpstackFrom(repository, layer.branch)
            },
        )
    }

    /** Sin cambios en ficheros con seguimiento: git puede empezar el rebase. */
    private suspend fun isClean(root: Path): Boolean = try {
        val status = GhCli.run(root, GitCommands.statusTracked(), tool = Tool.GIT)
        status.ok && status.stdout.isBlank()
    } catch (_: GhNotFoundException) {
        false
    }

    /**
     * Abortar deshace tambien las capas que ya se rebasaron y lo resuelto hasta ahora: se pregunta
     * siempre. En el EDT.
     */
    fun abort() {
        val confirmed = MessageDialogBuilder.yesNo(message("abort.title"), message("abort.text"))
            .yesText(message("action.rebase.abort"))
            .noText(CommonBundle.getCancelButtonText())
            .icon(Messages.getWarningIcon())
            .ask(project)
        if (!confirmed) return
        service.execute(
            Operation(message("op.rebase.abort"), listOf(GhCall(GhCommands.rebaseAbort())), successMessage = message("op.rebase.aborted"))
        )
    }

    /**
     * El dialogo de conflictos de siempre, con los ficheros que git marco en conflicto. [opened]:
     * se abre solo porque el rebase se acaba de parar; si no queda ninguno, ya lo dice la banda.
     */
    fun resolveConflicts(opened: Boolean = false) {
        val repository = service.repository() ?: return
        val other = otherRebaseWorktree(repository, rebaseWorktree(repository))
        if (other != null) {
            if (!opened) Notifier.info(project, message("conflict.rebase.worktree", other))
            return
        }
        val changes = ChangeListManager.getInstance(project)
        changes.invokeAfterUpdate(true) {
            val files = conflictedFiles(repository.root)
            when {
                files.isNotEmpty() -> mergeDialog(files)
                // Con rerere.autoupdate, git ya aplico y anadio una resolucion recordada.
                !opened -> Notifier.info(project, message("conflict.none"), Notifier.action(message("action.rebase.continue")) { resume() })
            }
        }
    }

    /** El dialogo de conflictos del IDE. Los tests lo cambian: sin pantalla no se puede crear. */
    internal var mergeDialog: (List<VirtualFile>) -> Unit = { files ->
        AbstractVcsHelper.getInstance(project).showMergeDialogWithResult(files)
    }

    private companion object {
        /** gh-stack lo deja mientras un rebase espera `--continue` o `--abort`. */
        const val REBASE_STATE_FILE = "gh-stack-rebase-state"

        /** Donde deja git el rebase en curso: `rebase-merge` el de siempre, `rebase-apply` el de `--apply`. */
        val REBASE_DIRS = listOf("rebase-merge", "rebase-apply")
        const val HEADS = "refs/heads/"
        const val UNIT_SEPARATOR = '\u001F'
    }
}
