package com.upstack.ui.stack

import com.intellij.codeInsight.AutoPopupController
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.popup.ListSeparator
import com.intellij.ui.GroupedComboBoxRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.textCompletion.TextFieldWithCompletion
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.BranchNameProblem
import com.upstack.gh.GhCommands
import com.upstack.stack.AddBranch
import com.upstack.stack.AddBranchKind
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueLink
import com.upstack.stack.LocalStackEntry
import com.upstack.stack.Plan
import com.upstack.stack.Position
import com.upstack.stack.StackPlans
import com.upstack.ui.issues.IssuePick
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.growToFit
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import git4idea.repo.GitRepository
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

internal fun branchProblemText(problem: BranchNameProblem, name: String): String = when (problem) {
    BranchNameProblem.EMPTY -> message("branch.problem.empty")
    BranchNameProblem.WHITESPACE -> message("branch.problem.whitespace", name)
    BranchNameProblem.CHARACTERS -> message("branch.problem.characters", name)
    BranchNameProblem.BOUNDARY -> message("branch.problem.boundary", name)
    BranchNameProblem.SEQUENCE -> message("branch.problem.sequence", name)
}

/**
 * `gh stack init [--base rama] capas...`. La base puede ser cualquier rama: el trunk, una
 * rama de release, la de un companero o una capa de otra pila. Si solo existe en el remoto,
 * gh-stack la trae. Por defecto se propone la rama actual, como `git checkout -b`.
 *
 * Debajo de los campos, la pila que va a quedar pintada como en la ventana Stacks: asi se
 * ve el orden de las capas y cuales se crean y cuales se adoptan.
 *
 * [leaveLayerFor]: la rama actual es capa de otra pila y gh-stack no deja iniciar desde
 * ahi; antes se hace checkout de esa rama (el trunk de la pila actual).
 *
 * [tracked]: las pilas que gh-stack sigue en local. Una capa con el nombre de una rama de
 * otra pila activa no se puede crear; si esa pila ya no tiene ramas (se borraron a mano),
 * se olvida primero —[forgetFirst]— y se ofrece recuperar sus ramas en su ultimo commit
 * —[restore]— para no perder su trabajo. [from]: donde se vuelve tras olvidarla.
 */
internal class InitStackDialog(
    project: Project,
    repository: GitRepository,
    layersSuggestion: String?,
    baseSuggestion: String?,
    private val leaveLayerFor: String?,
    private val tracked: List<LocalStackEntry> = emptyList(),
    private val from: Position = Position(repository.currentBranchName, repository.currentRevision),
    /** Las ramas del proyecto que se autocompletan en el campo de capas (ver [StackPlans.initSuggestions]). */
    internal val suggestions: List<AddBranch> = emptyList(),
    github: GitHubRepo? = null,
) : DialogWrapper(project) {

    internal val pick = IssuePick(project, github, "feat/", disposable) { name -> branchesField.text = name }
    val issue: IssueLink? get() = pick.issue

    private val byName = suggestions.associateBy { it.name }
    private val localBranches = repository.branches.localBranches.map { it.name }.toSet()
    private val staleNote = JBLabel("", AllIcons.General.Warning, JBLabel.LEFT)
    private val restoreBox = JBCheckBox("", true)

    // Varias ramas separadas por espacios: se sugiere la palabra que se esta escribiendo, como
    // en Add Layer (el prefijo del proveedor es lo que va tras el ultimo espacio).
    private val branchesField = TextFieldWithCompletion(
        project,
        BranchSuggestions(suggestions),
        layersSuggestion.orEmpty(),
        true, // oneLineMode
        true, // autoPopup
        true, // forceAutoPopup: al escribir
        true, // showHint: instala el AUTO_POPUP_ON_FOCUS_GAINED de abajo
    )
    private val baseCombo: ComboBox<BaseOption>
    private val stackPreview = StackPreview()
    private val preview = CommandPreview()

    val branches: List<String> get() = branchesField.text.trim().split(WHITESPACE).filter { it.isNotEmpty() }

    private val baseOption: BaseOption get() = baseCombo.selectedItem as? BaseOption ?: BaseOption(null)

    val base: String? get() = baseOption.branch

    /** Pilas sin ramas que registran alguno de los nombres elegidos: se olvidan antes del init. */
    val forgetFirst: List<LocalStackEntry>
        get() = branches.toSet().let { names -> tracked.filter { it.isStale && it.stack.branches.any(names::contains) } }

    /** Ramas elegidas que se recuperan en su ultimo commit conocido, por nombre. */
    val restore: Map<String, String>
        get() = if (!restoreBox.isSelected) emptyMap() else restorable()

    private fun restorable(): Map<String, String> {
        val names = branches.toSet()
        return forgetFirst.flatMap { it.restorable.entries }.filter { it.key in names }.associate { it.key to it.value }
    }

    /** Capas que solo estan en un remoto (nombre -> `origin/nombre`): antes del init se crea la local que la sigue. */
    private val tracking: Map<String, String>
        get() {
            val restored = restore.keys
            return branches.filterNot { it in restored }.mapNotNull { name ->
                byName[name]?.takeIf { it.kind == AddBranchKind.REMOTE }?.remoteBranch?.let { name to it }
            }.toMap()
        }

    /** Toda la secuencia: olvidar las pilas sin ramas, recuperar ramas, seguir las remotas y `gh stack init`. */
    fun plan(): Plan? {
        var plan = Plan(emptyList())
        for (entry in forgetFirst) plan = plan.then(StackPlans.forget(entry.stack, from) ?: return null)
        return plan.then(StackPlans.restore(restore)).then(StackPlans.init(branches, base, tracking))
    }

    init {
        title = message("init.title")
        setOKButtonText(message("init.ok"))
        // El ancho de antes, el de un campo de 32 columnas: el editor no crece con lo escrito.
        branchesField.setPreferredWidth(JBTextField(32).preferredSize.width)
        branchesField.addSettingsProvider {
            it.caretModel.moveToOffset(it.document.textLength)
            // Con capas ya propuestas, la lista se abre al escribir, no al entrar.
            if (suggestions.isNotEmpty() && it.document.textLength == 0) it.putUserData(AutoPopupController.AUTO_POPUP_ON_FOCUS_GAINED, true)
        }
        // Tan ancho como el campo de capas: una rama remota de nombre largo no ensancha el dialogo.
        baseCombo = baseCombo(repository, branchesField, baseSuggestion, ::updatePreview)
        restoreBox.showHelp(Help(message("help.init.restore"), listOf("git branch BRANCH COMMIT")))
        branchesField.onChange(::updatePreview)
        restoreBox.addActionListener { updatePreview() }
        init()
        updatePreview()
    }

    override fun createCenterPanel(): JComponent = panel {
        row(message("init.base")) {
            cell(baseCombo).align(AlignX.FILL)
        }
        row(message("init.branches")) {
            cell(branchesField).align(AlignX.FILL).comment(message("init.branches.comment"))
        }
        row("") { cell(pick.component) }
        // Etiqueta vacia: la vista previa queda en la columna de los campos.
        row("") {
            cell(stackPreview).align(AlignX.FILL)
        }
        if (leaveLayerFor != null) {
            row {
                cell(WrappingText(message("init.leave.layer", leaveLayerFor), AllIcons.General.Information))
                    .align(AlignX.FILL).resizableColumn()
            }
        }
        row { cell(staleNote) }
        row { cell(restoreBox) }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL)
    }

    override fun getPreferredFocusedComponent(): JComponent = branchesField

    /** Escribe [text] en el campo de capas, como el usuario. Los tests no pueden teclear en un dialogo sin pantalla. */
    internal fun enterNames(text: String) {
        branchesField.text = text
    }

    // Publica: los tests comprueban que las capas que escriben valen.
    public override fun doValidate(): ValidationInfo? {
        val names = branches
        if (names.isEmpty()) return ValidationInfo(message("branch.problem.empty"), branchesField)
        for (name in names) {
            GhCommands.branchNameProblem(name)?.let { return ValidationInfo(branchProblemText(it, name), branchesField) }
        }
        names.groupBy { it }.entries.firstOrNull { it.value.size > 1 }?.let {
            return ValidationInfo(message("init.duplicate", it.key), branchesField)
        }
        base?.let { base -> if (base in names) return ValidationInfo(message("init.base.in.branches", base), branchesField) }
        // Una rama de otra pila activa: gh-stack la rechaza con «already exists in a stack».
        tracked.filterNot { it.isStale }.firstNotNullOfOrNull { entry ->
            names.firstOrNull { it in entry.stack.branches }?.let { it to entry }
        }?.let { (name, entry) ->
            return ValidationInfo(message("init.in.active.stack", name, describe(entry)), branchesField)
        }
        if (forgetFirst.isNotEmpty() && plan() == null) return ValidationInfo(message("init.detached"), branchesField)
        return null
    }

    private fun updatePreview() {
        val stale = forgetFirst
        staleNote.isVisible = stale.isNotEmpty()
        staleNote.text = message("init.forget.first", stale.flatMap { it.stack.branches }.filter { it in branches }.joinToString(", "))
        val restorable = restorable()
        restoreBox.isVisible = restorable.isNotEmpty()
        restoreBox.text = message("init.restore", restorable.entries.joinToString(", ") { "${it.key} (${it.value.take(7)})" })

        val steps = plan()?.calls?.dropLast(1).orEmpty().map { GhCommands.display(it.args, it.tool) }
        val init = GhCommands.display(GhCommands.init(branches.ifEmpty { listOf("…") }, base))
        preview.showLines(listOfNotNull(leaveLayerFor?.let { "git checkout $it" }) + steps + init)
        stackPreview.show(branches, baseOption, localBranches + restore.keys + tracking.keys)
        // La vista previa crece con cada capa: el dialogo crece con ella, nunca encoge.
        growToFit()
    }

    /** Icono de rama y, en gris, el remoto de las que solo estan alli o «current». Locales y remotas, separadas. */
    internal class BaseOptionRenderer(
        combo: JComponent,
        private val current: String?,
        // Collection y no List: dentro de la clase, List es GroupedElementsRenderer.List.
        options: Collection<BaseOption>,
    ) : GroupedComboBoxRenderer<BaseOption?>(combo) {

        private val firstLocal = options.firstOrNull { it.branch != null && it.remoteOnly == null }
        private val firstRemote = options.firstOrNull { it.remoteOnly != null }

        override fun getText(item: BaseOption?): String = item?.branch ?: message("init.base.default")

        override fun getSecondaryText(item: BaseOption?): String? = when {
            item?.remoteOnly != null -> item.remoteOnly
            item?.branch != null && item.branch == current -> message("init.base.current")
            else -> null
        }

        override fun getIcon(item: BaseOption?): Icon = AllIcons.Vcs.Branch

        override fun separatorFor(value: BaseOption?): ListSeparator? = when (value) {
            null -> null
            firstLocal -> ListSeparator(message("init.base.group.local"))
            firstRemote -> ListSeparator(message("init.base.group.remote"))
            else -> null
        }
    }

    internal companion object {
        private val WHITESPACE = Regex("\\s+")

        private fun describe(entry: LocalStackEntry): String = (listOf(entry.stack.trunk) + entry.stack.branches).joinToString(" ← ")

        /**
         * La rama por defecto, luego las locales y despues las que solo estan en un remoto
         * (por su nombre corto: `develop`, no `origin/develop`, que es lo que espera gh-stack).
         */
        fun baseOptions(repository: GitRepository): List<BaseOption> {
            val local = repository.branches.localBranches.map { it.name }.toSortedSet()
            val remote = repository.branches.remoteBranches
                .filter { it.nameForRemoteOperations != "HEAD" && it.nameForRemoteOperations !in local }
                .distinctBy { it.nameForRemoteOperations }
                .sortedBy { it.nameForRemoteOperations }
                .map { BaseOption(it.nameForRemoteOperations, it.remote.name) }
            return listOf(BaseOption(null)) + local.map { BaseOption(it) } + remote
        }
    }
}

/**
 * La pila que va a crear `gh stack init`, con el grafo de la ventana Stacks: las capas de
 * arriba abajo y la base al final. Las ramas que ya existen se adoptan; las demas, nuevas.
 */
private class StackPreview : JPanel(VerticalLayout(0)) {

    init {
        isOpaque = false
    }

    fun show(layers: List<String>, base: BaseOption, existing: Set<String>) {
        removeAll()
        if (layers.isEmpty()) {
            val hint = secondary(message("init.preview.empty")).apply { font = JBFont.label().asItalic() }
            add(graphRow(hint, null, null, Rail.Node(Rail.Shape.RING, StackColors.DRAFT), lineAbove = false, lineBelow = true))
        }
        layers.asReversed().forEachIndexed { index, branch ->
            val adopted = branch in existing
            val color = if (adopted) StackColors.DRAFT else StackColors.READY
            val line = line(JLabel(branch), Chip.status(message(if (adopted) "init.preview.existing" else "init.preview.new"), color))
            add(graphRow(line, null, null, Rail.Node(Rail.Shape.RING, color), lineAbove = index > 0, lineBelow = true))
        }
        val name = base.branch?.let(::JLabel) ?: secondary(message("init.base.default")).apply { font = JBFont.label().asItalic() }
        val fetched = base.remoteOnly?.let { secondary(message("init.preview.fetched", it)) }
        val line = line(*listOfNotNull(name, Chip.status(message("layer.trunk"), StackColors.DRAFT), fetched).toTypedArray())
        add(graphRow(line, null, null, Rail.Node(Rail.Shape.SQUARE, StackColors.DRAFT), lineAbove = true, lineBelow = false))
        revalidate()
        repaint()
    }

    private fun line(vararg parts: JComponent): JComponent =
        JPanel(HorizontalLayout(JBUI.scale(6))).apply {
            isOpaque = false
            parts.forEach(::add)
        }

    private fun secondary(text: String) = JLabel(text).apply { foreground = NamedColorUtil.getInactiveTextColor() }
}
