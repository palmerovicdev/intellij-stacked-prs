package com.upstack.actions

import com.intellij.CommonBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCli
import com.upstack.gh.GhReads
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhExit
import com.upstack.settings.UpstackProjectSettings
import com.upstack.stack.FinalLabelPlans
import com.upstack.stack.MergeChoice
import com.upstack.stack.MergeOutcome
import com.upstack.stack.MergePlans
import com.upstack.stack.MergeTargets
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.NumberCheck
import com.upstack.stack.PullRequestMemory
import com.upstack.ui.MergeStackDialog
import com.upstack.ui.mergeBlockText
import com.upstack.gh.GhResult
import com.upstack.gh.GitCommands
import com.upstack.gh.Tool
import com.upstack.settings.UpstackSettings
import com.upstack.stack.ActionsRun
import com.upstack.stack.Checkouts
import com.upstack.stack.ChecksRead
import com.upstack.stack.ClosePlans
import com.upstack.stack.CloseTargets
import com.upstack.stack.GhCall
import com.upstack.stack.GitHubRepo
import com.upstack.stack.LocalStack
import com.upstack.stack.LayerPlans
import com.upstack.stack.LocalStackEntry
import com.upstack.stack.RemoteRename
import com.upstack.stack.RenameBlock
import com.upstack.stack.MissingBranch
import com.upstack.stack.Operation
import com.upstack.stack.Plan
import com.upstack.stack.Position
import com.upstack.stack.PrCheck
import com.upstack.stack.PublishPlans
import com.upstack.stack.RerunOutcome
import com.upstack.stack.ResolveOutcome
import com.upstack.stack.StackJson
import com.upstack.stack.StackLayer
import com.upstack.stack.StackPlans
import com.upstack.stack.StackService
import com.upstack.stack.StackSnapshot
import com.upstack.stack.StackState
import com.upstack.stack.repo
import com.upstack.ui.AddLayerDialog
import com.upstack.ui.ChecksPanel
import com.upstack.ui.PageTab
import com.upstack.ui.PullRequestEditors
import com.upstack.ui.ReviewChangesPanel
import com.upstack.ui.ReviewCommentsPanel
import com.upstack.ui.CloseStackDialog
import com.upstack.ui.DeleteLayerDialog
import com.upstack.ui.EditPrDialog
import com.upstack.ui.RenameBranchDialog
import com.upstack.ui.Help
import com.upstack.ui.Helps
import com.upstack.ui.InitStackDialog
import com.upstack.ui.LabelsDialog
import com.upstack.ui.LoginDialog
import com.upstack.ui.PublishDialog
import com.upstack.ui.PublishLayerDialog
import com.upstack.ui.StackToolWindow
import git4idea.branch.GitBrancher
import git4idea.repo.GitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lo que hace cada accion, separado de las clases AnAction para poder lanzarlo tambien
 * desde los enlaces de la ventana. Todo acaba en [StackService.execute].
 */
internal object StackFlows {

    // Ramas que casi nunca se quieren adoptar como primera capa de una pila.
    private val TRUNK_NAMES = setOf("main", "master", "develop", "development", "trunk")

    // Lo que se ensena del ultimo commit comun en el titulo del diff de una capa.
    private const val SHORT_HASH = 10

    // Lo que se espera, tras el checkout, a que gh-stack abra la pila a cerrar desde la lista:
    // `gh stack view` y la consulta de sus PRs, que salen a la red.
    private const val OPEN_STACK_TIMEOUT_MS = 60_000L

    // ------------------------------------------------------------------ pila

    /**
     * Pila nueva. [prefill]: capas y base ya elegidas, al recrear una pila cuyas ramas se
     * borraron. Si alguna capa esta registrada en una pila sin ramas, el plan la olvida antes.
     */
    fun initStack(project: Project, prefill: LocalStack? = null) {
        val service = StackService.getInstance(project)
        val state = service.state.value
        val repository = state.repo?.let(service::repositoryFor) ?: service.repository() ?: return
        val current = repository.currentBranchName

        // gh-stack no inicia una pila desde una capa de otra, aunque tambien sea la base de
        // alguna: antes se vuelve a su trunk.
        val leaveLayerFor = when (state) {
            is StackState.Loaded -> state.snapshot.trunk.takeIf { current != null && current != it && state.snapshot.layers.any { l -> l.branch == current } }
            is StackState.InSeveralStacks -> state.layerOf?.stack?.trunk?.takeIf { state.branch == current }
            else -> null
        }
        // En una rama suelta con trabajo, lo normal es convertirla en la primera capa (base: la
        // rama por defecto). En cualquier otro caso, la base propuesta es la rama actual.
        val adopt = current?.takeIf { state is StackState.NotInStack && it !in TRUNK_NAMES }
        val layers = prefill?.branches?.joinToString(" ") ?: adopt
        val base = when {
            prefill != null -> prefill.trunk
            adopt != null -> null
            else -> current
        }
        // Tras salir de la capa, HEAD esta en su trunk: desde ahi se olvida y se vuelve.
        val from = if (leaveLayerFor != null) Position(leaveLayerFor, null) else Position(current, repository.currentRevision)

        val tracked = service.localStacks(repository)
        val suggestions = StackPlans.initSuggestions(
            repository.branches.localBranches.map { it.name }, remoteBranches(repository, preferred = "origin"), tracked,
        )
        val dialog = InitStackDialog(project, repository, layers, base, leaveLayerFor, tracked, from, suggestions)
        // show() y no showAndGet(): lo mismo en un dialogo modal, y lo que interceptan los tests.
        dialog.show()
        if (!dialog.isOK) return
        val plan = dialog.plan() ?: return
        val init = Operation(
            title = message("op.init"),
            calls = plan.calls,
            repository = repository,
            successMessage = message("op.init.done", dialog.branches.last(), dialog.base ?: message("init.base.default.short")),
            cleanup = plan.cleanup,
        )
        if (leaveLayerFor == null) {
            service.execute(init)
        } else {
            service.checkout(repository, leaveLayerFor) {
                if (repository.currentBranchName == leaveLayerFor) service.execute(init)
                else Notifier.warning(project, message("op.init"), message("init.leave.layer.failed", leaveLayerFor))
            }
        }
    }

    /**
     * Una pila cuyas ramas ya no existen: gh-stack la sigue registrando, no se puede sacar y
     * sus nombres no se pueden reutilizar. Se ofrece olvidarla o recrearla sobre otra base.
     */
    fun cleanUpStaleStack(project: Project, entry: LocalStackEntry) {
        val choice = MessageDialogBuilder.yesNoCancel(
            message("stale.title"),
            message("stale.text", describe(entry)),
        )
            .yesText(message("stale.forget"))
            .noText(message("stale.recreate"))
            .cancelText(CommonBundle.getCancelButtonText())
            .icon(Messages.getWarningIcon())
            .show(project)
        when (choice) {
            Messages.YES -> forgetStack(project, entry)
            Messages.NO -> initStack(project, prefill = entry.stack)
        }
    }

    /** Deja de seguir en local una pila sin ramas. Ni GitHub ni el arbol de trabajo se tocan. */
    fun forgetStack(project: Project, entry: LocalStackEntry) = forgetStacks(project, listOf(entry))

    /**
     * Deja de seguir en local varias pilas sin ramas (las elegidas en la lista), en una sola
     * operacion: el olvido de cada una tras el de la anterior ([forgetPlan]). Con mas de una se
     * confirma antes, con todas en la lista. Las que aun tienen ramas no se olvidan desde aqui.
     */
    fun forgetStacks(project: Project, entries: List<LocalStackEntry>) {
        val stale = entries.filter { it.isStale }.ifEmpty { return }
        val service = StackService.getInstance(project)
        val repository = service.repository() ?: return
        val plan = forgetPlan(stale, Position(repository.currentBranchName, repository.currentRevision))
            ?: return Notifier.warning(project, message("op.forget"), message("init.detached"))
        val single = stale.singleOrNull()
        if (single == null && !confirmForget(project, stale)) return
        service.execute(
            Operation(
                title = if (single != null) message("op.forget") else message("op.forget.several", stale.size),
                calls = plan.calls,
                repository = repository,
                successMessage = if (single != null) message("op.forget.done", describe(single))
                else message("op.forget.several.done", stale.size, stale.joinToString(", ", transform = ::describe)),
                cleanup = plan.cleanup,
            )
        )
    }

    /**
     * Olvidar [entries]: [StackPlans.forget] de cada una, encadenados. Cada tramo sale de [from]
     * y vuelve alli, y si se corta deshace solo lo suyo. null si no se sabe volver.
     */
    fun forgetPlan(entries: List<LocalStackEntry>, from: Position): Plan? =
        entries.map { StackPlans.forget(it.stack, from) ?: return null }.reduceOrNull { plan, next -> plan.then(next) }

    private fun confirmForget(project: Project, entries: List<LocalStackEntry>): Boolean =
        MessageDialogBuilder.okCancel(
            message("action.forget.several", entries.size),
            message("forget.several.text", entries.size, entries.joinToString("\n") { "• " + describe(it) }),
        )
            .yesText(message("action.forget.several", entries.size))
            .noText(CommonBundle.getCancelButtonText())
            .icon(Messages.getWarningIcon())
            .ask(project)

    private fun describe(entry: LocalStackEntry): String = (listOf(entry.stack.trunk) + entry.stack.branches).joinToString(" ← ")

    private fun describe(snapshot: StackSnapshot): String = (listOf(snapshot.trunk) + snapshot.layers.map { it.branch }).joinToString(" ← ")

    /**
     * *Close Stack…*: deshacer la pila, cerrar sus PRs y borrar sus ramas, en el orden de
     * [ClosePlans]. Antes del dialogo se pregunta al remoto que ramas tiene de verdad: lo que
     * git sabe en local puede estar atrasado, y borrar una rama que ya no existe haria fallar
     * el `git push --delete` entero.
     *
     * Primero `gh stack unstack`, solo. Si gh-stack sigue registrando la pila, GitHub se nego a
     * deshacerla (PRs en cola o con auto-merge) y no se cierra ni se borra nada: si no, quedaria
     * otra pila sin ramas.
     */
    fun closeStack(project: Project) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val snapshot = state.snapshot
        val name = describe(snapshot)
        service.launch {
            val remoteHeads = withBackgroundProgress(project, message("close.reading")) { readRemoteHeads(service, repository, snapshot) }
            val targets = closeTargets(service, repository, state, remoteHeads)
            val choice = withContext(Dispatchers.EDT) {
                val dialog = CloseStackDialog(project, name, targets)
                // show() y no showAndGet(): lo mismo en un dialogo modal, y lo que interceptan los tests.
                dialog.show()
                if (dialog.isOK) dialog.choice else null
            } ?: return@launch

            var unstacked = false
            service.execute(
                Operation(
                    title = message("op.close"),
                    calls = listOf(ClosePlans.unstack(choice, targets)),
                    repository = repository,
                    onSuccess = { unstacked = true },
                )
            ).join()
            if (!unstacked) return@launch

            val layers = snapshot.layers.mapTo(HashSet()) { it.branch }
            if (service.localStacks(repository).any { entry -> entry.stack.branches.any(layers::contains) }) {
                Notifier.warning(project, message("close.kept.title"), message("close.kept", name), showLog(project))
                return@launch
            }
            val rest = ClosePlans.afterUnstack(choice, targets)
            if (rest.isEmpty()) return@launch Notifier.info(project, message("op.close.done.unstacked", name))
            service.execute(
                Operation(
                    title = message("op.close"),
                    calls = rest,
                    repository = repository,
                    successMessage = message("op.close.done", name),
                )
            )
        }
    }

    /**
     * La capa desde la que se cierra [entry] desde su fila de la lista: [current] si es una capa
     * local solo de esta pila; si no, su [LocalStackEntry.checkoutTarget] si lo es. null si no
     * tiene ninguna: desde una rama que tambien es base de otra pila gh-stack no sabe cual
     * cerrar, y una que solo esta en el remoto no se saca con un checkout.
     */
    fun closeFromListTarget(entry: LocalStackEntry, current: String?): String? {
        fun own(branch: String?): String? = branch?.takeIf { it in entry.localBranches && it !in entry.sharedBranches }
        return own(current) ?: own(entry.checkoutTarget)
    }

    /**
     * *Close Stack…* en la fila de una pila de la lista. gh-stack deshace la pila de la rama
     * actual, y en la base de varias (dos pilas sobre `main`) no hay ninguna: primero el checkout
     * de una capa solo suya ([closeFromListTarget]), despues se espera a que la ventana la tenga
     * cargada y se sigue con [closeStack], con su dialogo. Si se cancela, HEAD se queda en esa
     * capa. Si no hay capa a la que ir o el checkout no se hace, solo se avisa.
     */
    fun closeFromList(project: Project, entry: LocalStackEntry) {
        val service = StackService.getInstance(project)
        val repository = service.state.value.repo?.let(service::repositoryFor) ?: service.repository() ?: return
        val name = describe(entry)
        val target = closeFromListTarget(entry, repository.currentBranchName)
        if (target == null) {
            Notifier.warning(project, message("close.title"), message("close.local.no.target", name))
            return
        }
        val close = Runnable {
            if (repository.currentBranchName != target) {
                Notifier.warning(project, message("close.title"), message("close.local.switch.failed", target, name))
                return@Runnable
            }
            service.launch {
                val loaded = withBackgroundProgress(project, message("close.local.opening", name)) { awaitStackOn(service, target) }
                if (loaded == null || loaded.snapshot.trunk != entry.stack.trunk || loaded.snapshot.layers.none { it.branch == target }) {
                    Notifier.warning(project, message("close.title"), message("close.local.not.opened", name, target), showLog(project))
                    return@launch
                }
                withContext(Dispatchers.EDT) { closeStack(project) }
            }
        }
        if (repository.currentBranchName == target) close.run() else service.checkout(repository, target, close)
    }

    /**
     * Pide un refresco y espera a que la ventana ensene lo que hay en [branch]: la pila de esa
     * rama con los datos de sus PRs ya leidos, que es lo que [closeStack] cierra. null si lo que
     * llega no es una pila o no llega a tiempo.
     */
    private suspend fun awaitStackOn(service: StackService, branch: String): StackState.Loaded? {
        service.requestRefresh()
        val state = withTimeoutOrNull(OPEN_STACK_TIMEOUT_MS) { service.state.first { it.settledOn(branch) } }
        return state as? StackState.Loaded
    }

    /** El estado ya es el de [branch]. Los que no dicen la rama (un fallo) valen: ya no hay pila que esperar. */
    private fun StackState.settledOn(branch: String): Boolean = when (this) {
        is StackState.Loaded -> snapshot.currentBranch == branch && !detailsLoading
        is StackState.NotInStack -> this.branch == branch
        is StackState.InSeveralStacks -> this.branch == branch
        StackState.Loading -> false
        else -> true
    }

    /**
     * Lo que tocaria cerrar la pila de [state]. [remoteHeads]: las ramas del remoto, leidas con
     * `git ls-remote`; sin ellas, lo que git sabe del remoto en local.
     */
    fun closeTargets(
        service: StackService,
        repository: GitRepository,
        state: StackState.Loaded,
        remoteHeads: Map<String, String>? = null,
    ): CloseTargets {
        val snapshot = state.snapshot
        val names = stackBranches(snapshot)
        val branches = repository.branches
        val local = names.mapNotNull { name ->
            branches.findLocalBranch(name)?.let(branches::getHash)?.let { name to it.asString() }
        }.toMap()
        val remote = service.stackRemote(repository, snapshot)
        val heads = remoteHeads ?: branches.remoteBranches
            .filter { it.remote.name == remote && it.nameForRemoteOperations in names }
            .mapNotNull { branch -> branches.getHash(branch)?.let { branch.nameForRemoteOperations to it.asString() } }
            .toMap()
        val otherTrunks = service.localStacks(repository).mapTo(HashSet()) { it.stack.trunk }
        return ClosePlans.targets(snapshot, state.details, remote, local, heads, otherTrunks)
    }

    private fun stackBranches(snapshot: StackSnapshot): Set<String> = snapshot.layers.mapTo(LinkedHashSet()) { it.branch } + snapshot.trunk

    /** null si no se pudo preguntar (sin red, sin remoto): entonces vale lo que git sabe en local. */
    private suspend fun readRemoteHeads(service: StackService, repository: GitRepository, snapshot: StackSnapshot): Map<String, String>? {
        val remote = service.stackRemote(repository, snapshot) ?: return null
        val result = try {
            GhCli.run(repository.root.toNioPath(), GitCommands.lsRemoteHeads(remote, stackBranches(snapshot)), tool = Tool.GIT)
        } catch (_: GhNotFoundException) {
            return null
        }
        return if (result.ok) ClosePlans.parseLsRemote(result.stdout) else null
    }

    private fun showLog(project: Project) = Notifier.action(message("notification.show.log")) { StackToolWindow.showLog(project) }

    /**
     * *Merge Up to Here…* ([upTo]: esa capa) y *Merge Stack…* (null: la mas alta que se pueda).
     * Antes del dialogo se lee como fusiona el repositorio; despues, antes de lanzar
     * `gh stack merge N`, se comprueba que N no sea tambien el numero de otra pila: gh-stack lo
     * probaria primero como pila y, con `--yes`, la fusionaria entera.
     */
    fun mergeStack(project: Project, upTo: String? = null) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val targets = MergePlans.targets(state.snapshot, state.details)
        val initial = upTo?.let(targets::candidateOf) ?: targets.candidates.lastOrNull()
            ?: return Notifier.info(project, message("merge.title"), nothingToMerge(targets))
        val github = githubOf(state) ?: return Notifier.error(project, message("merge.title"), message("details.no.github"))
        val root = repository.root.toNioPath()
        val remembered = UpstackProjectSettings.getInstance(project)
        // Lo mismo en la vista previa del dialogo y en la operacion: la label de capa final, si
        // Settings lo pide y el PR de arriba no la tiene, y el merge.
        val label = UpstackSettings.getInstance().labelBeforeMerge
        val plan = { choice: MergeChoice -> MergePlans.calls(choice, state.snapshot, state.details, github, label) }
        service.launch {
            val settings = try {
                withBackgroundProgress(project, message("merge.reading")) {
                    StackJson.parseMergeSettings(GhCli.run(root, GhCommands.mergeSettings(github, targets.trunk)).stdout)
                }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, message("merge.title"), message("state.gh.missing"))
            }
            val choice = withContext(Dispatchers.EDT) {
                val dialog = MergeStackDialog(project, state, targets, settings, remembered.mergeMethod, initial, plan)
                dialog.show()
                if (dialog.isOK) dialog.choice else null
            } ?: return@launch
            choice.method?.let { remembered.mergeMethod = it }

            val number = choice.target.number
            val check = try {
                withBackgroundProgress(project, message("merge.checking", number)) { GhCli.run(root, GhCommands.remoteStack(github, number)) }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, message("merge.title"), message("state.gh.missing"))
            }
            when (MergePlans.numberCheck(number, check)) {
                null -> return@launch Notifier.error(
                    project, message("merge.check.failed.title"), message("merge.check.failed", number) + "<br>" + Notifier.html(check.errorText),
                )
                NumberCheck.OTHER_STACK -> return@launch Notifier.warning(project, message("merge.number.taken.title"), message("merge.number.taken", number))
                NumberCheck.PULL_REQUEST, NumberCheck.SAME_MERGE -> Unit
            }

            val prs = targets.upTo(choice.target).joinToString(", ") { "#${it.number}" }
            val merge = MergePlans.call(choice)
            service.execute(
                Operation(
                    title = message("op.merge", prs),
                    calls = plan(choice),
                    repository = repository,
                    onOutput = { result ->
                        val outcome = MergePlans.outcome(result) ?: if (settings?.usesMergeQueue == true) MergeOutcome.QUEUED else MergeOutcome.MERGED
                        when (outcome) {
                            MergeOutcome.MERGED -> Notifier.info(
                                project, message("op.merge.done", prs, targets.trunk),
                                Notifier.action(message("action.sync.prune")) { syncAndPrune(project) },
                            )
                            MergeOutcome.QUEUED -> Notifier.info(project, message("op.merge.queued", prs, targets.trunk))
                            MergeOutcome.ALREADY_MERGED -> Notifier.info(project, message("op.merge.already", prs))
                        }
                    },
                    onFailure = { result ->
                        when {
                            // Fallo un paso de la label, antes del merge: la operacion paro ahi.
                            label != null && result.args != merge.args -> {
                                Notifier.error(
                                    project, message("merge.label.failed.title"),
                                    message("merge.label.failed", label.name, number) + "<br>" + Notifier.html(result.errorText),
                                    showLog(project),
                                )
                                true
                            }
                            // gh-stack sale con 3 si GitHub encontro conflictos: no es un rebase local.
                            result.exitCode == GhExit.CONFLICT -> {
                                Notifier.error(project, message("operation.failed", message("op.merge", prs)), message("merge.conflict", targets.trunk), showLog(project))
                                true
                            }
                            else -> false
                        }
                    },
                )
            )
        }
    }

    /** Por que no hay nada que fusionar: una capa lo impide desde abajo, o ya esta todo fusionado. */
    private fun nothingToMerge(targets: MergeTargets): String {
        val blocker = targets.blocker ?: return message("merge.nothing.merged")
        val layer = blocker.layer
        return message("merge.nothing.blocked", layer.pr?.let { "#${it.number} ${layer.branch}" } ?: layer.branch, mergeBlockText(blocker.reason))
    }

    /** Donde estan los PRs de la pila. Un alias de ~/.ssh/config no es un host que gh entienda. */
    fun githubOf(state: StackState.Loaded): GitHubRepo? =
        state.snapshot.layers.firstNotNullOfOrNull { layer -> layer.pr?.url?.let(GitHubRepo::fromPullRequestUrl) }
            ?: state.repo.github?.takeUnless { it.isSshAlias }

    /**
     * Tras fusionar capas en GitHub: `gh stack sync --prune` borra sus ramas locales, rebasa el
     * resto de la pila sobre el trunk y la sube.
     */
    fun syncAndPrune(project: Project) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        service.execute(
            Operation(
                title = message("op.sync.prune"),
                calls = listOf(GhCall(GhCommands.sync(prune = true), acceptsRemote = true)),
                repository = service.repositoryFor(state.repo),
                successMessage = message("op.sync.prune.done"),
            )
        )
    }

    /** Capas ya fusionadas cuya rama sigue en este repositorio: lo que borra [syncAndPrune]. */
    fun mergedWithLocalBranch(repository: GitRepository, snapshot: StackSnapshot): List<String> =
        snapshot.layers.filter { it.isMerged && repository.branches.findLocalBranch(it.branch) != null }.map { it.branch }

    fun addLayer(project: Project) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val snapshot = state.snapshot
        val top = snapshot.top ?: return Notifier.info(project, message("add.all.merged"))
        val needsTop = snapshot.currentBranch != top.branch

        // gh-stack no crea capa si la superior aun no tiene commits y se pide commitear: el
        // commit cae en esa capa. El dialogo lo avisa.
        val branches = repository.branches
        val topHash = branches.findLocalBranch(top.branch)?.let(branches::getHash)
        val parentHash = branches.findLocalBranch(snapshot.parentOf(top))?.let(branches::getHash)

        // Las del remoto de la pila primero: si una rama esta en varios, se sigue la de ese.
        val remote = remoteBranches(repository, preferred = service.stackRemote(repository, snapshot))
        val suggestions = LayerPlans.addSuggestions(
            branches.localBranches.map { it.name }, remote, snapshot, service.localStacks(repository).map { it.stack },
        )

        val dialog = AddLayerDialog(project, state, top, needsTop, topIsEmpty = topHash != null && topHash == parentHash, suggestions)
        // show() y no showAndGet(): lo mismo en un dialogo modal, y lo que interceptan los tests.
        dialog.show()
        if (!dialog.isOK) return
        val plan = dialog.plan
        service.execute(
            Operation(
                title = message("op.add"),
                calls = plan.calls,
                repository = repository,
                successMessage = message("op.add.done", dialog.branch),
                cleanup = plan.cleanup,
            )
        )
    }

    /**
     * *Publish Stack…*: capa a capa, cual queda lista para review y con que titulo y
     * descripcion salen las nuevas. Antes de abrir el dialogo se leen los commits de las capas
     * nuevas para proponerlos. [focus]: la capa desde cuyo menu se abrio.
     */
    fun publishStack(project: Project, focus: String? = null) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val snapshot = state.snapshot
        // Donde gh-stack crea los PRs.
        val github = githubOf(state)
        val fresh = snapshot.layers.filter { !it.isMerged && it.pr == null }
        service.launch {
            val proposals = try {
                withBackgroundProgress(project, message("publish.reading")) {
                    fresh.associate { layer ->
                        val log = GitCommands.log(gitRef(repository, snapshot.parentOf(layer)), layer.branch)
                        val result = GhCli.run(repository.root.toNioPath(), log, tool = Tool.GIT)
                        // Sin commits legibles se propone el nombre de la rama: el dialogo deja cambiarlo.
                        val commits = if (result.ok) PublishPlans.parseLog(result.stdout) else emptyList()
                        layer.branch to PublishPlans.proposal(layer.branch, commits)
                    }
                }
            } catch (_: GhNotFoundException) {
                emptyMap()
            }
            val layers = withContext(Dispatchers.EDT) {
                val dialog = PublishDialog(project, state, proposals, github, focus, repository.root.toNioPath())
                dialog.show()
                if (dialog.openedFile) {
                    dialog.openFile()
                    Notifier.info(project, message("pr.file.opened"))
                }
                if (dialog.isOK) dialog.layers() else null
            } ?: return@launch
            service.execute(
                Operation(
                    title = message("op.publish"),
                    calls = PublishPlans.calls(layers, github),
                    repository = repository,
                    successMessage = message("op.publish.done"),
                )
            )
        }
    }

    /**
     * Publicar una capa sin PR desde su menu, como draft o lista para review (ver
     * [PublishPlans.layerPlan]). Las de encima sin PR se quedan sin el.
     */
    fun publishLayer(project: Project, layer: StackLayer, ready: Boolean) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val snapshot = state.snapshot
        if (layer.pr != null || PublishPlans.layerBlocked(snapshot, layer)) return
        val github = githubOf(state)
        val checkouts = Checkouts.of(repository.root.toNioPath(), repository.currentBranchName)
        service.launch {
            val proposal = try {
                withBackgroundProgress(project, message("publish.reading")) {
                    val log = GitCommands.log(gitRef(repository, snapshot.parentOf(layer)), layer.branch)
                    val result = GhCli.run(repository.root.toNioPath(), log, tool = Tool.GIT)
                    PublishPlans.proposal(layer.branch, if (result.ok) PublishPlans.parseLog(result.stdout) else emptyList())
                }
            } catch (_: GhNotFoundException) {
                PublishPlans.proposal(layer.branch, emptyList())
            }
            val text = withContext(Dispatchers.EDT) {
                val dialog = PublishLayerDialog(project, snapshot, layer, proposal, ready, github, checkouts, repository.root.toNioPath())
                // show() y no showAndGet(): lo mismo en un dialogo modal, y lo que interceptan los tests.
                dialog.show()
                if (dialog.openedFile) {
                    dialog.openFile()
                    Notifier.info(project, message("pr.file.opened"))
                }
                if (dialog.isOK) dialog.text else null
            } ?: return@launch
            val plan = PublishPlans.layerPlan(snapshot, layer, text, ready, github, checkouts)
            service.execute(
                Operation(
                    title = message("op.publish.layer", layer.branch),
                    calls = plan.calls,
                    repository = repository,
                    successMessage = message(if (ready) "op.publish.layer.ready" else "op.publish.layer.draft", layer.branch),
                    cleanup = plan.cleanup,
                )
            )
        }
    }

    /** Una rama como la entiende git: la local o, si solo esta en un remoto, `remoto/rama`. */
    private fun gitRef(repository: GitRepository, branch: String): String {
        val branches = repository.branches
        if (branches.findLocalBranch(branch) != null) return branch
        return branches.remoteBranches.firstOrNull { it.nameForRemoteOperations == branch }?.name ?: branch
    }

    fun publish(project: Project, ready: Boolean) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val asReady = if (ready) confirmReady(project, state) ?: return else false
        service.execute(
            Operation(
                title = message(if (asReady) "op.publish.ready" else "op.publish.draft"),
                calls = listOf(GhCall(GhCommands.submit(asReady), acceptsRemote = true)),
                repository = repository,
                successMessage = message(if (asReady) "op.publish.ready.done" else "op.publish.draft.done"),
            )
        )
    }

    /**
     * `--open` marca listos TODOS los PRs de la pila, tambien los drafts que ya existian.
     * Antes de hacerlo se ensena exactamente cuales cambian. true: listos; false: publicar
     * como drafts; null: cancelado.
     */
    private fun confirmReady(project: Project, state: StackState.Loaded): Boolean? {
        val active = state.snapshot.layers.filter { !it.isMerged }
        val created = active.filter { it.pr == null }.map { it.branch }
        val drafts = active.filter { state.detailsOf(it)?.isDraft == true }.map(::describe)
        val unknown = active.filter { it.pr != null && state.detailsOf(it) == null }.map(::describe)
        val text = buildString {
            append(message("publish.ready.intro"))
            if (created.isNotEmpty()) append("\n\n").append(message("publish.ready.new", created.joinToString(", ")))
            if (drafts.isNotEmpty()) append("\n\n").append(message("publish.ready.drafts", drafts.joinToString(", ")))
            if (unknown.isNotEmpty()) append("\n\n").append(message("publish.ready.unknown", unknown.joinToString(", ")))
            if (created.isEmpty() && drafts.isEmpty() && unknown.isEmpty()) append("\n\n").append(message("publish.ready.nothing"))
        }
        val choice = MessageDialogBuilder.yesNoCancel(message("publish.ready.title"), text)
            .yesText(message("publish.ready.yes"))
            .noText(message("publish.ready.no"))
            .cancelText(CommonBundle.getCancelButtonText())
            .icon(Messages.getQuestionIcon())
            .show(project)
        return when (choice) {
            Messages.YES -> true
            Messages.NO -> false
            else -> null
        }
    }

    private fun describe(layer: StackLayer): String = "#${layer.pr?.number} ${layer.branch}"

    fun sync(project: Project) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        service.execute(
            Operation(
                title = message("op.sync"),
                calls = listOf(GhCall(GhCommands.sync(), acceptsRemote = true)),
                repository = service.repositoryFor(state.repo),
                successMessage = message("op.sync.done"),
            )
        )
    }

    /** Lleva a las capas de encima lo que cambio en [from] (`gh stack rebase --upstack --no-trunk`). */
    fun rebaseUpstack(project: Project, from: String) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        service.rebaseUpstackFrom(repository, from)
    }

    /**
     * `gh stack checkout`: si la pila solo existe en GitHub, gh-stack la trae y la registra.
     * [label]: como se nombra en el progreso; un PR, por su numero y no por su URL.
     */
    fun checkoutStack(project: Project, target: String, repository: GitRepository? = null, label: String = target) {
        StackService.getInstance(project).execute(
            Operation(
                title = message("op.checkout.stack", label),
                calls = listOf(GhCall(GhCommands.checkout(target))),
                repository = repository,
                onSuccess = { withContext(Dispatchers.EDT) { StackToolWindow.show(project) } },
            )
        )
    }

    fun checkoutStackByInput(project: Project) {
        val input = Messages.showInputDialog(project, message("checkout.prompt"), message("checkout.title"), null)
            ?.trim().orEmpty()
        if (input.isNotEmpty()) checkoutStack(project, input)
    }

    fun installExtension(project: Project): Job =
        StackService.getInstance(project).execute(
            Operation(
                title = message("op.install"),
                calls = listOf(GhCall(GhCommands.installExtension())),
                workDir = Path.of(System.getProperty("user.home")),
                successMessage = message("op.install.done"),
            )
        )

    /** *Log In*: `gh auth login --web` en [host], con el codigo en un dialogo (ver [LoginDialog]). true si hay sesion. */
    fun logIn(project: Project, host: String): Boolean = LoginDialog.logIn(project, host)

    // ------------------------------------------------------------------ capas sin rama

    /** Recrea las ramas de [missing], de la pila en pantalla (ver StackPlans.restoreLayers). */
    fun restoreBranches(project: Project, missing: List<MissingBranch>) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        service.restoreBranches(missing, service.repositoryFor(state.repo))
    }

    /**
     * Sacar de la pila una capa sin rama. gh-stack v0.1.1 solo saca capas con `gh stack modify`,
     * que es una pantalla interactiva de la terminal y no abre la pila mientras a una capa le falte
     * la rama (*failed to check linearity*) ni si alguna diverge de la de debajo. Se recupera la
     * rama, se copia el comando y la banda de la ventana guia el resto hasta que la capa sale.
     */
    fun removeFromStack(project: Project, missing: MissingBranch) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        // La de arriba sin PR sale sin modify, y sin recuperar nada.
        val layer = state.snapshot.layers.firstOrNull { it.branch == missing.branch }
        if (layer != null && LayerPlans.dropBlock(state.snapshot, layer) == null) return deleteLayer(project, layer)
        val above = state.snapshot.layers.dropWhile { it.branch != missing.branch }.drop(1).filter { !it.isMerged }
        val confirmed = MessageDialogBuilder.okCancel(
            message("remove.title", missing.branch),
            message(
                "remove.text", missing.branch, Helps.restoreSource(missing), missing.parent,
                above.joinToString(", ") { it.branch }.ifEmpty { message("remove.none.above") },
            ),
        )
            .yesText(message("remove.confirm"))
            .noText(CommonBundle.getCancelButtonText())
            .icon(Messages.getInformationIcon())
            .ask(project)
        if (!confirmed) return
        copyModify()
        service.restoreBranches(listOf(missing), repository, forRemoval = true)
    }

    /**
     * Borrar la capa de arriba, sin PR (ver [LayerPlans.drop]). Que ramas hay en el remoto se mira
     * con lo que git sabe en local: borrarla alli es lo ultimo, asi que si falla, la pila ya esta bien.
     */
    fun deleteLayer(project: Project, layer: StackLayer) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val snapshot = state.snapshot
        if (LayerPlans.dropBlock(snapshot, layer) != null) return
        val branches = repository.branches
        val exists = branches.findLocalBranch(layer.branch) != null
        val remote = service.stackRemote(repository, snapshot)?.takeIf { name ->
            branches.remoteBranches.any { it.remote.name == name && it.nameForRemoteOperations == layer.branch }
        }
        val dialog = DeleteLayerDialog(project, snapshot, layer, Checkouts.of(repository.root.toNioPath(), repository.currentBranchName), exists, remote)
        // show() y no showAndGet(): lo mismo en un dialogo modal, y lo que interceptan los tests.
        dialog.show()
        if (!dialog.isOK) return
        val plan = dialog.plan
        service.execute(
            Operation(
                title = message("op.delete.layer", layer.branch),
                calls = plan.calls,
                repository = repository,
                successMessage = message("op.delete.layer.done", layer.branch, snapshot.parentOf(layer)),
                cleanup = plan.cleanup,
            )
        )
    }

    /**
     * Donde esta la rama de [layer] fuera de aqui: en el remoto de la pila (segun lo que git sabe en
     * local) y en que repositorio de GitHub. De eso depende si renombrarla toca GitHub.
     */
    class RenameTarget(val remoteName: String?, val onRemote: Boolean, val github: GitHubRepo?) {
        val remote: RemoteRename? get() = if (onRemote && remoteName != null && github != null) RemoteRename(remoteName, github) else null
    }

    fun renameTarget(service: StackService, repository: GitRepository, snapshot: StackSnapshot, layer: StackLayer): RenameTarget {
        val remoteName = service.stackRemote(repository, snapshot)
        val onRemote = remoteName != null &&
            repository.branches.remoteBranches.any { it.remote.name == remoteName && it.nameForRemoteOperations == layer.branch }
        val github = repository.remotes.firstOrNull { it.name == remoteName }?.urls?.firstNotNullOfOrNull(GitHubRepo::fromRemoteUrl)
        return RenameTarget(remoteName, onRemote, github)
    }

    fun renameBlock(service: StackService, state: StackState.Loaded, layer: StackLayer): RenameBlock? {
        val repository = service.repositoryFor(state.repo) ?: return RenameBlock.NO_GITHUB
        val target = renameTarget(service, repository, state.snapshot, layer)
        return LayerPlans.renameBlock(state.snapshot, layer, target.onRemote, target.github)
    }

    /** Renombrar la rama de una capa sin PR (ver [LayerPlans.rename]). */
    fun renameBranch(project: Project, layer: StackLayer) {
        val service = StackService.getInstance(project)
        val state = service.state.value as? StackState.Loaded ?: return
        val repository = service.repositoryFor(state.repo) ?: return
        val snapshot = state.snapshot
        val target = renameTarget(service, repository, snapshot, layer)
        if (LayerPlans.renameBlock(snapshot, layer, target.onRemote, target.github) != null) return
        val branches = repository.branches
        val taken = branches.localBranches.mapTo(HashSet()) { it.name } +
            branches.remoteBranches.filter { it.remote.name == target.remoteName }.map { it.nameForRemoteOperations }
        val dialog = RenameBranchDialog(project, snapshot, layer, Checkouts.of(repository.root.toNioPath(), repository.currentBranchName), target.remote, taken)
        // show() y no showAndGet(): lo mismo en un dialogo modal, y lo que interceptan los tests.
        dialog.show()
        if (!dialog.isOK) return
        val plan = dialog.plan
        service.execute(
            Operation(
                title = message("op.rename", layer.branch),
                calls = plan.calls,
                repository = repository,
                successMessage = message("op.rename.done", layer.branch, dialog.newName),
                cleanup = plan.cleanup,
            )
        )
    }

    /** `gh stack modify`, al portapapeles: solo se puede usar en la terminal. */
    fun copyModify() = CopyPasteManager.getInstance().setContents(StringSelection(Help.gh(GhCommands.modify())))

    // ------------------------------------------------------------------ un PR

    fun setDraft(project: Project, target: PrTarget, draft: Boolean) {
        val args = if (draft) GhCommands.markDraft(target.url) else GhCommands.markReady(target.url)
        executeOnPr(
            project, target,
            title = message(if (draft) "op.draft" else "op.ready", target.number),
            calls = listOf(GhCall(args)),
            success = message(if (draft) "op.draft.done" else "op.ready.done", target.number),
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
                withBackgroundProgress(project, message("title.reading", target.number)) {
                    val result = GhCli.run(workDirFor(service, target), GhCommands.prBody(target.url))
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
                title = message("op.title", target.number),
                calls = listOf(GhCall(newBody?.let { GhCommands.editPr(target.url, null, newTitle, it) } ?: GhCommands.editTitle(target.url, newTitle))),
                success = message("op.title.done", target.number, newTitle),
            )
        }
    }

    fun editLabels(project: Project, target: PrTarget) {
        val service = StackService.getInstance(project)
        val workDir = workDirFor(service, target)
        service.launch {
            val (all, applied) = try {
                withBackgroundProgress(project, message("labels.loading", target.number)) {
                    coroutineScope {
                        val all = async { GhReads.getInstance(project).readKept(workDir, GhCommands.repoLabels(target.github)) }
                        val applied = async { GhCli.run(workDir, GhCommands.prLabels(target.url)) }
                        all.await() to applied.await()
                    }
                }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, message("labels.error"), message("state.gh.missing"))
            }
            listOf(all, applied).firstOrNull { !it.ok }?.let { failed ->
                return@launch Notifier.error(project, message("labels.error"), Notifier.html(failed.errorText))
            }
            val current = StackJson.parsePrLabelNames(applied.stdout)
            val selected = withContext(Dispatchers.EDT) {
                val dialog = LabelsDialog(project, target.url, target.number, StackJson.parseRepoLabels(all.stdout), current)
                if (dialog.showAndGet()) dialog.selectedLabels() else null
            } ?: return@launch
            val toAdd = selected - current
            val toRemove = current - selected
            if (toAdd.isEmpty() && toRemove.isEmpty()) return@launch
            executeOnPr(
                project, target,
                title = message("op.labels", target.number),
                calls = listOf(GhCall(GhCommands.editLabels(target.url, toAdd, toRemove))),
                success = message("op.labels.done", target.number),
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
                    withBackgroundProgress(project, message("labels.loading", target.number)) {
                        GhCli.run(workDirFor(service, target), GhCommands.prLabels(target.url))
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
                    title = message("op.final.remove", label, target.number),
                    calls = listOf(GhCall(GhCommands.editLabels(target.url, emptyList(), listOf(label)))),
                    success = message("op.final.removed", label, target.number),
                )
                return@launch
            }

            val others = otherFinalLayers(target, label)
            val calls = FinalLabelPlans.mark(target.url, others, label, target.github)
            val success = if (others.isEmpty()) message("op.final.added", label, target.number)
            else message("op.final.moved", label, target.number, others.joinToString(", ") { "#${it.pr?.number}" })
            val title = message("op.final.add", label, target.number)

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
        checkoutStack(project, target.url, repository, label = "#${target.number}")
    }

    /**
     * El PR de la capa apunta a otra rama que la de debajo ([base]): se le pone esa. Solo
     * cambia este PR; el aviso dice cual tenia, por si era la buena.
     */
    fun changeBase(project: Project, target: PrTarget, base: String) {
        val previous = target.details?.baseRef.orEmpty()
        executeOnPr(
            project, target,
            title = message("op.base", target.number, base),
            calls = listOf(GhCall(GhCommands.editBase(target.url, base))),
            success = message("op.base.done", target.number, base, previous),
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
        val branch = gitRef(repository, layer.branch)
        val parent = gitRef(repository, selection.state.snapshot.parentOf(layer))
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
        return ChecksRead.Failed(result.errorText.ifEmpty { "exit code ${result.exitCode}" })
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
    fun rerunFailed(project: Project, target: PrTarget, check: PrCheck, done: (RerunOutcome) -> Unit) {
        val run = check.run ?: return done(RerunOutcome.NotRun)
        val workflow = check.workflow.ifEmpty { check.name }
        askRun(project, target, GhCommands.rerunFailed(run), message("op.rerun", workflow), message("op.rerun.done", workflow, target.number), done)
    }

    /** *Re-run This Job*: only the job [job] of [check], as [rerunFailed]. */
    fun rerunJob(project: Project, target: PrTarget, check: PrCheck, job: Long, done: (RerunOutcome) -> Unit) {
        val run = check.run ?: return done(RerunOutcome.NotRun)
        askRun(
            project, target, GhCommands.rerunJob(run, job),
            message("op.rerun.job", check.name), message("op.rerun.job.done", check.name, target.number), done,
        )
    }

    /** *Stop the Run*: the jobs of the run of [check] that have not ended, as [rerunFailed]. */
    fun stopRun(project: Project, target: PrTarget, check: PrCheck, done: (RerunOutcome) -> Unit) {
        val run = check.run ?: return done(RerunOutcome.NotRun)
        val workflow = check.workflow.ifEmpty { check.name }
        askRun(project, target, GhCommands.cancelRun(run), message("op.run.stop", workflow), message("op.run.stop.done", workflow, target.number), done)
    }

    private fun askRun(project: Project, target: PrTarget, args: List<String>, title: String, success: String, done: (RerunOutcome) -> Unit) {
        val service = StackService.getInstance(project)
        val reported = AtomicBoolean(false)
        val report = { outcome: RerunOutcome -> if (reported.compareAndSet(false, true)) done(outcome) }
        val job = service.execute(
            Operation(
                title = title,
                calls = listOf(GhCall(args)),
                repository = target.selection?.state?.repo?.let(service::repositoryFor) ?: service.repositoryFor(target.github),
                workDir = workDirFor(service, target),
                successMessage = success,
                onSuccess = { report(RerunOutcome.Requested) },
                onFailure = { result ->
                    report(RerunOutcome.Refused(result.errorText.ifEmpty { "exit code ${result.exitCode}" }))
                    !result.needsLogin
                },
            )
        )
        // Otra escritura en marcha, o sin gh: no se ejecuto nada y el aviso ya dice por que.
        job.invokeOnCompletion { report(RerunOutcome.NotRun) }
    }

    /**
     * Marks the review conversation [threadId] of [target] as resolved on GitHub ([resolved] false:
     * opens it again), through the write queue. [location] (`path:lines`) names it; [done] gets how
     * it ended.
     */
    fun setThreadResolved(project: Project, target: PrTarget, threadId: String, resolved: Boolean, location: String, done: (ResolveOutcome) -> Unit) {
        val service = StackService.getInstance(project)
        val reported = AtomicBoolean(false)
        val report = { outcome: ResolveOutcome -> if (reported.compareAndSet(false, true)) done(outcome) }
        val job = service.execute(
            Operation(
                title = message(if (resolved) "op.resolve.thread" else "op.unresolve.thread", location),
                calls = listOf(GhCall(GhCommands.setThreadResolved(target.github, threadId, resolved))),
                repository = target.selection?.state?.repo?.let(service::repositoryFor) ?: service.repositoryFor(target.github),
                workDir = workDirFor(service, target),
                onSuccess = { report(ResolveOutcome.Done) },
                onFailure = { result ->
                    report(ResolveOutcome.Refused(result.errorText.ifEmpty { "exit code ${result.exitCode}" }))
                    !result.needsLogin
                },
            )
        )
        // Otra escritura en marcha, o sin gh: no se ejecuto nada y el aviso ya dice por que.
        job.invokeOnCompletion { report(ResolveOutcome.NotRun) }
    }

    /**
     * A write asked from the page of [target] (a comment, a review, its reviewers…), through the write queue. As
     * [setThreadResolved]: [done] gets how it ended, once, and the page says why GitHub refused it.
     */
    fun writeFromPage(project: Project, target: PrTarget, title: String, args: List<String>, done: (ResolveOutcome) -> Unit) {
        val service = StackService.getInstance(project)
        val reported = AtomicBoolean(false)
        val report = { outcome: ResolveOutcome -> if (reported.compareAndSet(false, true)) done(outcome) }
        val job = service.execute(
            Operation(
                title = title,
                calls = listOf(GhCall(args)),
                repository = service.repositoryFor(target.github),
                workDir = workDirFor(service, target),
                onSuccess = { report(ResolveOutcome.Done) },
                onFailure = { result ->
                    report(ResolveOutcome.Refused(result.errorText.ifEmpty { "exit code ${result.exitCode}" }))
                    !result.needsLogin
                },
            )
        )
        job.invokeOnCompletion { report(ResolveOutcome.NotRun) }
    }

    internal fun executeOnPr(
        project: Project,
        target: PrTarget,
        title: String,
        calls: List<GhCall>,
        success: String,
        onFailure: ((GhResult) -> Boolean)? = null,
    ) {
        val service = StackService.getInstance(project)
        val component = target.pullRequestsComponent
        service.execute(
            Operation(
                title = title,
                calls = calls,
                repository = target.selection?.state?.repo?.let(service::repositoryFor) ?: service.repositoryFor(target.github),
                successMessage = success,
                onSuccess = if (component != null || target.onListChanged != null) {
                    { withContext(Dispatchers.EDT) { component?.let(PullRequestsViews::reload); target.onListChanged?.invoke() } }
                } else null,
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

    /** Por nombre corto (`feat/a`), el remoto que tiene cada rama; si esta en varios, cuenta [preferred]. */
    private fun remoteBranches(repository: GitRepository, preferred: String?): Map<String, String> =
        repository.branches.remoteBranches
            .filter { it.nameForRemoteOperations != "HEAD" }
            .sortedBy { it.remote.name != preferred }
            .distinctBy { it.nameForRemoteOperations }
            .associate { it.nameForRemoteOperations to it.remote.name }
}
