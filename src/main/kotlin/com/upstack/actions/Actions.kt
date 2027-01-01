package com.upstack.actions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.intellij.openapi.application.EDT
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.TooltipDescriptionProvider
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.GitCommands
import com.upstack.gh.RebaseScope
import com.upstack.settings.UpstackConfigurable
import com.upstack.settings.UpstackProjectSettings
import com.upstack.settings.UpstackSettings
import com.upstack.stack.Checkouts
import com.upstack.stack.ChecksState
import com.upstack.stack.CloseChoice
import com.upstack.stack.ClosePlans
import com.upstack.stack.DropBlock
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueMemory
import com.upstack.stack.LayerPlans
import com.upstack.stack.LocalStackEntry
import com.upstack.stack.MergePlans
import com.upstack.stack.MissingBranch
import com.upstack.stack.Position
import com.upstack.stack.PrState
import com.upstack.stack.PrText
import com.upstack.stack.PublishPlans
import com.upstack.stack.PullRequestState
import com.upstack.stack.RenameBlock
import com.upstack.stack.StackLayer
import com.upstack.stack.StackPlans
import com.upstack.stack.StackService
import com.upstack.stack.StackSnapshot
import com.upstack.stack.StackState
import com.upstack.stack.repo
import com.upstack.ui.DeleteLayerDialog
import com.upstack.ui.GitHubLinks
import com.upstack.ui.Help
import com.upstack.ui.Helps
import com.upstack.ui.IssueProperties
import com.upstack.ui.NewIssue
import com.upstack.ui.PageTab
import com.upstack.ui.mergeBlockText
import com.upstack.ui.showHelp
import java.awt.datatransfer.StringSelection
import javax.swing.Icon

/**
 * Base de todas las acciones. [TooltipDescriptionProvider]: sin el, el tooltip de la barra
 * de herramientas ensena solo el nombre, no la descripcion.
 */
internal abstract class UpstackAction(icon: Icon? = null) : DumbAwareAction(), TooltipDescriptionProvider {

    init {
        if (icon != null) templatePresentation.icon = icon
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    /** El estado de la accion y, si se ve, su ayuda: que hace y que comandos ejecuta. */
    final override fun update(e: AnActionEvent) {
        updateState(e)
        if (!e.presentation.isVisible) return
        val help = help(e)
        val off = if (e.presentation.isEnabled) null else offNow(e.project) ?: whyOff(e)
        e.presentation.showHelp(if (off == null) help else Help(help.text, help.commands, off))
    }

    /** Why it is off when it is not for what turns everything off ([offNow]). null if the [help] already says it. */
    protected open fun whyOff(e: AnActionEvent): String? = null

    protected open fun updateState(e: AnActionEvent) = Unit

    /** Por defecto, la descripcion del bundle y los [commands]. */
    protected open fun help(e: AnActionEvent): Help = Help(templatePresentation.description.orEmpty(), commands(e))

    /** Lo que se ejecuta, como en la terminal, con los datos del sitio desde donde se abre. */
    protected open fun commands(e: AnActionEvent): List<String> = emptyList()

    /** Hay una escritura en curso. No crea el servicio si nadie lo ha usado todavia. */
    protected fun busy(project: Project?): Boolean =
        project?.getServiceIfCreated(StackService::class.java)?.running?.value != null
}

/** What turns off every action that writes: another one that runs, or a rebase stopped halfway. */
internal fun offNow(project: Project?): String? {
    val service = project?.getServiceIfCreated(StackService::class.java) ?: return null
    service.running.value?.let { return message("off.running", it) }
    return if (service.state.value.repo?.stackRebaseInProgress == true) message("off.rebasing") else null
}

/** Why there is no stack to act on; null when there is one with layers to merge. */
private fun offWithoutStack(state: StackState?): String? = when (state) {
    null, StackState.Loading -> message("off.loading")
    StackState.NoRepository -> message("off.no.repository")
    StackState.GhMissing -> message("state.gh.missing")
    StackState.ExtensionMissing -> message("off.no.extension")
    is StackState.NotInStack, is StackState.InSeveralStacks -> message("off.no.stack")
    is StackState.Failed -> message("off.failed")
    is StackState.Loaded -> when {
        state.listShown -> message("off.list.shown")
        state.snapshot.layers.all { it.isMerged } -> message("off.all.merged")
        else -> null
    }
}

// ---------------------------------------------------------------------- barra de Stacks

/** Accion de la barra: depende del estado de la pila y espera a que acabe la escritura en curso. */
internal abstract class ToolbarAction(icon: Icon) : UpstackAction(icon) {

    override fun updateState(e: AnActionEvent) {
        val project = e.project
        val state = project?.getServiceIfCreated(StackService::class.java)?.state?.value
        e.presentation.isEnabled = state != null && !busy(project) && isEnabled(state)
    }

    protected abstract fun isEnabled(state: StackState): Boolean

    override fun whyOff(e: AnActionEvent): String? = offWithoutStack(e.project?.getServiceIfCreated(StackService::class.java)?.state?.value)

    protected fun loaded(e: AnActionEvent): StackState.Loaded? =
        e.project?.getServiceIfCreated(StackService::class.java)?.state?.value as? StackState.Loaded

    /** La pila cuyas capas ensena la ventana: con la lista de pilas delante, ninguna. */
    protected fun shown(state: StackState): StackState.Loaded? = (state as? StackState.Loaded)?.takeUnless { it.listShown }

    protected fun hasActiveLayers(state: StackState): Boolean =
        shown(state)?.snapshot?.layers?.any { !it.isMerged } == true
}

/** De las capas a la lista de pilas, sin cambiar de rama. Doble clic en la pila la vuelve a abrir. */
internal class ShowStackListAction : ToolbarAction(AllIcons.Actions.Back) {
    override fun isEnabled(state: StackState): Boolean = shown(state)?.hasStackList == true
    override fun whyOff(e: AnActionEvent): String = message("off.no.list")
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { StackService.getInstance(it).showStackList() }
    }
}

internal class RefreshAction : ToolbarAction(AllIcons.Actions.Refresh) {
    override fun isEnabled(state: StackState): Boolean = true
    override fun help(e: AnActionEvent): Help = Helps.refresh()
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { StackService.getInstance(it).requestRefresh() }
    }
}

/** *New Issue…*, from anywhere: with *Find Action* or with a key of one's own. */
/** The repository on GitHub that is being worked in. */
private fun repo(e: AnActionEvent): GitHubRepo? = e.project?.let(StackService::getInstance)?.let { service -> service.repository()?.let(service::githubOf) }?.takeUnless { it.isSshAlias }

internal class NewIssueAction : UpstackAction(AllIcons.General.Add) {
    override fun help(e: AnActionEvent): Help = NewIssue.help()
    override fun updateState(e: AnActionEvent) { e.presentation.isEnabledAndVisible = repo(e) != null }
    override fun actionPerformed(e: AnActionEvent) { NewIssue.start(e.project ?: return, repo(e) ?: return) }
}

/** An issue by its number or its words, from anywhere: with Double Shift, as any action. */
internal class GoToIssueAction : UpstackAction(AllIcons.Actions.Search) {
    override fun help(e: AnActionEvent): Help = Help(message("help.issue.go"))
    override fun updateState(e: AnActionEvent) { e.presentation.isEnabledAndVisible = repo(e) != null }
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val properties = IssueProperties(project, repo(e) ?: return) { Notifier.error(project, message("issue.go"), Notifier.html(it)) }
        IssueMemory.getInstance(project).scope.launch {
            val one = properties.issues(message("issue.go"), single = true, except = emptySet(), commandOf = null)?.singleOrNull() ?: return@launch
            withContext(Dispatchers.EDT) { GitHubLinks.open(project, one.url) }
        }
    }
}

internal class InitStackAction : ToolbarAction(AllIcons.General.Add) {
    // Siempre que haya repositorio: una pila nueva puede partir de cualquier rama, tambien
    // estando ya dentro de otra pila.
    override fun isEnabled(state: StackState): Boolean = state.repo != null
    override fun help(e: AnActionEvent): Help = Helps.initStack()
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let(StackFlows::initStack)
    }
}

/** Siempre encima de la capa superior: si no es la rama actual, antes `gh stack top`. */
internal class AddLayerAction : ToolbarAction(AllIcons.Vcs.Branch) {
    override fun isEnabled(state: StackState): Boolean = hasActiveLayers(state)
    override fun commands(e: AnActionEvent): List<String> {
        val snapshot = loaded(e)?.snapshot
        val needsTop = snapshot?.top?.let { it.branch != snapshot.currentBranch } == true
        return listOfNotNull(
            "git branch --track BRANCH REMOTE/BRANCH",
            Help.gh(GhCommands.top()).takeIf { needsTop },
            "gh stack add [-A | -u] [-m MESSAGE] BRANCH",
        )
    }
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let(StackFlows::addLayer)
    }
}

/** Con una capa seleccionada en la ventana, el dialogo pone el foco en ella. */
internal class PublishStackAction : ToolbarAction(AllIcons.Actions.Upload) {
    override fun isEnabled(state: StackState): Boolean = hasActiveLayers(state)
    override fun commands(e: AnActionEvent): List<String> = listOf(
        Help.gh(GhCommands.submit(ready = false)),
        "gh pr edit BRANCH --title TITLE --body BODY",
        "gh pr ready PR",
        "gh pr ready PR --undo",
    )
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        StackFlows.publishStack(project, focus = e.getData(StackDataKeys.LAYER)?.layer?.branch)
    }
}

internal class PublishDraftAction : ToolbarAction(AllIcons.Vcs.Push) {
    override fun isEnabled(state: StackState): Boolean = hasActiveLayers(state)
    override fun commands(e: AnActionEvent): List<String> = listOf(Help.gh(GhCommands.submit(ready = false)))
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { StackFlows.publish(it, ready = false) }
    }
}

internal class PublishReadyAction : ToolbarAction(AllIcons.General.InspectionsOK) {
    override fun isEnabled(state: StackState): Boolean = hasActiveLayers(state)
    override fun commands(e: AnActionEvent): List<String> = listOf(Help.gh(GhCommands.submit(ready = true)))
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { StackFlows.publish(it, ready = true) }
    }
}

internal class SyncAction : ToolbarAction(AllIcons.Actions.CheckOut) {
    override fun isEnabled(state: StackState): Boolean = hasActiveLayers(state)
    override fun commands(e: AnActionEvent): List<String> = listOf(Help.gh(GhCommands.sync()))
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let(StackFlows::sync)
    }
}

/** El desplegable *Rebase* de la barra. Cada alcance es una accion (ver [RebaseScopeAction]). */
internal class RebaseGroup : DefaultActionGroup(), TooltipDescriptionProvider {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val service = project?.getServiceIfCreated(StackService::class.java)
        val state = (service?.state?.value as? StackState.Loaded)?.takeUnless { it.listShown }
        e.presentation.isEnabled = state != null && service.running.value == null &&
            !state.repo.stackRebaseInProgress && state.snapshot.layers.any { !it.isMerged }
        val off = if (e.presentation.isEnabled) null else offNow(project) ?: offWithoutStack(service?.state?.value)
        e.presentation.showHelp(Help(templatePresentation.description.orEmpty(), listOf("gh stack rebase [--upstack | --downstack] [--no-trunk]"), off))
    }
}

/**
 * Un alcance de `gh stack rebase`. Con un rebase parado a medias no se ofrece: gh-stack solo
 * acepta `--continue` o `--abort`. El texto nombra las ramas a las que afecta.
 */
internal abstract class RebaseScopeAction(icon: Icon, private val scope: RebaseScope) : ToolbarAction(icon) {

    override fun updateState(e: AnActionEvent) {
        super.updateState(e)
        e.presentation.text = loaded(e)?.snapshot?.let(::text) ?: templateText
    }

    override fun commands(e: AnActionEvent): List<String> = listOf(Help.gh(GhCommands.rebase(scope)))

    override fun isEnabled(state: StackState): Boolean =
        shown(state)?.let { !it.repo.stackRebaseInProgress && hasActiveLayers(it) && appliesTo(it.snapshot) } == true

    protected open fun appliesTo(snapshot: StackSnapshot): Boolean = true

    override fun whyOff(e: AnActionEvent): String? = super.whyOff(e) ?: message("off.no.current.layer")

    protected open fun text(snapshot: StackSnapshot): String? = null

    /** La capa actual, si es una capa activa: `--upstack` y `--downstack` parten de ella. */
    protected fun currentLayer(snapshot: StackSnapshot): StackLayer? = snapshot.current?.takeIf { !it.isMerged }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val service = StackService.getInstance(project)
        val repository = (service.state.value as? StackState.Loaded)?.repo?.let(service::repositoryFor) ?: return
        service.rebase(scope, repository)
    }
}

internal class RebaseUpstackAction : RebaseScopeAction(AllIcons.Actions.MoveUp, RebaseScope.UPSTACK) {
    override fun appliesTo(snapshot: StackSnapshot): Boolean = currentLayer(snapshot) != null
    override fun text(snapshot: StackSnapshot): String? =
        currentLayer(snapshot)?.let { message("action.rebase.upstack.from", it.branch) }
}

internal class RebaseAction : RebaseScopeAction(AllIcons.Vcs.Merge, RebaseScope.STACK) {
    override fun text(snapshot: StackSnapshot): String = message("action.rebase.stack.onto", snapshot.trunk)
}

internal class RebaseDownstackAction : RebaseScopeAction(AllIcons.Actions.MoveDown, RebaseScope.DOWNSTACK) {
    override fun appliesTo(snapshot: StackSnapshot): Boolean = currentLayer(snapshot) != null
    override fun text(snapshot: StackSnapshot): String? =
        currentLayer(snapshot)?.let { message("action.rebase.downstack.to", snapshot.trunk, it.branch) }
}

internal class RebaseLayersAction : RebaseScopeAction(AllIcons.Vcs.Branch, RebaseScope.LAYERS)

/**
 * Cerrar la pila entera: deshacerla, cerrar sus PRs y borrar sus ramas (ver
 * StackFlows.closeStack). La ayuda ensena lo que se haria con las opciones por defecto, con
 * lo que git sabe del remoto en local; el dialogo lo pregunta al remoto antes de abrirse.
 */
internal class CloseStackAction : ToolbarAction(AllIcons.Actions.Cancel) {

    // Con un rebase parado a medias no: las ramas estan a medio reescribir.
    override fun isEnabled(state: StackState): Boolean = shown(state)?.repo?.stackRebaseInProgress == false

    override fun commands(e: AnActionEvent): List<String> {
        val state = loaded(e) ?: return listOf(Help.gh(GhCommands.unstack()))
        val service = e.project?.getServiceIfCreated(StackService::class.java) ?: return emptyList()
        val repository = service.repositoryFor(state.repo) ?: return emptyList()
        val targets = StackFlows.closeTargets(service, repository, state)
        return Help.of(ClosePlans.calls(CloseChoice.defaults(targets), targets))
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let(StackFlows::closeStack)
    }
}

/**
 * Fusionar la pila hasta su capa mas alta que se pueda (ver StackFlows.mergeStack). El dialogo
 * deja elegir otra mas abajo.
 */
internal class MergeStackAction : ToolbarAction(AllIcons.Vcs.Merge) {

    override fun isEnabled(state: StackState): Boolean =
        shown(state)?.let { !it.repo.stackRebaseInProgress && MergePlans.targets(it.snapshot, it.details).candidates.isNotEmpty() } == true

    override fun whyOff(e: AnActionEvent): String? = super.whyOff(e) ?: loaded(e)?.let { state ->
        MergePlans.targets(state.snapshot, state.details).blocker?.let { blocker ->
            message("help.merge.unavailable", blocker.layer.pr?.let { "#${it.number} ${blocker.layer.branch}" } ?: blocker.layer.branch, mergeBlockText(blocker.reason))
        }
    }

    override fun help(e: AnActionEvent): Help {
        val state = loaded(e) ?: return super.help(e)
        val targets = MergePlans.targets(state.snapshot, state.details)
        val top = targets.candidates.lastOrNull() ?: return super.help(e)
        return Help(templatePresentation.description.orEmpty(), labelBeforeMerge(top) + mergeCommand(e.project, top.number))
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { StackFlows.mergeStack(it) }
    }
}

/**
 * Con *Before Merge Stack, add the label…* activo en Settings y sin la label en [target]: lo que
 * Merge Stack hace antes del merge (ver [MergePlans.calls]). Si no, nada.
 */
internal fun labelBeforeMerge(target: com.upstack.stack.MergeCandidate): List<String> {
    val label = UpstackSettings.getInstance().labelBeforeMerge ?: return emptyList()
    if (target.details.hasLabel(label.name)) return emptyList()
    return listOf(
        "gh label create ${label.name} --color ${label.color} --description '${label.description}' --force",
        "gh pr edit ${target.number} --add-label ${label.name}",
    )
}

/** `gh stack merge` con el ultimo metodo usado en el proyecto, o los tres si aun no se uso ninguno. */
internal fun mergeCommand(project: Project?, pr: Int): String {
    val method = project?.let { UpstackProjectSettings.getInstance(it).mergeMethod }
    val command = Help.gh(GhCommands.merge(pr, method))
    return if (method != null) command else "$command --squash | --merge | --rebase"
}

internal class OpenSettingsAction : UpstackAction(AllIcons.General.Settings) {
    override fun actionPerformed(e: AnActionEvent) {
        ShowSettingsUtil.getInstance().showSettingsDialog(e.project, UpstackConfigurable::class.java)
    }
}

// ---------------------------------------------------------------------- una capa

internal class CheckoutLayerAction : UpstackAction(AllIcons.Actions.CheckOut) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isVisible = selection != null && selection.missing == null
        e.presentation.isEnabled = e.presentation.isVisible && selection?.layer?.isCurrent == false && !busy(e.project)
    }

    override fun whyOff(e: AnActionEvent): String = message("off.current.branch")

    override fun commands(e: AnActionEvent): List<String> = listOfNotNull(e.getData(StackDataKeys.LAYER)?.layer?.branch?.let(Help::checkout))

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selection = e.getData(StackDataKeys.LAYER) ?: return
        val service = StackService.getInstance(project)
        val repository = service.repositoryFor(selection.state.repo) ?: return
        service.checkout(repository, selection.layer.branch)
    }
}

/** Lo que anade esta capa sobre la de debajo, en el diff del IDE (ver PrFlows.showLayerChanges). */
internal class ShowLayerChangesAction : UpstackAction(AllIcons.Actions.Diff) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isEnabledAndVisible = selection != null && !selection.layer.isMerged && selection.missing == null
    }

    override fun help(e: AnActionEvent): Help =
        e.getData(StackDataKeys.LAYER)?.let { Helps.layerChanges(it.state.snapshot, it.layer) } ?: super.help(e)

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        PrFlows.showLayerChanges(project, e.getData(StackDataKeys.LAYER) ?: return)
    }
}

/** `gh stack rebase --upstack --no-trunk` desde esta capa, con checkout antes si no es la actual. */
internal class RebaseUpstackFromLayerAction : UpstackAction(AllIcons.Actions.MoveUp) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isVisible = selection != null && !selection.layer.isMerged && selection.missing == null
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project) &&
            selection?.state?.repo?.stackRebaseInProgress == false
    }

    override fun help(e: AnActionEvent): Help =
        e.getData(StackDataKeys.LAYER)?.let { Helps.rebaseUpstackFrom(it.state.snapshot, it.layer.branch) } ?: super.help(e)

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selection = e.getData(StackDataKeys.LAYER) ?: return
        StackFlows.rebaseUpstack(project, selection.layer.branch)
    }
}

/**
 * Fusionar en GitHub esta capa y todas las de debajo (ver StackFlows.mergeStack). Se ve en las
 * capas activas con PR; si alguna de debajo (o esta) no se puede fusionar, se ve desactivada y
 * la ayuda dice por que.
 */
internal class MergeUpToLayerAction : UpstackAction(AllIcons.Vcs.Merge) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isVisible = selection != null && !selection.layer.isMerged && selection.layer.pr != null &&
            selection.details?.state != PrState.MERGED
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project) && selection != null &&
            !selection.state.repo.stackRebaseInProgress && candidate(selection) != null
    }

    override fun help(e: AnActionEvent): Help {
        val selection = e.getData(StackDataKeys.LAYER) ?: return super.help(e)
        val targets = MergePlans.targets(selection.state.snapshot, selection.state.details)
        val candidate = targets.candidateOf(selection.layer.branch)
        if (candidate == null) {
            val blocker = targets.blocker ?: return super.help(e)
            val layer = blocker.layer
            val name = layer.pr?.let { "#${it.number} ${layer.branch}" } ?: layer.branch
            return Help(message("help.merge.unavailable", name, mergeBlockText(blocker.reason)))
        }
        val prs = targets.upTo(candidate).joinToString(", ") { "#${it.number}" }
        return Help(message("help.merge.up.to.layer", prs, targets.trunk), labelBeforeMerge(candidate) + mergeCommand(e.project, candidate.number))
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selection = e.getData(StackDataKeys.LAYER) ?: return
        StackFlows.mergeStack(project, upTo = selection.layer.branch)
    }

    private fun candidate(selection: LayerSelection) =
        MergePlans.targets(selection.state.snapshot, selection.state.details).candidateOf(selection.layer.branch)
}

/**
 * Borrar la capa de arriba si no tiene PR (ver LayerPlans.drop). Se ve en esa capa; si la pila
 * no lo permite, desactivada y la ayuda dice por que. Sin rama (P44) la saca *Remove From Stack*.
 */
internal class DeleteLayerAction : UpstackAction(AllIcons.General.Delete) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        val snapshot = selection?.state?.snapshot
        e.presentation.isVisible = selection != null && snapshot != null && selection.layer == snapshot.top &&
            selection.layer.pr == null && selection.missing == null
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project) && selection != null &&
            !selection.state.repo.stackRebaseInProgress && LayerPlans.dropBlock(selection.state.snapshot, selection.layer) == null
    }

    override fun help(e: AnActionEvent): Help {
        val selection = e.getData(StackDataKeys.LAYER) ?: return super.help(e)
        val snapshot = selection.state.snapshot
        return when (LayerPlans.dropBlock(snapshot, selection.layer)) {
            null -> Help(
                templatePresentation.description.orEmpty(),
                DeleteLayerDialog.defaultCommands(snapshot, selection.layer, Checkouts.of(selection.state), layerExists = true),
            )
            DropBlock.MERGED_LAYERS -> Help(message("help.delete.layer.merged"), listOf(Help.gh(GhCommands.modify())))
            DropBlock.ONLY_LAYER -> Help(message("help.delete.layer.only"))
            DropBlock.NOT_TOP, DropBlock.HAS_PR -> super.help(e)
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        StackFlows.deleteLayer(project, e.getData(StackDataKeys.LAYER)?.layer ?: return)
    }
}

/**
 * Publicar esta capa, sin PR, como draft o lista (ver StackFlows.publishLayer), en cualquier capa
 * sin PR: las de encima se quedan sin el. Si la pila no lo permite, desactivada y la ayuda dice por que.
 */
internal abstract class PublishLayerAction(icon: Icon, private val ready: Boolean) : UpstackAction(icon) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isVisible = selection != null && !selection.layer.isMerged && selection.layer.pr == null && selection.missing == null
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project) && selection != null &&
            !selection.state.repo.stackRebaseInProgress && !PublishPlans.layerBlocked(selection.state.snapshot, selection.layer)
    }

    override fun help(e: AnActionEvent): Help {
        val selection = e.getData(StackDataKeys.LAYER) ?: return super.help(e)
        val snapshot = selection.state.snapshot
        if (PublishPlans.layerBlocked(snapshot, selection.layer)) {
            val above = PublishPlans.unpublishedAbove(snapshot, selection.layer)
            return Help(message("help.publish.layer.merged", above.size, above.joinToString(", ") { it.branch }))
        }
        val plan = PublishPlans.layerPlan(
            snapshot, selection.layer, PrText("TITLE", "BODY"), ready, StackFlows.githubOf(selection.state), Checkouts.of(selection.state),
        )
        return Help(templatePresentation.description.orEmpty(), Help.of(plan.calls))
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        StackFlows.publishLayer(project, e.getData(StackDataKeys.LAYER)?.layer ?: return, ready)
    }
}

internal class PublishLayerDraftAction : PublishLayerAction(AllIcons.Vcs.Push, ready = false)

internal class PublishLayerReadyAction : PublishLayerAction(AllIcons.General.InspectionsOK, ready = true)

/**
 * Renombrar la rama de una capa sin PR (ver LayerPlans.rename). Con PR se ve desactivada: GitHub
 * cierra el PR cuya rama se renombra. Sin rama (P44) no se ofrece.
 */
internal class RenameBranchAction : UpstackAction(AllIcons.Actions.Edit) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isVisible = selection != null && !selection.layer.isMerged && selection.missing == null
        val service = e.project?.getServiceIfCreated(StackService::class.java)
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project) && selection != null && service != null &&
            !selection.state.repo.stackRebaseInProgress && StackFlows.renameBlock(service, selection.state, selection.layer) == null
    }

    override fun help(e: AnActionEvent): Help {
        val selection = e.getData(StackDataKeys.LAYER) ?: return super.help(e)
        val service = e.project?.getServiceIfCreated(StackService::class.java) ?: return super.help(e)
        return when (StackFlows.renameBlock(service, selection.state, selection.layer)) {
            null -> {
                val repository = service.repositoryFor(selection.state.repo) ?: return super.help(e)
                val snapshot = selection.state.snapshot
                val target = StackFlows.renameTarget(service, repository, snapshot, selection.layer)
                val plan = LayerPlans.rename(snapshot, selection.layer, "NEW_NAME", target.remote, Checkouts.of(selection.state))
                Help(templatePresentation.description.orEmpty(), Help.of(plan.calls))
            }
            RenameBlock.HAS_PR -> Help(message("help.rename.pr", (selection.layer.pr?.number ?: 0).toString()))
            RenameBlock.MERGED_LAYERS -> Help(message("help.rename.merged"), listOf(Help.gh(GhCommands.modify())))
            RenameBlock.NO_GITHUB -> Help(message("help.rename.no.github"))
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        StackFlows.renameBranch(project, e.getData(StackDataKeys.LAYER)?.layer ?: return)
    }
}

// ---------------------------------------------------------------------- una capa sin rama

/** Acciones sobre una capa activa cuya rama ya no esta en local (ver StackSnapshot.missingBranches). */
internal abstract class MissingBranchAction(icon: Icon) : UpstackAction(icon) {

    override fun updateState(e: AnActionEvent) {
        val selection = e.getData(StackDataKeys.LAYER)
        e.presentation.isVisible = selection?.missing != null
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project) && selection?.state?.repo?.stackRebaseInProgress == false
    }

    override fun help(e: AnActionEvent): Help = e.getData(StackDataKeys.LAYER)?.missing?.let(::help) ?: super.help(e)

    protected abstract fun help(missing: MissingBranch): Help

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        perform(project, e.getData(StackDataKeys.LAYER)?.missing ?: return)
    }

    protected abstract fun perform(project: Project, missing: MissingBranch)
}

internal class RestoreBranchAction : MissingBranchAction(AllIcons.Actions.Rollback) {
    override fun help(missing: MissingBranch): Help = Helps.restoreBranches(listOf(missing))
    override fun perform(project: Project, missing: MissingBranch) = StackFlows.restoreBranches(project, listOf(missing))
}

internal class RemoveFromStackAction : MissingBranchAction(AllIcons.General.Remove) {
    override fun help(e: AnActionEvent): Help {
        val selection = e.getData(StackDataKeys.LAYER)
        val missing = selection?.missing ?: return super.help(e)
        return Helps.removeFromStack(selection.state.snapshot, missing, Checkouts.of(selection.state))
    }
    override fun help(missing: MissingBranch): Help = Help(templatePresentation.description.orEmpty())
    override fun perform(project: Project, missing: MissingBranch) = StackFlows.removeFromStack(project, missing)
}

// ---------------------------------------------------------------------- una pila local sin ramas

/**
 * Acciones sobre pilas locales cuyas ramas ya no existen (ver StackFlows.cleanUpStaleStack). Solo
 * se ven si todas las pilas sobre las que actuan estan asi: las que siguen en uso no se tocan.
 */
internal abstract class StaleStackAction(icon: Icon? = null) : UpstackAction(icon) {

    /** Las pilas elegidas sobre las que actua; vacia si no aplica. */
    protected abstract fun entries(e: AnActionEvent): List<LocalStackEntry>

    override fun updateState(e: AnActionEvent) {
        val entries = entries(e)
        e.presentation.isVisible = entries.isNotEmpty() && entries.all { it.isStale }
        e.presentation.isEnabled = e.presentation.isVisible && !busy(e.project)
    }

    override fun commands(e: AnActionEvent): List<String> {
        val entries = entries(e).ifEmpty { return emptyList() }
        val repository = e.project?.getServiceIfCreated(StackService::class.java)?.repository() ?: return emptyList()
        return commands(entries, Position(repository.currentBranchName, repository.currentRevision))
    }

    /** [from]: donde esta HEAD, adonde se vuelve tras olvidar cada pila. */
    protected abstract fun commands(entries: List<LocalStackEntry>, from: Position): List<String>

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        perform(project, entries(e).ifEmpty { return })
    }

    protected abstract fun perform(project: Project, entries: List<LocalStackEntry>)

    protected fun forget(entries: List<LocalStackEntry>, from: Position): List<String> =
        StackFlows.forgetPlan(entries, from)?.calls?.let(Help::of).orEmpty()
}

/** Una o varias pilas elegidas en la lista: todas se olvidan en una sola operacion. */
internal class ForgetStackAction : StaleStackAction(AllIcons.Actions.GC) {
    override fun entries(e: AnActionEvent): List<LocalStackEntry> = e.getData(StackDataKeys.LOCAL_STACKS).orEmpty()

    override fun updateState(e: AnActionEvent) {
        super.updateState(e)
        val count = entries(e).size
        e.presentation.text = if (count > 1) message("action.forget.several", count) else templateText
    }

    override fun help(e: AnActionEvent): Help {
        val count = entries(e).size
        return if (count > 1) Help(message("action.forget.several.description", count), commands(e)) else super.help(e)
    }

    override fun commands(entries: List<LocalStackEntry>, from: Position): List<String> = forget(entries, from)
    override fun perform(project: Project, entries: List<LocalStackEntry>) = StackFlows.forgetStacks(project, entries)
}

/** Lo que propone el dialogo de pila nueva: olvidarla, recuperar sus ramas y `gh stack init`. Solo una pila. */
internal class RecreateStackAction : StaleStackAction(AllIcons.Actions.Restart) {
    override fun entries(e: AnActionEvent): List<LocalStackEntry> = listOfNotNull(e.getData(StackDataKeys.LOCAL_STACK))

    override fun commands(entries: List<LocalStackEntry>, from: Position): List<String> {
        val entry = entries.single()
        return forget(entries, from) + Help.of(StackPlans.restore(entry.restorable).calls) +
            Help.gh(GhCommands.init(entry.stack.branches, "BASE"))
    }

    override fun perform(project: Project, entries: List<LocalStackEntry>) = StackFlows.initStack(project, prefill = entries.single().stack)
}

// ---------------------------------------------------------------------- una pila local con ramas

/**
 * *Close Stack…* en la fila de una pila de la lista, con ramas (ver StackFlows.closeFromList).
 * La fila es la pila, asi que aqui si va una accion de pila entera; en las capas no se ve, ni
 * con varias filas elegidas. Sin una capa local solo suya, desactivada y la ayuda dice por que.
 */
internal class CloseLocalStackAction : UpstackAction(AllIcons.Actions.Cancel) {

    override fun updateState(e: AnActionEvent) {
        val entry = e.getData(StackDataKeys.LOCAL_STACK)
        e.presentation.isVisible = entry != null && !entry.isStale
        // Con un rebase parado a medias no, como en la barra: las ramas estan a medio reescribir.
        val rebasing = e.project?.getServiceIfCreated(StackService::class.java)?.state?.value?.repo?.stackRebaseInProgress == true
        e.presentation.isEnabled = e.presentation.isVisible && entry != null && !busy(e.project) && !rebasing &&
            StackFlows.closeFromListTarget(entry, currentBranch(e)) != null
    }

    override fun help(e: AnActionEvent): Help {
        val entry = e.getData(StackDataKeys.LOCAL_STACK) ?: return super.help(e)
        val current = currentBranch(e)
        val target = StackFlows.closeFromListTarget(entry, current)
        return when {
            target == null && entry.remoteOnlyBranches.any { it !in entry.sharedBranches } -> Help(message("help.close.local.remote"))
            target == null -> Help(message("help.close.local.blocked"))
            target == current -> Help(message("help.close.local.here", target), closeCommands(entry))
            else -> Help(message("help.close.local.switch", target), listOf(Help.checkout(target)) + closeCommands(entry))
        }
    }

    /**
     * Lo que propone despues el dialogo de cerrar, con lo que se sabe sin abrir la pila: sus PRs y
     * en que remoto estan sus ramas se leen al abrirla. Las capas que son base de otra pila no se borran.
     */
    private fun closeCommands(entry: LocalStackEntry): List<String> {
        val deletable = entry.stack.branches.filter { it !in entry.sharedBranches }
        val local = deletable.filter { it in entry.localBranches }
        return listOf(
            Help.gh(GhCommands.unstack()),
            Help.gh(GhCommands.closePr("PR", null)),
            Help.git(GitCommands.deleteRemoteBranches("REMOTE", deletable)),
        ) + if (local.isEmpty()) emptyList() else listOf(
            Help.git(GitCommands.switch(entry.stack.trunk)),
            Help.git(GitCommands.deleteBranches(local)),
        )
    }

    /** La rama actual del repositorio que ensena la ventana. */
    private fun currentBranch(e: AnActionEvent): String? {
        val service = e.project?.getServiceIfCreated(StackService::class.java) ?: return null
        return (service.state.value.repo?.let(service::repositoryFor) ?: service.repository())?.currentBranchName
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        StackFlows.closeFromList(project, e.getData(StackDataKeys.LOCAL_STACK)?.takeUnless { it.isStale } ?: return)
    }
}

// ---------------------------------------------------------------------- un PR (Stacks y Pull Requests)

/**
 * Accion sobre un PR. La misma clase sirve en el menu de una capa de Stacks y en los menus
 * de la ventana Pull Requests: [PrTarget.from] resuelve el PR en los dos contextos, y si no
 * hay PR la accion no se ve.
 */
internal abstract class PrAction(icon: Icon? = null) : UpstackAction(icon) {

    final override fun updateState(e: AnActionEvent) {
        val target = PrTarget.from(e)
        e.presentation.isVisible = target != null && isVisible(target)
        e.presentation.isEnabled = e.presentation.isVisible && (!needsIdle || !busy(e.project))
        if (target != null) updateText(e, target)
    }

    final override fun help(e: AnActionEvent): Help = PrTarget.from(e)?.let(::help) ?: super.help(e)

    protected open fun help(target: PrTarget): Help = Help(templatePresentation.description.orEmpty(), commands(target))

    protected open fun commands(target: PrTarget): List<String> = emptyList()

    final override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        perform(project, PrTarget.from(e) ?: return)
    }

    /** Las que escriben esperan a que acabe la escritura en curso; abrir o copiar, no. */
    protected open val needsIdle: Boolean get() = true

    protected open fun isVisible(target: PrTarget): Boolean = true

    protected open fun updateText(e: AnActionEvent, target: PrTarget) = Unit

    protected abstract fun perform(project: Project, target: PrTarget)

    /** El PR sigue abierto. Sin datos de GitHub (menu de Pull Requests) se supone que si. */
    protected fun isOpen(target: PrTarget): Boolean =
        target.listPr?.state.let { it == null || it == PullRequestState.OPEN } &&
            (target.details?.let { it.state == PrState.OPEN } ?: (target.selection?.layer?.isMerged != true))
}

internal class OpenPrAction : PrAction(AllIcons.General.Web) {
    override val needsIdle: Boolean get() = false
    override fun perform(project: Project, target: PrTarget) = BrowserUtil.browse(target.url)
}

internal class ReviewChangesAction : PrAction(AllIcons.Actions.Diff) {
    override val needsIdle: Boolean get() = false
    override fun commands(target: PrTarget): List<String> = listOf(
        Help.gh(GhCommands.prRevisions(target.url)),
        Help.gh(GhCommands.prFiles(target.github, target.number)),
        Help.gh(GhCommands.reviewThreads(target.github, target.number)),
    )
    override fun perform(project: Project, target: PrTarget) = PrFlows.showPage(project, target, PageTab.CHANGES)
}

/**
 * Las conversaciones de revision del PR en su pagina, una por una, para copiarlas con su
 * archivo, lineas y codigo (ver ReviewCommentsPanel). Solo lee: no espera a la escritura en curso.
 */
internal class ReviewCommentsAction : PrAction(AllIcons.General.Balloon) {
    override val needsIdle: Boolean get() = false
    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(GhCommands.reviewThreads(target.github, target.number)))
    override fun perform(project: Project, target: PrTarget) = PrFlows.showPage(project, target, PageTab.THREADS)
}

/**
 * Los checks del PR en su pagina: por que fallo cada uno, volver a lanzarlo (solo GitHub
 * Actions) y su pagina (ver ChecksPanel). Abrirla solo lee: no espera a la escritura en curso.
 */
internal class ChecksAction : PrAction(AllIcons.Nodes.Test) {
    override val needsIdle: Boolean get() = false

    /** Sin ningun check en el ultimo commit no hay nada que ensenar; sin datos de GitHub aun, se ofrece. */
    override fun isVisible(target: PrTarget): Boolean = target.details?.let { it.checks != null } ?: true

    /** The same mark as the Checks badge of the card. */
    override fun updateText(e: AnActionEvent, target: PrTarget) {
        e.presentation.icon = when (target.details?.checks) {
            ChecksState.SUCCESS -> AllIcons.General.InspectionsOK
            ChecksState.FAILURE -> AllIcons.General.Error
            ChecksState.PENDING -> AllIcons.General.Warning
            else -> templatePresentation.icon
        }
    }

    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(PrFlows.checksCommand(target)))

    override fun perform(project: Project, target: PrTarget) = PrFlows.showPage(project, target, PageTab.CHECKS)
}

internal class CopyPrLinkAction : PrAction(AllIcons.Actions.Copy) {
    override val needsIdle: Boolean get() = false
    override fun perform(project: Project, target: PrTarget) = CopyPasteManager.getInstance().setContents(StringSelection(target.url))
}

/** Solo en Pull Requests (la rama sale de la lista): cambia a la rama de origen del PR con el checkout del IDE. */
internal class CheckoutPrBranchAction : PrAction(AllIcons.Actions.CheckOut) {

    override fun isVisible(target: PrTarget): Boolean = target.listBranch != null && isOpen(target)

    override fun updateText(e: AnActionEvent, target: PrTarget) {
        if (!e.presentation.isVisible) return
        val repository = e.project?.getServiceIfCreated(StackService::class.java)?.repositoryFor(target.github)
        if (repository == null) e.presentation.isVisible = false
        else if (repository.currentBranchName == target.listBranch) e.presentation.isEnabled = false
    }

    override fun whyOff(e: AnActionEvent): String = message("off.current.branch")

    override fun commands(target: PrTarget): List<String> = listOfNotNull(target.listBranch?.let(Help::checkout))

    override fun perform(project: Project, target: PrTarget) {
        val branch = target.listBranch ?: return
        val service = StackService.getInstance(project)
        val repository = service.repositoryFor(target.github)
        if (repository == null) {
            Notifier.error(project, message("op.checkout.branch", branch), message("checkout.no.repository", target.github.cliName))
            return
        }
        service.checkout(repository, branch)
    }
}

internal class CopyPrBranchAction : PrAction(AllIcons.Actions.Copy) {
    override val needsIdle: Boolean get() = false
    override fun isVisible(target: PrTarget): Boolean = target.listBranch != null
    override fun perform(project: Project, target: PrTarget) {
        CopyPasteManager.getInstance().setContents(StringSelection(target.listBranch ?: return))
    }
}

internal class MarkReadyAction : PrAction(AllIcons.Actions.Checked) {
    override fun isVisible(target: PrTarget): Boolean = isOpen(target) && target.details?.isDraft != false
    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(GhCommands.markReady(target.url)))
    override fun perform(project: Project, target: PrTarget) = PrFlows.setDraft(project, target, draft = false)
}

internal class MarkDraftAction : PrAction(AllIcons.Actions.Undo) {
    override fun isVisible(target: PrTarget): Boolean = isOpen(target) && target.details?.isDraft != true
    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(GhCommands.markDraft(target.url)))
    override fun perform(project: Project, target: PrTarget) = PrFlows.setDraft(project, target, draft = true)
}

/**
 * Solo en Stacks, y solo si el PR apunta en GitHub a otra rama que la capa de debajo: se le
 * pone esa (ver StackSnapshot.wrongBase).
 */
internal class ChangePrBaseAction : PrAction(AllIcons.Actions.Edit) {

    override fun isVisible(target: PrTarget): Boolean = wrongBase(target) != null

    override fun updateText(e: AnActionEvent, target: PrTarget) {
        parent(target)?.let { e.presentation.text = message("action.change.base", it) }
    }

    override fun help(target: PrTarget): Help {
        val parent = parent(target) ?: return super.help(target)
        return Help(message("help.change.base", wrongBase(target).orEmpty(), parent), listOf(Help.gh(GhCommands.editBase(target.url, parent))))
    }

    override fun perform(project: Project, target: PrTarget) {
        PrFlows.changeBase(project, target, parent(target) ?: return)
    }

    private fun wrongBase(target: PrTarget): String? = target.selection?.let { it.state.snapshot.wrongBase(it.layer, it.details) }

    private fun parent(target: PrTarget): String? = target.selection?.let { it.state.snapshot.parentOf(it.layer) }
}

internal class EditTitleAction : PrAction(AllIcons.Actions.Edit) {
    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(GhCommands.editTitle(target.url, "TITLE")), Help.gh(GhCommands.editPr(target.url, null, "TITLE", "BODY")))
    override fun perform(project: Project, target: PrTarget) = PrFlows.editTitle(project, target)
}

internal class EditLabelsAction : PrAction(AllIcons.Nodes.Tag) {
    override fun commands(target: PrTarget): List<String> =
        listOf(Help.gh(listOf("pr", "edit", target.url)) + " --add-label LABEL --remove-label LABEL")
    override fun perform(project: Project, target: PrTarget) = PrFlows.editLabels(project, target)
}

internal class ToggleFinalAction : PrAction(AllIcons.Nodes.Target) {

    override fun updateText(e: AnActionEvent, target: PrTarget) {
        val label = UpstackSettings.getInstance().finalLabel
        e.presentation.text = when (target.details?.hasLabel(label)) {
            true -> message("action.final.remove", label)
            false -> message("action.final.add", label)
            null -> message("action.final.toggle", label)
        }
    }

    /** Desde Pull Requests no se sabe si la tiene: se lee antes y se pone o se quita. */
    override fun help(target: PrTarget): Help {
        val label = UpstackSettings.getInstance().finalLabel
        val add = Help.gh(GhCommands.editLabels(target.url, listOf(label), emptyList()))
        val remove = Help.gh(GhCommands.editLabels(target.url, emptyList(), listOf(label)))
        return when (target.details?.hasLabel(label)) {
            true -> Help(message("help.final.remove", label), listOf(remove))
            false -> Help(
                message("help.final.add", label),
                listOf(add) + PrFlows.otherFinalLayers(target, label).map {
                    Help.gh(GhCommands.editLabels(PrFlows.urlOf(it, target.github), emptyList(), listOf(label)))
                },
            )
            null -> Help(message("help.final.toggle", label), listOf(Help.gh(GhCommands.prLabels(target.url)), add, remove))
        }
    }

    override fun perform(project: Project, target: PrTarget) = PrFlows.toggleFinal(project, target)
}

/** Solo en Pull Requests: traer la pila de ese PR al checkout local (`gh stack checkout <url>`). */
internal class CheckoutStackFromPrAction : PrAction(AllIcons.Actions.CheckOut) {
    /** JetBrains' menus do not say whether it is in a stack; the card of our list does. */
    override fun isVisible(target: PrTarget): Boolean =
        target.listPr?.let { it.stack != null && isOpen(target) } ?: (target.pullRequestsComponent != null)
    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(GhCommands.checkout(target.url)))
    override fun perform(project: Project, target: PrTarget) = PrFlows.checkoutFromPullRequest(project, target)
}

// ---------------------------------------------------------------------- only in the Pull Requests list

/** An action on a card of the Pull Requests list: it needs what the list knows about the pull request. */
internal abstract class ListPrAction(icon: Icon) : PrAction(icon) {
    override fun isVisible(target: PrTarget): Boolean = target.listPr != null
}

/** An action that only makes sense while the pull request is open. */
internal abstract class OpenListPrAction(icon: Icon) : ListPrAction(icon) {
    override fun isVisible(target: PrTarget): Boolean = super.isVisible(target) && isOpen(target)
}

/** The page of the pull request in an editor tab, as a double click does. */
internal class ShowPrAction : PrAction(AllIcons.Actions.Preview) {
    override val needsIdle: Boolean get() = false
    override fun perform(project: Project, target: PrTarget) = PrFlows.showPage(project, target)
}

/** What *Merge…* does to [target], from the menu of the list and from its page. */
internal fun mergePrHelp(target: PrTarget): Help =
    if (target.listPr?.stack != null) {
        Help(message("help.merge.pr.stack"), listOf(mergeCommand(null, target.number)))
    } else {
        Help(message("action.Upstack.MergePr.description"), listOf(Help.gh(GhCommands.mergePr(target.url, null, auto = false)) + " --squash | --merge | --rebase"))
    }

internal class MergePrAction : OpenListPrAction(AllIcons.Vcs.Merge) {

    /** What GitHub would refuse for sure; checks and reviews may not be required, so the dialog only warns. */
    override fun updateText(e: AnActionEvent, target: PrTarget) {
        if (blocked(target) != null) e.presentation.isEnabled = false
    }

    override fun help(target: PrTarget): Help = blocked(target)?.let { Help(message(it)) } ?: mergePrHelp(target)

    private fun blocked(target: PrTarget): String? = when {
        target.listPr?.draft == true -> "help.merge.pr.draft"
        target.details?.hasConflicts == true -> "help.merge.pr.conflicts"
        else -> null
    }

    override fun perform(project: Project, target: PrTarget) {
        ListPrFlows.merge(project, target)
    }
}

internal class SubmitReviewAction : OpenListPrAction(AllIcons.Actions.Checked_selected) {
    override fun commands(target: PrTarget): List<String> =
        listOf(Help.gh(listOf("pr", "review", target.url)) + " --approve | --request-changes | --comment --body BODY")
    override fun perform(project: Project, target: PrTarget) = ListPrFlows.submitReview(project, target)
}

internal class ClosePrAction : OpenListPrAction(AllIcons.Actions.Cancel) {
    override fun commands(target: PrTarget): List<String> = listOf(Help.gh(GhCommands.closePr(target.url, null)))
    override fun perform(project: Project, target: PrTarget) = ListPrFlows.close(project, target)
}

internal class EditReviewersAction : OpenListPrAction(AllIcons.General.User) {
    override fun commands(target: PrTarget): List<String> =
        listOf(Help.gh(listOf("pr", "edit", target.url)) + " --add-reviewer LOGIN --remove-reviewer LOGIN")
    override fun perform(project: Project, target: PrTarget) = ListPrFlows.editReviewers(project, target)
}

internal class EditAssigneesAction : ListPrAction(AllIcons.General.User) {
    override fun commands(target: PrTarget): List<String> =
        listOf(Help.gh(listOf("pr", "edit", target.url)) + " --add-assignee LOGIN --remove-assignee LOGIN")
    override fun perform(project: Project, target: PrTarget) = ListPrFlows.editAssignees(project, target)
}
