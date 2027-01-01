package com.upstack.actions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCli
import com.upstack.gh.GhReads
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.stack.FinalLabelPlans
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.PullRequestMemory
import com.upstack.ui.Choice
import com.upstack.ui.PickDialog
import com.upstack.gh.GhResult
import com.upstack.gh.GitCommands
import com.upstack.gh.Tool
import com.upstack.settings.UpstackSettings
import com.upstack.stack.ActionsRun
import com.upstack.stack.ChecksRead
import com.upstack.stack.GhCall
import com.upstack.stack.GitHubRepo
import com.upstack.stack.Operation
import com.upstack.stack.PrCheck
import com.upstack.stack.StackJson
import com.upstack.stack.StackLayer
import com.upstack.stack.StackService
import com.upstack.stack.WriteOutcome
import com.upstack.stack.repo
import com.upstack.ui.ChecksPanel
import com.upstack.ui.PageTab
import com.upstack.ui.PullRequestEditors
import com.upstack.ui.ReviewChangesPanel
import com.upstack.ui.ReviewCommentsPanel
import com.upstack.ui.EditPrDialog
import com.upstack.ui.Help
import git4idea.branch.GitBrancher
import git4idea.repo.GitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

/**
 * What is done with one pull request, be it of a layer or of the list, and what is read of it. What moves a whole stack
 * is in [StackFlows]; what only the list and the page offer (merge, review, close), in [ListPrFlows].
 */
internal object PrFlows {
    // Lo que se ensena del ultimo commit comun en el titulo del diff de una capa.
    private const val SHORT_HASH = 10

    // ------------------------------------------------------------------ un PR

    fun setDraft(project: Project, target: PrTarget, draft: Boolean) {
        val args = if (draft) GhCommands.markDraft(target.url) else GhCommands.markReady(target.url)
        executeOnPr(
            project, target,
            title = message(if (draft) "op.draft" else "op.ready", target.number.toString()),
            calls = listOf(GhCall(args)),
            success = message(if (draft) "op.draft.done" else "op.ready.done", target.number.toString()),
        )
    }

    /**
     * El titulo y la descripcion del PR, con `gh pr edit --title` (y `--body` si la descripcion
     * cambia). La descripcion se lee antes con `gh pr view --json body`; si no se puede, se deja
     * sin tocar salvo que se escriba una. Desde Pull Requests no se sabe el titulo actual: el campo sale vacio.
     */
    fun editTitle(project: Project, target: PrTarget) {
        val service = StackService.getInstance(project)
        val repository = target.selection?.state?.repo?.let(service::repositoryFor) ?: service.repositoryFor(target.github)
        service.launch {
            val body = try {
                withBackgroundProgress(project, message("title.reading", target.number.toString())) {
                    val result = GhReads.getInstance(project).read(workDirFor(service, target), GhCommands.prBody(target.url))
                    if (result.ok) StackJson.parsePrBody(result.stdout) else null
                }
            } catch (_: GhNotFoundException) {
                null
            }
            val edit = withContext(Dispatchers.EDT) {
                val dialog = EditPrDialog(
                    project, target.number, target.url, target.details?.title.orEmpty(), body,
                    target.selection?.layer?.branch ?: target.listBranch, repository?.root?.toNioPath(),
                )
                dialog.show()
                if (dialog.openedFile) {
                    dialog.openFile()
                    Notifier.info(project, message("pr.file.opened"))
                }
                if (dialog.isOK) dialog.newTitle to dialog.newBody else null
            } ?: return@launch
            val (newTitle, newBody) = edit
            executeOnPr(
                project, target,
                title = message("op.title", target.number.toString()),
                calls = listOf(GhCall(newBody?.let { GhCommands.editPr(target.url, null, newTitle, it) } ?: GhCommands.editTitle(target.url, newTitle))),
                success = message("op.title.done", target.number.toString(), newTitle),
            )
        }
    }

    fun editLabels(project: Project, target: PrTarget) {
        val service = StackService.getInstance(project)
        val workDir = workDirFor(service, target)
        service.launch {
            val (all, applied) = try {
                withBackgroundProgress(project, message("labels.loading", target.number.toString())) {
                    coroutineScope {
                        val all = async { GhReads.getInstance(project).readKept(workDir, GhCommands.repoLabels(target.github)) }
                        val applied = async { GhReads.getInstance(project).read(workDir, GhCommands.prLabels(target.url)) }
                        all.await() to applied.await()
                    }
                }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, message("labels.error"), message("state.gh.missing"))
            }
            listOf(all, applied).firstOrNull { !it.ok }?.let { failed ->
                return@launch Notifier.error(project, message("labels.error"), Notifier.html(failed.errorText))
            }
            val current = StackJson.parsePrLabelNames(applied.stdout).toSet()
            fun change(names: Set<String>) = GhCommands.editLabels(target.url, names - current, current - names)
            val selected = withContext(Dispatchers.EDT) {
                val choices = StackJson.parseRepoLabels(all.stdout).map { Choice(it.name, it.color, it.description) }
                val dialog = PickDialog(project, message("labels.title", target.number), choices, current, single = false) { change(it) }
                dialog.show()
                if (dialog.isOK && dialog.chosen != current) dialog.chosen else null
            } ?: return@launch
            executeOnPr(
                project, target,
                title = message("op.labels", target.number.toString()),
                calls = listOf(GhCall(change(selected))),
                success = message("op.labels.done", target.number.toString()),
            )
        }
    }

    /**
     * Pone o quita la label de capa final (por defecto `stack-final`). Al ponerla en una capa
     * de la pila se quita de las demas capas que la tuvieran: una pila tiene un solo final.
     */
    fun toggleFinal(project: Project, target: PrTarget) {
        val spec = UpstackSettings.getInstance().finalLabelSpec
        val label = spec.name
        val service = StackService.getInstance(project)
        service.launch {
            // Desde Stacks ya se sabe; desde Pull Requests hay que preguntarlo.
            val hasLabel = target.details?.hasLabel(label) ?: run {
                val result = try {
                    withBackgroundProgress(project, message("labels.loading", target.number.toString())) {
                        GhReads.getInstance(project).read(workDirFor(service, target), GhCommands.prLabels(target.url))
                    }
                } catch (_: GhNotFoundException) {
                    return@launch Notifier.error(project, message("labels.error"), message("state.gh.missing"))
                }
                if (!result.ok) return@launch Notifier.error(project, message("labels.error"), Notifier.html(result.errorText))
                StackJson.parsePrLabelNames(result.stdout).any { it.equals(label, ignoreCase = true) }
            }

            if (hasLabel) {
                executeOnPr(
                    project, target,
                    title = message("op.final.remove", label, target.number.toString()),
                    calls = listOf(GhCall(GhCommands.editLabels(target.url, emptyList(), listOf(label)))),
                    success = message("op.final.removed", label, target.number.toString()),
                )
                return@launch
            }

            val others = otherFinalLayers(target, label)
            val calls = FinalLabelPlans.mark(target.url, others, label, target.github)
            val success = if (others.isEmpty()) message("op.final.added", label, target.number.toString())
            else message("op.final.moved", label, target.number.toString(), others.joinToString(", ") { "#${it.pr?.number}" })
            val title = message("op.final.add", label, target.number.toString())

            executeOnPr(project, target, title, calls, success, onFailure = { result ->
                // La label no existe en el repositorio: se ofrece crearla (color y descripcion de Settings) y repetir.
                if (!result.errorText.contains("not found", ignoreCase = true)) return@executeOnPr false
                Notifier.warning(
                    project, message("final.missing.title", label), message("final.missing", label, target.github.cliName),
                    Notifier.action(message("final.create")) {
                        executeOnPr(project, target, title, listOf(GhCall(spec.create(target.github))) + calls, success)
                    },
                )
                true
            })
        }
    }

    /**
     * Switches [repository] to the branch of [pr], a layer chosen in the stack of a pull request. A local branch goes
     * through the IDE's checkout (local changes, its dialogs); one that is not here yet is brought by gh.
     */
    fun checkoutLayer(project: Project, repository: GitRepository, pr: OpenPullRequest) {
        if (repository.currentBranchName == pr.head) return
        val service = StackService.getInstance(project)
        val title = message("op.checkout.branch", pr.head)
        if (!isLocal(repository, pr)) {
            service.execute(Operation(title = title, calls = listOf(GhCall(GhCommands.checkoutPr(pr.url))), repository = repository))
            return
        }
        val running = service.running.value
        if (running != null) Notifier.warning(project, title, message("operation.busy", running)) else service.checkout(repository, pr.head)
    }

    /** The command [checkoutLayer] runs, for the help of the layer. */
    fun checkoutLayerCommand(repository: GitRepository, pr: OpenPullRequest): String =
        if (isLocal(repository, pr)) Help.checkout(pr.head) else Help.gh(GhCommands.checkoutPr(pr.url))

    private fun isLocal(repository: GitRepository, pr: OpenPullRequest): Boolean = repository.branches.findLocalBranch(pr.head) != null

    /** Las otras capas de la pila con la label de capa final: al ponerla en [target], se les quita. */
    fun otherFinalLayers(target: PrTarget, label: String): List<StackLayer> = target.selection?.state?.let { stack ->
        FinalLabelPlans.othersWith(stack.snapshot, stack.details, target.number, label)
    }.orEmpty()

    fun checkoutFromPullRequest(project: Project, target: PrTarget) {
        val repository = StackService.getInstance(project).repositoryFor(target.github)
        if (repository == null) {
            Notifier.error(project, message("op.checkout.stack", "#${target.number}"), message("checkout.no.repository", target.github.cliName))
            return
        }
        StackFlows.checkoutStack(project, target.url, repository, label = "#${target.number}")
    }

    /**
     * El PR de la capa apunta a otra rama que la de debajo ([base]): se le pone esa. Solo
     * cambia este PR; el aviso dice cual tenia, por si era la buena.
     */
    fun changeBase(project: Project, target: PrTarget, base: String) {
        val previous = target.details?.baseRef.orEmpty()
        executeOnPr(
            project, target,
            title = message("op.base", target.number.toString(), base),
            calls = listOf(GhCall(GhCommands.editBase(target.url, base))),
            success = message("op.base.done", target.number.toString(), base, previous),
        )
    }

    /**
     * Lo que anade la capa sobre la de debajo, como lo ensena su PR, en el diff del IDE. Si la
     * de debajo avanzo despues (la capa necesita rebase), desde su ultimo commit comun: si no,
     * lo nuevo de abajo saldria como si esta capa lo quitara.
     */
    fun showLayerChanges(project: Project, selection: LayerSelection) {
        val service = StackService.getInstance(project)
        val repository = service.repositoryFor(selection.state.repo) ?: return
        val layer = selection.layer
        val branch = StackFlows.gitRef(repository, layer.branch)
        val parent = StackFlows.gitRef(repository, selection.state.snapshot.parentOf(layer))
        service.launch {
            val base = if (!layer.needsRebase) parent else try {
                GhCli.run(repository.root.toNioPath(), GitCommands.mergeBase(parent, branch), tool = Tool.GIT)
                    .takeIf { it.ok }?.stdout?.trim()?.takeIf { it.isNotEmpty() }?.take(SHORT_HASH)
            } catch (_: GhNotFoundException) {
                null
            } ?: parent
            withContext(Dispatchers.EDT) { GitBrancher.getInstance(project).showDiff(base, branch, listOf(repository)) }
        }
    }

    // ------------------------------------------------------------------ checks

    /**
     * *Checks…* (y la pastilla de checks de la capa): cada check del PR (ver ChecksPanel). De la lista de PRs, en la
     * pestaña Checks de su página; de una capa, en una ventana, una por PR. Los lee al abrirse, no en cada refresco de la pila.
     */
    fun showChecks(project: Project, target: PrTarget) {
        if (!showInPage(project, target, PageTab.CHECKS)) ChecksPanel.show(project, target)
    }

    /** La página del PR, en [tab], si se viene de la lista de PRs. */
    private fun showInPage(project: Project, target: PrTarget, tab: PageTab, file: String? = null): Boolean {
        PullRequestEditors.show(project, target.listPr ?: return false, target, tab, file)
        return true
    }

    /** [file]: the file to show first (from the review comments window); else the first one. */
    fun showReviewChanges(project: Project, target: PrTarget, file: String? = null) {
        if (!showInPage(project, target, PageTab.CHANGES, file)) ReviewChangesPanel.show(project, target, file)
    }

    /**
     * *Copy Review Comments…*: cada conversacion de revision del PR, una por una, para copiarlas
     * con su contexto (ver ReviewCommentsPanel). En su página o en una ventana, como [showChecks].
     */
    fun showReviewComments(project: Project, target: PrTarget) {
        if (!showInPage(project, target, PageTab.THREADS)) ReviewCommentsPanel.show(project, target)
    }

    /** `gh pr checks` del PR de [target]. */
    fun checksCommand(target: PrTarget): List<String> = checksCommand(target.number, target.url, target.github)

    /** El de la capa de [selection], como lo resuelve PrTarget.from; null si no tiene PR. */
    fun checksCommand(selection: LayerSelection): List<String>? {
        val pr = selection.layer.pr ?: return null
        val github = GitHubRepo.fromPullRequestUrl(pr.url) ?: selection.state.repo.github ?: return null
        return checksCommand(pr.number, urlOf(selection.layer, github), github)
    }

    // Con un alias de `~/.ssh/config` no se sabe el host para `--repo`: entonces, con la URL del PR.
    private fun checksCommand(number: Int, url: String, github: GitHubRepo): List<String> =
        if (github.isSshAlias) GhCommands.prChecks(url, null) else GhCommands.prChecks(number.toString(), github)

    /** Los checks del PR. Solo lee: no pasa por [StackService.execute], que es para escrituras. */
    suspend fun readChecks(project: Project, target: PrTarget): ChecksRead {
        val result = try {
            GhReads.getInstance(project).read(workDirFor(StackService.getInstance(project), target), checksCommand(target))
        } catch (_: GhNotFoundException) {
            return ChecksRead.Failed(message("state.gh.missing"))
        }
        // gh sale con 1 si alguno falla y con 8 si alguno sigue en marcha: vale lo que imprimio.
        StackJson.parsePrChecks(result.stdout)?.let { return ChecksRead.Loaded(it) }
        // Sin ningun check gh tambien sale con 1, y lo dice por stderr: no es un error.
        if (result.errorText.contains("no checks reported", ignoreCase = true)) return ChecksRead.Loaded(emptyList())
        return ChecksRead.Failed(result.problem)
    }

    /** Los jobs de [run] con sus pasos, su estado y sus horas (`gh run view --json jobs`). Solo lee. */
    suspend fun readRunJobs(project: Project, target: PrTarget, run: ActionsRun): GhResult =
        GhReads.getInstance(project).read(workDirFor(StackService.getInstance(project), target), GhCommands.runJobs(run))

    /** El log entero del job [job] de [run], ya terminado, sin repartir por pasos (lo hace JobLogs.split). Solo lee, y una vez. */
    suspend fun readJobLog(project: Project, target: PrTarget, run: ActionsRun, job: Long): GhResult {
        val memory = PullRequestMemory.getInstance(project)
        memory.log(run, job)?.let { return it }
        return GhReads.getInstance(project).read(workDirFor(StackService.getInstance(project), target), GhCommands.jobLog(run, job))
            .also { memory.keepLog(run, job, it) }
    }

    /**
     * *Re-run*: los jobs que fallaron de la ejecucion de GitHub Actions de [check], como cualquier
     * escritura (progreso, pestana Log y refresco de la pila al terminar). [done] se llama una vez,
     * desde cualquier hilo. Si gh lo rechaza (sin permiso de escritura), lo dice la ventana, donde
     * se pulso; sin sesion, el aviso de siempre, que ofrece entrar.
     */
    fun rerunFailed(project: Project, target: PrTarget, check: PrCheck, done: (WriteOutcome) -> Unit) {
        val run = check.run ?: return done(WriteOutcome.NotRun)
        val workflow = check.workflow.ifEmpty { check.name }
        askRun(project, target, GhCommands.rerunFailed(run), message("op.rerun", workflow), message("op.rerun.done", workflow, target.number.toString()), done)
    }

    /** *Re-run This Job*: only the job [job] of [check], as [rerunFailed]. */
    fun rerunJob(project: Project, target: PrTarget, check: PrCheck, job: Long, done: (WriteOutcome) -> Unit) {
        val run = check.run ?: return done(WriteOutcome.NotRun)
        askRun(
            project, target, GhCommands.rerunJob(run, job),
            message("op.rerun.job", check.name), message("op.rerun.job.done", check.name, target.number.toString()), done,
        )
    }

    /** *Stop the Run*: the jobs of the run of [check] that have not ended, as [rerunFailed]. */
    fun stopRun(project: Project, target: PrTarget, check: PrCheck, done: (WriteOutcome) -> Unit) {
        val run = check.run ?: return done(WriteOutcome.NotRun)
        val workflow = check.workflow.ifEmpty { check.name }
        askRun(project, target, GhCommands.cancelRun(run), message("op.run.stop", workflow), message("op.run.stop.done", workflow, target.number.toString()), done)
    }

    private fun askRun(project: Project, target: PrTarget, args: List<String>, title: String, success: String, done: (WriteOutcome) -> Unit) =
        writeOnGitHub(project, target, title, args, success, done = done)

    /**
     * A write on GitHub that touches nothing here (a comment, a review, a mark, a run…), through the write queue.
     * [done] gets how it ended, once, with the queue already free: what it starts next is not refused.
     * [changes]: what shows the pull request reads it again after it; false for what only its writer shows.
     */
    fun writeOnGitHub(
        project: Project, target: PrTarget, title: String, args: List<String>, success: String? = null, changes: Boolean = true, done: (WriteOutcome) -> Unit,
    ) {
        val service = StackService.getInstance(project)
        // Another write running, or no gh: nothing ran, and a notification has said why.
        val outcome = AtomicReference<WriteOutcome>(WriteOutcome.NotRun)
        service.execute(
            Operation(
                title = title,
                calls = listOf(GhCall(args)),
                repository = target.selection?.state?.repo?.let(service::repositoryFor) ?: service.repositoryFor(target.github),
                workDir = workDirFor(service, target),
                successMessage = success,
                onSuccess = { outcome.set(WriteOutcome.Done) },
                onFailure = { result ->
                    outcome.set(WriteOutcome.Refused(result.problem))
                    !result.needsLogin
                },
                local = false,
            )
        ).invokeOnCompletion {
            val ended = outcome.get()
            done(ended)
            if (ended == WriteOutcome.Done && changes) PullRequestChanges.tell(project, target.url)
        }
    }

    internal fun executeOnPr(
        project: Project,
        target: PrTarget,
        title: String,
        calls: List<GhCall>,
        success: String,
        onFailure: ((GhResult) -> Boolean)? = null,
        onDone: () -> Unit = {},
    ) {
        val service = StackService.getInstance(project)
        val component = target.pullRequestsComponent
        service.execute(
            Operation(
                title = title,
                calls = calls,
                repository = target.selection?.state?.repo?.let(service::repositoryFor) ?: service.repositoryFor(target.github),
                successMessage = success,
                onSuccess = {
                    onDone()
                    if (component != null) withContext(Dispatchers.EDT) { PullRequestsViews.reload(component) }
                    PullRequestChanges.tell(project, target.url)
                },
                onFailure = onFailure,
            )
        )
    }

    // `gh pr` y `gh label` con URL o --repo funcionan desde cualquier sitio; se prefiere el
    // repositorio del PR para que gh vea la misma configuracion que en la terminal.
    internal fun workDirFor(service: StackService, target: PrTarget): Path =
        (target.selection?.state?.repo?.root ?: service.repositoryFor(target.github)?.root ?: service.repository()?.root)
            ?.toNioPath() ?: Path.of(System.getProperty("user.home"))

    fun urlOf(layer: StackLayer, github: GitHubRepo): String = FinalLabelPlans.prUrl(layer, github)
}
