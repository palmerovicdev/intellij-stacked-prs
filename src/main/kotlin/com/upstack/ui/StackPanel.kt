package com.upstack.ui

import com.intellij.ide.BrowserUtil
import com.intellij.ide.DataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.GotItTooltip
import com.intellij.ui.InlineBanner
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import com.upstack.UpstackBundle.message
import com.upstack.actions.LayerSelection
import com.upstack.actions.LeftOpen
import com.upstack.actions.LeftOpenIssues
import com.upstack.actions.PrFlows
import com.upstack.actions.StackDataKeys
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCommands
import com.upstack.settings.UpstackConfigurable
import com.upstack.stack.Checkouts
import com.upstack.stack.LocalStackEntry
import com.upstack.stack.RebaseStop
import com.upstack.stack.StackService
import com.upstack.stack.StackState
import com.upstack.stack.rebaseStopShown
import com.upstack.stack.repo
import com.upstack.stack.stackBannersWait
import git4idea.repo.GitRepository
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Point
import java.awt.event.HierarchyEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** La pestana Stack: selector de repositorio, resumen, avisos y la pila. */
internal class StackPanel(private val project: Project) : SimpleToolWindowPanel(true, true), UiDataProvider, Disposable {

    private val service = StackService.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)

    private val model = CollectionListModel<StackRow>()
    internal val list = StackList(model, ::openChecks, ::checksHelp) { layer, event -> showIssues(project, layer.details?.issues.orEmpty(), event) }
    private val leftOpen = LeftOpenIssues.getInstance(project)

    private val repositories = ComboBox<GitRepository>()
    private var fillingRepositories = false
    private val repositoryRow = JPanel(BorderLayout(JBUI.scale(8), 0))
    private val summary = JPanel(HorizontalLayout(JBUI.scale(8)))
    private val banners = JPanel()

    private var state: StackState = StackState.Loading
    private var running: String? = null

    /** El «Got it» del rebase upstack, mientras la banda lo ofrece. */
    private var upstackTip: GotItTooltip? = null

    init {
        val actions = ActionManager.getInstance()
        val toolbar = actions.createActionToolbar(TOOLBAR_PLACE, actions.getAction(TOOLBAR_GROUP) as ActionGroup, true)
        toolbar.targetComponent = this
        setToolbar(toolbar.component)

        repositories.renderer = textListCellRenderer("") { it.root.name }
        repositories.addActionListener {
            if (!fillingRepositories) (repositories.selectedItem as? GitRepository)?.let(service::selectRepository)
        }
        repositoryRow.border = JBUI.Borders.empty(6, 10, 0, 10)
        repositoryRow.add(JBLabel(message("toolwindow.repository")), BorderLayout.WEST)
        repositoryRow.add(repositories, BorderLayout.CENTER)

        summary.border = JBUI.Borders.empty(6, 10, 4, 10)
        banners.layout = BoxLayout(banners, BoxLayout.Y_AXIS)
        banners.border = JBUI.Borders.empty(0, 8)

        val north = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            listOf(repositoryRow, summary, banners).forEach {
                it.alignmentX = Component.LEFT_ALIGNMENT
                it.isOpaque = false
                add(it)
            }
        }
        val content = JPanel(BorderLayout())
        content.add(north, BorderLayout.NORTH)
        content.add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER)
        setContent(content)

        // El menu es el de la fila bajo el raton, no el de la que estuviera seleccionada: se
        // selecciona antes de abrirlo, y fuera de las filas se quita la seleccion (menu de la pila).
        // Si la fila ya estaba entre las seleccionadas, el menu es el de todas (olvidar varias pilas).
        // Un popup de lista y no un JPopupMenu: solo asi cada opcion ensena su tooltip.
        list.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                list.selectAt(Point(x, y))
                val popup = JBPopupFactory.getInstance().createActionGroupPopup(
                    null, actions.getAction(popupGroup()) as ActionGroup, DataManager.getInstance().getDataContext(list),
                    JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true, POPUP_PLACE,
                )
                // Una pila local que no esta rota no tiene acciones: nada que abrir.
                if (popup.listStep.values.isEmpty()) Disposer.dispose(popup) else popup.show(RelativePoint(comp, Point(x, y)))
            }
        })
        ListSpeedSearch.installOn(list) { it.searchText }
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                // Dos clics seguidos sobre el chevron son desplegar, no un checkout; sobre la
                // pastilla de checks, abrir los checks.
                if (list.toggleAt(event.point) != null || list.checksAt(event.point) != null || list.issuesAt(event.point) != null) return false
                activateSelection()
                return true
            }
        }.installOn(list)
        list.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && e.modifiersEx == 0) {
                    activateSelection()
                    e.consume()
                }
            }
        })
        // Al volver a la ventana se relee: gh stack pudo usarse en la terminal sin mover
        // ninguna ref (un init que adopta ramas existentes, por ejemplo). Mientras se ve, el
        // servicio la relee ademas cada tanto (Settings); oculta (otra pestana, ventana cerrada), no.
        addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                service.setStackShown(isShowing)
                if (isShowing) service.requestRefresh()
            }
        }

        scope.launch { service.state.collect(::render) }
        scope.launch { service.pushPending.collect { renderBanners() } }
        scope.launch { service.conflicts.collect { renderBanners() } }
        scope.launch { service.removals.collect { renderBanners() } }
        scope.launch { leftOpen.all.collect { renderBanners() } }
        scope.launch {
            service.running.collect {
                running = it
                renderSummary()
                // Al acabar una escritura se vuelven a mirar: un rebase pudo dejar de estar parado
                // sin que cambie nada mas de lo que se escucha.
                renderBanners()
            }
        }
    }

    /** Chooses the layer of [branch], over the list of stacks if that is what is shown. */
    fun select(branch: String) {
        if ((state as? StackState.Loaded)?.listShown == true) service.openStack()
        model.items.firstOrNull { it is StackRow.Layer && it.layer.branch == branch }?.let { list.setSelectedValue(it, true) }
    }

    override fun dispose() {
        scope.cancel()
        service.setStackShown(false)
    }

    /**
     * La pastilla de checks de [row] se pulso: lo mismo que *Checks…* en el menu de la capa, con la
     * capa seleccionada como contexto.
     */
    private fun openChecks(row: StackRow.Layer, event: MouseEvent) {
        list.setSelectedValue(row, false)
        val actions = ActionManager.getInstance()
        val action = actions.getAction(CHECKS_ACTION) ?: return
        actions.tryToExecute(action, event, list, POPUP_PLACE, true)
    }

    /** El tooltip de la pastilla de checks: que abre y el comando que lee. */
    private fun checksHelp(row: StackRow.Layer): String? {
        val loaded = state as? StackState.Loaded ?: return null
        val number = row.layer.pr?.number ?: return null
        val command = PrFlows.checksCommand(LayerSelection(loaded, row.layer)) ?: return null
        // The number as text: MessageFormat would group its digits (#1,459).
        return Help(message("help.checks.chip", number.toString()), listOf(Help.gh(command))).html
    }

    override fun uiDataSnapshot(sink: DataSink) {
        val loaded = state as? StackState.Loaded
        val row = list.selectedValue as? StackRow.Layer
        sink[StackDataKeys.LAYER] = if (loaded != null && row != null) LayerSelection(loaded, row.layer) else null
        // Varias pilas elegidas: solo lo que sirve para todas (olvidarlas); lo de una, con una sola.
        val selected = list.selectedValuesList
        val locals = selected.filterIsInstance<StackRow.Local>().map { it.entry }
        sink[StackDataKeys.LOCAL_STACK] = locals.singleOrNull()?.takeIf { selected.size == 1 }
        sink[StackDataKeys.LOCAL_STACKS] = locals.takeIf { it.isNotEmpty() && it.size == selected.size }
    }

    // ---------------------------------------------------------------- pintado

    private fun render(newState: StackState) {
        val selectedKeys = list.selectedValuesList.mapTo(HashSet()) { it.key }
        state = newState
        renderRepositories()
        renderSummary()
        renderBanners()
        renderEmptyText()
        val newRows = rows(newState)
        // Varias filas a la vez solo en la lista de pilas locales, para olvidar varias juntas. Las
        // capas y la base se eligen de una en una, como siempre.
        list.selectionMode = if (newRows.isNotEmpty() && newRows.all { it is StackRow.Local }) {
            ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        } else {
            ListSelectionModel.SINGLE_SELECTION
        }
        model.replaceAll(newRows)
        val indices = model.items.indices.filter { model.items[it].key in selectedKeys }
        if (indices.isNotEmpty()) list.selectedIndices = indices.toIntArray()
    }

    private fun rows(state: StackState): List<StackRow> = when (state) {
        is StackState.Loaded -> if (state.listShown) localRows(state.localStacks, state.snapshot.currentBranch, opens = true) else {
            val snapshot = state.snapshot
            val layers = snapshot.layers.mapIndexed { index, layer ->
                val details = state.detailsOf(layer)
                StackRow.Layer(
                    layer = layer,
                    details = details,
                    parent = snapshot.parentOf(layer),
                    position = index + 1,
                    total = snapshot.layers.size,
                    isTop = index == snapshot.layers.lastIndex,
                    detailsLoading = state.detailsLoading,
                    wrongBase = snapshot.wrongBase(layer, details),
                    missing = state.missingOf(layer),
                )
            }
            layers.asReversed() + StackRow.Trunk(snapshot.trunk, snapshot.currentBranch == snapshot.trunk)
        }
        is StackState.NotInStack -> state.localStacks.map { StackRow.Local(it) }
        is StackState.InSeveralStacks -> localRows(state.localStacks, state.branch)
        else -> emptyList()
    }

    /**
     * Primero las pilas de [branch]; despues el resto, como fuera de una pila. [opens]: la de
     * [branch] es la que ya se leyo (en la lista de pilas, la unica de esa rama).
     */
    private fun localRows(stacks: List<LocalStackEntry>, branch: String, opens: Boolean = false): List<StackRow> {
        val (ofBranch, others) = stacks.partition { it.stack.contains(branch) }
        return ofBranch.map { StackRow.Local(it, head = branch, opens = opens) } + others.map { StackRow.Local(it) }
    }

    private fun renderRepositories() {
        val all = service.repositories()
        repositoryRow.isVisible = all.size > 1
        if (all.size <= 1) return
        fillingRepositories = true
        try {
            repositories.removeAllItems()
            all.forEach(repositories::addItem)
            val shown = state.repo?.root
            repositories.selectedItem = all.firstOrNull { it.root == shown }
        } finally {
            fillingRepositories = false
        }
    }

    private fun renderSummary() {
        summary.removeAll()
        val current = state
        running?.let { title ->
            summary.add(JBLabel(message("summary.running", title), AnimatedIcon.Default.INSTANCE, JBLabel.LEFT))
        }
        if (running == null) when (current) {
            is StackState.Loaded -> if (current.listShown) {
                summary.add(secondary(message("summary.one.stack", current.snapshot.currentBranch)))
                summary.add(startStackLink())
            } else {
                val rows = rows(current).filterIsInstance<StackRow.Layer>()
                val parts = mutableListOf(message("summary.layers", rows.size, current.snapshot.trunk))
                rows.count { it.status == LayerStatus.DRAFT }.takeIf { it > 0 }?.let { parts += message("summary.drafts", it) }
                rows.count { it.status == LayerStatus.UNPUBLISHED }.takeIf { it > 0 }?.let { parts += message("summary.unpublished", it) }
                if (current.detailsLoading) parts += message("summary.loading.details")
                summary.add(secondary(parts.joinToString(" · ")))
            }
            is StackState.NotInStack -> {
                summary.add(secondary(message("summary.not.in.stack", current.branch ?: "HEAD")))
                if (current.localStacks.isNotEmpty()) summary.add(startStackLink())
            }
            is StackState.InSeveralStacks -> {
                val count = current.stacksOfBranch.size
                // gh-stack ya dijo que son varias; si el fichero local no las da, no se inventa el numero.
                val text = if (count > 1) message("summary.several.stacks", current.branch, count)
                else message("summary.several.stacks.unknown", current.branch)
                summary.add(secondary(text))
                if (current.localStacks.isNotEmpty()) summary.add(startStackLink())
            }
            else -> Unit
        }
        summary.isVisible = summary.componentCount > 0
        summary.revalidate()
        summary.repaint()
    }

    private fun startStackLink(): JComponent =
        ActionLink(message("link.start.stack")) { StackFlows.initStack(project) }.apply { showHelp(Helps.initStack()) }

    private fun renderBanners() {
        banners.removeAll()
        val current = state
        // Si el rebase de la pila sigue parado lo dice el disco antes que el refresco: un *Continue*
        // que termina se lleva su banda ya, y uno que se para aparta las demas hasta que se lea.
        val stillStopped = current.repo?.let { service.repositoryFor(it) }?.let { service.stackRebaseInProgress(it) } == true
        val waiting = current.stackBannersWait(stillStopped)
        current.rebaseStopShown(stillStopped)?.let(::renderRebaseStop)
        // Lo que falta tras un merge, tambien cuando de la pila ya no queda nada.
        current.repo?.let { repo -> leftOpen.all.value.filter { it.root == repo.root.path }.forEach(::renderLeftOpen) }
        // Con la lista de pilas delante, lo de una pila no: hay que abrirla.
        if (current is StackState.Loaded && !current.listShown) {
            current.detailsError?.let { error ->
                val host = current.loginHost
                banners.add(
                    // Sin sesion, reintentar no arregla nada: lo que toca es entrar.
                    if (host != null) banner(message("banner.signed.out", host), EditorNotificationPanel.Status.Warning)
                        .withAction(message("action.log.in"), Helps.logIn(host)) { StackFlows.logIn(project, host) }
                    else banner(message("banner.details.error", error), EditorNotificationPanel.Status.Warning)
                        .withAction(message("action.retry"), Helps.refresh()) { service.requestRefresh() }
                )
            }
            if (!waiting) {
                renderMissing(current)
                renderMerged(current)
                renderNeedsRebase(current)
                renderRemovals(current)
                renderPushPending(current)
            }
        }
        if (current !is StackState.Loaded || current.listShown || current.snapshot.upstackStart == null || waiting) {
            hideUpstackTip()
        }
        banners.isVisible = banners.componentCount > 0
        banners.revalidate()
        banners.repaint()
    }

    /**
     * El rebase parado: en que capa y en que commit, y lo que toca. Mientras quedan conflictos,
     * resolverlos; cuando el IDE ya no ve ninguno, el siguiente paso es *Continue*, en azul.
     * Sin la cuenta (el IDE aun no ha repasado los cambios), las tres acciones.
     */
    private fun renderRebaseStop(stop: RebaseStop) {
        val conflicts = service.conflicts.value
        val text = listOfNotNull(
            when {
                stop.branch != null && stop.position != null && stop.layers != null ->
                    message("banner.rebase.layer", stop.branch, stop.position, stop.layers)
                stop.branch != null -> message("banner.rebase.branch", stop.branch)
                else -> message("banner.rebase")
            },
            stop.commit?.let { message("banner.rebase.commit", it, stop.subject.orEmpty()) },
            stop.otherWorktree?.let { message("conflict.rebase.worktree", it) },
            when (conflicts) {
                null -> message("banner.rebase.unknown")
                0 -> message("banner.rebase.resolved")
                else -> message("banner.rebase.count", conflicts)
            },
        ).joinToString(" ")
        val status = if (conflicts == 0) EditorNotificationPanel.Status.Info else EditorNotificationPanel.Status.Warning
        val banner = banner(text, status)
        if (conflicts != 0 && stop.otherWorktree == null) {
            banner.withAction(message("action.resolve.conflicts"), Helps.resolveConflicts()) { service.resolveConflicts() }
        }
        if (conflicts == null || conflicts == 0) {
            banner.withAction(message("action.rebase.continue"), Helps.continueRebase()) { service.continueRebase() }
        }
        banner.withAction(message("action.rebase.abort"), Helps.abortRebase()) { service.abortRebase() }
        banners.add(banner)
    }

    /**
     * Capas que ya no parten de la de debajo. Si es por un cambio en una capa, lo primero que
     * se ofrece es el rebase upstack, que no trae el trunk; si la de abajo se quedo atras del
     * trunk, eso solo lo arregla rebasar toda la pila.
     */
    private fun renderNeedsRebase(state: StackState.Loaded) {
        val snapshot = state.snapshot
        val outdated = snapshot.outdatedLayers
        val behind = snapshot.bottom?.takeIf { snapshot.behindTrunk }
        if (outdated.isEmpty() && behind == null) return

        val text = listOfNotNull(
            outdated.takeIf { it.isNotEmpty() }?.let { layers -> message("banner.outdated", layers.joinToString(", ") { it.branch }) },
            behind?.let { message("banner.behind.trunk", it.branch, snapshot.trunk) },
        ).joinToString(" ")
        val banner = banner(text, EditorNotificationPanel.Status.Info)
        val start = snapshot.upstackStart
        if (start != null) {
            banner.withAction(message("action.rebase.upstack.from", start.branch), Helps.rebaseUpstackFrom(snapshot, start.branch)) {
                StackFlows.rebaseUpstack(project, start.branch)
            }
        }
        banner.withAction(message("action.rebase.stack.onto", snapshot.trunk), Helps.rebaseStack()) { service.rebase() }
        banners.add(banner)
        if (start != null) showUpstackTip(snapshot.trunk)
    }

    /**
     * Capas activas sin rama local: gh-stack no puede rebasar, sincronizar ni subir la pila hasta
     * que vuelvan o salgan de ella. Si es solo una, tambien se ofrece sacarla.
     */
    private fun renderMissing(state: StackState.Loaded) {
        val missing = state.missing.takeIf { it.isNotEmpty() } ?: return
        val pending = service.removals.value[state.repo.root].orEmpty()
        val banner = banner(message("banner.missing", missing.size, missing.joinToString(", ") { it.branch }), EditorNotificationPanel.Status.Warning)
            .withAction(message(if (missing.size == 1) "action.restore.branch" else "action.restore.branches"), Helps.restoreBranches(missing)) {
                StackFlows.restoreBranches(project, missing)
            }
        missing.singleOrNull()?.takeIf { it.branch !in pending }?.let { layer ->
            banner.withAction(message("action.Upstack.RemoveFromStack.text"), Helps.removeFromStack(state.snapshot, layer, Checkouts.of(state))) {
                StackFlows.removeFromStack(project, layer)
            }
        }
        banners.add(banner)
    }

    /**
     * Capas recuperadas para sacarlas de la pila: lo que queda, `gh stack modify` en la terminal,
     * se queda aqui hasta que salen. Si la pila necesita rebase, esa banda sale antes: modify no
     * abre una pila con capas divergidas.
     */
    private fun renderRemovals(state: StackState.Loaded) {
        val pending = service.removals.value[state.repo.root].orEmpty()
        val missing = state.missing.mapTo(HashSet()) { it.branch }
        state.snapshot.layers.filter { it.branch in pending && it.branch !in missing }.forEach { layer ->
            banners.add(
                banner(message("banner.remove", layer.branch), EditorNotificationPanel.Status.Info)
                    .withAction(message("action.copy.modify"), Helps.copyModify(layer.branch)) { StackFlows.copyModify() }
                    .withAction(message("action.dismiss"), Help(message("help.dismiss.remove", layer.branch))) {
                        service.forgetRemoval(state.repo.root, layer.branch)
                    }
            )
        }
    }

    /**
     * Capas fusionadas en GitHub cuya rama sigue aqui: el siguiente paso tras un merge, borrarlas
     * y poner el resto de la pila sobre el trunk, queda aqui hasta que se hace.
     */
    private fun renderMerged(state: StackState.Loaded) {
        val repository = service.repositoryFor(state.repo) ?: return
        val merged = StackFlows.mergedWithLocalBranch(repository, state.snapshot)
        if (merged.isEmpty()) return
        banners.add(
            banner(message("banner.merged", merged.joinToString(", "), state.snapshot.trunk), EditorNotificationPanel.Status.Info)
                .withAction(message("action.sync.prune"), Helps.syncAndPrune(state.snapshot.trunk)) { StackFlows.syncAndPrune(project) }
        )
    }

    /** Tras un rebase las ramas solo cambiaron en local: el siguiente paso, subirlas, queda aqui. */
    private fun renderPushPending(state: StackState.Loaded) {
        val layers = service.unpushedLayers(state)
        if (layers.isEmpty()) return
        val repository = service.repositoryFor(state.repo) ?: return
        banners.add(
            banner(message("banner.push", layers.joinToString(", ")), EditorNotificationPanel.Status.Info)
                .withAction(message("action.push.stack"), Helps.push()) { service.push(repository) }
        )
    }

    /** La primera vez que se ofrece un rebase upstack, que es y en que se diferencia del completo. */
    private fun showUpstackTip(trunk: String) {
        if (upstackTip != null) return
        val tip = GotItTooltip(UPSTACK_TIP_ID, message("tip.upstack.text", trunk), this)
            .withHeader(message("tip.upstack.header"))
        upstackTip = tip
        if (tip.canShow()) tip.show(banners, GotItTooltip.BOTTOM_MIDDLE)
    }

    private fun hideUpstackTip() {
        upstackTip?.let(Disposer::dispose)
        upstackTip = null
    }

    private fun renderEmptyText() {
        val text = list.emptyText
        text.clear()
        when (val current = state) {
            StackState.Loading -> text.text = message("state.loading")
            StackState.NoRepository -> text.text = message("state.no.repository")
            StackState.GhMissing -> {
                text.appendLine(message("state.gh.missing"))
                text.appendLine(message("link.install.gh"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
                    BrowserUtil.browse(Helps.GH_INSTALL_URL)
                }
                text.appendLine(message("link.configure.gh"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, UpstackConfigurable::class.java)
                }
            }
            StackState.ExtensionMissing -> {
                text.appendLine(message("state.extension.missing"))
                text.appendLink(message("link.install.extension"), Helps.installExtension().commands.single()) {
                    StackFlows.installExtension(project)
                }
            }
            is StackState.NotInStack -> {
                text.appendLine(message("state.not.in.stack", current.branch ?: "HEAD"))
                appendStartOrCheckout(text)
            }
            // Solo si no se pudo leer `.git/gh-stack`: con pilas, la lista no esta vacia.
            is StackState.InSeveralStacks -> {
                text.appendLine(message("state.several.stacks", current.branch))
                appendStartOrCheckout(text)
            }
            is StackState.Failed -> {
                text.appendLine(current.message.lineSequence().firstOrNull { it.isNotBlank() } ?: message("state.failed"))
                text.appendLink(message("action.retry"), Help.gh(GhCommands.view())) {
                    service.requestRefresh()
                }
                text.appendLine(message("notification.show.log"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
                    StackToolWindow.showLog(project)
                }
            }
            is StackState.Loaded -> Unit
        }
    }

    private fun appendStartOrCheckout(text: StatusText) {
        text.appendLink(message("link.start.stack"), Helps.initStack().commands.single()) { StackFlows.initStack(project) }
        text.appendLink(message("link.checkout.stack"), Helps.checkoutStack().commands.single()) { StackFlows.checkoutStackByInput(project) }
    }

    /** An issue that a merge was to close and is still open. */
    private fun renderLeftOpen(one: LeftOpen) {
        banners.add(
            banner(message("merge.issues.left", one.issue.named), EditorNotificationPanel.Status.Info)
                .withAction(message("merge.issues.close", one.issue.number.toString()), Help(message("help.merge.issues.close"), listOf(Help.gh(leftOpen.command(one))))) { leftOpen.close(one) }
                .withAction(message("action.dismiss"), Help(message("help.merge.issues.dismiss"))) { leftOpen.forget(one) }
        )
    }

    private fun banner(text: String, status: EditorNotificationPanel.Status): InlineBanner =
        InlineBanner(text, status).showCloseButton(false).apply { alignmentX = Component.LEFT_ALIGNMENT }

    /** Un boton de la banda con su ayuda al pasar el raton. */
    private fun InlineBanner.withAction(text: String, help: Help, action: () -> Unit): InlineBanner = apply {
        addAction(text, null, action).showHelp(help)
    }

    /** Un enlace de la lista vacia y, debajo y en gris, el comando que ejecuta. */
    private fun StatusText.appendLink(text: String, command: String, action: () -> Unit) {
        appendLine(text, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { action() }
        appendLine(command, SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES, null)
    }

    private fun secondary(text: String): JComponent = JBLabel(text).apply { foreground = UIUtil.getContextHelpForeground() }

    // ---------------------------------------------------------------- acciones de la lista

    /** Sobre una capa o una pila local, lo suyo; fuera de las filas o sobre la base, la pila entera. */
    private fun popupGroup(): String = when (list.selectedValue) {
        is StackRow.Layer, is StackRow.Local -> LAYER_POPUP_GROUP
        is StackRow.Trunk, null -> STACK_POPUP_GROUP
    }

    /** Doble clic o Enter: lo de esa fila. Con varias pilas elegidas no hay una sola que abrir. */
    private fun activateSelection() {
        val repository = state.repo?.let(service::repositoryFor) ?: return
        when (val row = list.selectedValuesList.singleOrNull()) {
            // Sin rama no hay checkout: recuperarla es lo que la vuelve a hacer util.
            is StackRow.Layer -> when {
                row.missing != null -> StackFlows.restoreBranches(project, listOf(row.missing))
                !row.layer.isCurrent -> service.checkout(repository, row.layer.branch)
            }
            is StackRow.Trunk -> if (!row.isCurrent) service.checkout(repository, row.name)
            is StackRow.Local -> if (row.opens) service.openStack() else activateLocal(repository, row.entry)
            null -> Unit
        }
    }

    /**
     * Una pila local: si la rama a sacar esta en local, checkout del IDE; si solo esta en el
     * remoto, `gh stack checkout`, que la trae; si no queda ninguna, ofrecer limpiarla. Si es
     * la rama actual no hay nada que hacer: el tooltip explica por que.
     */
    private fun activateLocal(repository: GitRepository, entry: LocalStackEntry) {
        val target = entry.checkoutTarget
        when {
            entry.isStale -> StackFlows.cleanUpStaleStack(project, entry)
            target == null || target == repository.currentBranchName -> Unit
            target in entry.localBranches -> service.checkout(repository, target)
            else -> StackFlows.checkoutStack(project, target, repository)
        }
    }

    private companion object {
        const val TOOLBAR_GROUP = "Upstack.Toolbar"
        const val TOOLBAR_PLACE = "UpstackToolbar"
        const val LAYER_POPUP_GROUP = "Upstack.Layer.Popup"
        const val STACK_POPUP_GROUP = "Upstack.Stack.Popup"
        const val POPUP_PLACE = "UpstackLayerPopup"
        const val CHECKS_ACTION = "Upstack.Checks"
        const val UPSTACK_TIP_ID = "upstack.rebase.upstack"
    }
}

/**
 * La lista de la pila. Sigue el ancho del viewport, sin barra horizontal: el renderer envuelve
 * cada fila a ese ancho, y cada vez que cambia se vuelven a medir las alturas. Tambien lleva
 * que filas estan desplegadas y atiende el chevron que las despliega ([ExpandToggle]) y la
 * pastilla de checks de cada capa ([Chip.CHECKS]), que abre sus checks.
 */
internal class StackList(
    private val rows: CollectionListModel<StackRow>,
    /** Se pulso la pastilla de checks de esta capa. */
    private val openChecks: (StackRow.Layer, MouseEvent) -> Unit,
    /** El tooltip de esa pastilla, o null si no hay que ensenar ninguno. */
    private val checksHelp: (StackRow.Layer) -> String?,
    /** The issues of that layer were clicked. */
    private val openIssues: (StackRow.Layer, MouseEvent) -> Unit,
) : JBList<StackRow>(rows) {

    /** Las filas desplegadas, por [StackRow.key]. */
    private val expanded = HashSet<String>()

    /** El ancho con el que se midieron las filas. */
    private var measuredWidth = -1

    init {
        cellRenderer = StackRowRenderer { it.key in expanded }
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        // Las filas ya caben enteras: el popup que ensena la fila recortada sobraria.
        setExpandableItemsEnabled(false)
        ToolTipManager.sharedInstance().registerComponent(this)
        val mouse = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount != 1 || !SwingUtilities.isLeftMouseButton(e)) return
                checksAt(e.point)?.let { layer ->
                    e.consume()
                    openChecks(layer, e)
                    return
                }
                issuesAt(e.point)?.let { layer ->
                    e.consume()
                    openIssues(layer, e)
                    return
                }
                val row = toggleAt(e.point) ?: return
                if (!expanded.remove(row.key)) expanded += row.key
                rows.allContentsChanged()
                e.consume()
            }

            override fun mouseMoved(e: MouseEvent) {
                val under = hit(e.point)?.second
                val hand = under is ExpandToggle || (under != null && Chip.isChecks(under)) || Chip.isIssues(under)
                if (hand != (cursor.type == Cursor.HAND_CURSOR)) {
                    cursor = if (hand) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else null
                }
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
        // As in a tree: the right arrow unfolds the row and the left one folds it.
        for ((key, open) in listOf(KeyEvent.VK_RIGHT to true, KeyEvent.VK_LEFT to false)) registerKeyboardAction({
            val row = selectedValue
            if (row != null && (if (open) expanded.add(row.key) else expanded.remove(row.key))) rows.allContentsChanged()
        }, KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
    }

    override fun getScrollableTracksViewportWidth(): Boolean = true

    /**
     * Selecciona la fila bajo [point] o, si no hay ninguna, quita la seleccion. Si la fila ya
     * estaba seleccionada no cambia nada: con varias pilas elegidas, el menu es el de todas. El
     * menu por teclado se abre dentro de la fila seleccionada, asi que ahi tampoco.
     */
    fun selectAt(point: Point) {
        val index = locationToIndex(point)
        when {
            index < 0 || getCellBounds(index, index)?.contains(point) != true -> clearSelection()
            !isSelectedIndex(index) -> selectedIndex = index
        }
    }

    /**
     * Cambiar de ancho tira las alturas aqui mismo: `JList` las guarda y no se entera de que el
     * renderer envuelve el texto con otro ancho. Solo el ancho: si cambia el alto no hay nada
     * que remedir.
     */
    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        if (width == measuredWidth) return
        measuredWidth = width
        rows.allContentsChanged()
    }

    override fun getToolTipText(event: MouseEvent): String? {
        toggleAt(event.point)?.let { return message(if (it.key in expanded) "tooltip.collapse" else "tooltip.expand") }
        checksAt(event.point)?.let { layer -> checksHelp(layer)?.let { return it } }
        issuesAt(event.point)?.let { return issuesHelp(it.details?.issues.orEmpty()).html }
        val index = locationToIndex(event.point)
        if (index < 0 || getCellBounds(index, index)?.contains(event.point) != true) return null
        return model.getElementAt(index).tooltip()
    }

    /** La fila cuyo chevron esta bajo [point], o null. */
    fun toggleAt(point: Point): StackRow? = hit(point)?.takeIf { it.second is ExpandToggle }?.first

    /** La capa cuya pastilla de checks esta bajo [point], o null. */
    fun checksAt(point: Point): StackRow.Layer? =
        hit(point)?.takeIf { (_, under) -> under != null && Chip.isChecks(under) }?.first as? StackRow.Layer

    /** The layer whose issues are under [point], or null. */
    fun issuesAt(point: Point): StackRow.Layer? = hit(point)?.takeIf { Chip.isIssues(it.second) }?.first as? StackRow.Layer

    /**
     * La fila bajo [point] y el componente de su dibujo que queda debajo. Se prepara la fila como
     * se pinta, se coloca en su celda y se busca el componente; null fuera de las filas.
     */
    private fun hit(point: Point): Pair<StackRow, Component?>? {
        val index = locationToIndex(point)
        if (index < 0) return null
        val bounds = getCellBounds(index, index)?.takeIf { it.contains(point) } ?: return null
        val row = model.getElementAt(index)
        val cell = cellRenderer.getListCellRendererComponent(this, row, index, isSelectedIndex(index), false)
        cell.setBounds(0, 0, bounds.width, bounds.height)
        layOut(cell)
        return row to SwingUtilities.getDeepestComponentAt(cell, point.x - bounds.x, point.y - bounds.y)
    }

    private fun layOut(component: Component) {
        if (component !is Container) return
        component.doLayout()
        component.components.forEach(::layOut)
    }
}
