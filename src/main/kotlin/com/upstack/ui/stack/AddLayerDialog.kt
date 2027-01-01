package com.upstack.ui.stack

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.lookup.CharFilter
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.psi.codeStyle.NameUtil
import com.intellij.ui.TextFieldWithAutoCompletionListProvider
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.text.matching.MatchingMode
import com.intellij.util.textCompletion.TextFieldWithCompletion
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.LayerCommit
import com.upstack.gh.Staging
import com.upstack.stack.AddBranch
import com.upstack.stack.AddBranchKind
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueLink
import com.upstack.stack.LayerPlans
import com.upstack.stack.Plan
import com.upstack.stack.StackLayer
import com.upstack.stack.StackState
import com.upstack.ui.issues.IssuePick
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.growToFit
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import javax.swing.Icon
import javax.swing.JComponent

/**
 * `gh stack add rama`, con el commit opcional de `-A`/`-u`/`-m`. Si no se esta en la capa
 * superior, antes `gh stack top`: gh-stack solo anade encima de la pila.
 *
 * El nombre se autocompleta con [suggestions], las ramas del proyecto, locales y remotas (ver
 * [LayerPlans.addSuggestions]): gh-stack adopta una existente tal cual, sin rebase sobre la de
 * arriba. Son sugerencias: vale cualquier otro nombre, y entonces gh-stack crea la rama.
 */
internal class AddLayerDialog(
    project: Project,
    private val state: StackState.Loaded,
    private val top: StackLayer,
    private val needsTop: Boolean,
    private val topIsEmpty: Boolean,
    private val suggestions: List<AddBranch>,
    github: GitHubRepo? = null,
) : DialogWrapper(project) {

    /** Its name follows the one of the layer under it, as what is proposed in the field. */
    internal val pick = IssuePick(project, github, prefixOf(top.branch).ifEmpty { "feat/" }, disposable) { name -> branchField.text = name }
    val issue: IssueLink? get() = pick.issue

    private val byName = suggestions.associateBy { it.name }

    // Las sugerencias salen solas, al entrar en el campo y al escribir, aunque el IDE tenga
    // desactivado *Show suggestions as you type*. TextFieldWithAutoCompletion.create no las fuerza.
    private val branchField = TextFieldWithCompletion(
        project,
        BranchSuggestions(suggestions),
        prefixOf(top.branch),
        true, // oneLineMode
        true, // autoPopup
        true, // forceAutoPopup: al escribir
        true, // showHint: instala el AUTO_POPUP_ON_FOCUS_GAINED de abajo
    )
    private val adoptNote = WrappingText(icon = AllIcons.General.Information)
    private val commitBox = JBCheckBox(message("add.commit"))
    private val messageField = JBTextField(32)
    private val stagingAll = JBRadioButton(message("add.staging.all"), true)
    private val stagingTracked = JBRadioButton(message("add.staging.tracked"))
    private val stagingStaged = JBRadioButton(message("add.staging.staged"))
    private val emptyWarning = WrappingText(message("add.empty.top", top.branch), AllIcons.General.Warning)
    private val preview = CommandPreview()

    val branch: String get() = branchField.text.trim()

    /** La rama escrita, si es una del proyecto. */
    private val chosen: AddBranch? get() = byName[branch]

    /** Lo que se ejecuta (ver [LayerPlans.add]). */
    val plan: Plan get() = LayerPlans.add(branch, commit, needsTop, chosen?.remoteBranch)

    val commit: LayerCommit?
        get() = if (commitBox.isSelected) LayerCommit(messageField.text.trim(), staging) else null

    private val staging: Staging
        get() = when {
            stagingTracked.isSelected -> Staging.TRACKED
            stagingStaged.isSelected -> Staging.STAGED
            else -> Staging.ALL
        }

    init {
        title = message("add.title")
        setOKButtonText(message("add.ok"))
        // El editor del campo se crea al mostrarse: es entonces cuando el cursor va tras el prefijo
        // y las sugerencias se piden al entrar en el campo, ya con el prefijo escrito.
        branchField.addSettingsProvider {
            it.caretModel.moveToOffset(it.document.textLength)
            if (suggestions.isNotEmpty()) it.putUserData(AutoPopupController.AUTO_POPUP_ON_FOCUS_GAINED, true)
        }
        branchField.onChange(::update)
        messageField.onChange(::update)
        commitBox.addActionListener { update() }
        listOf(stagingAll, stagingTracked, stagingStaged).forEach { it.addActionListener { update() } }
        commitBox.showHelp(Help(message("help.add.commit"), listOf("gh stack add -m MESSAGE BRANCH")))
        stagingAll.showHelp(Help(message("help.add.staging.all"), listOfNotNull(Staging.ALL.flag)))
        stagingTracked.showHelp(Help(message("help.add.staging.tracked"), listOfNotNull(Staging.TRACKED.flag)))
        stagingStaged.showHelp(Help(message("help.add.staging.staged"), listOfNotNull(Staging.STAGED.flag)))
        init()
        update()
    }

    /** El panel del centro. Sin pantalla, `contentPanel` es null: los tests miden este. */
    internal lateinit var center: JComponent
        private set

    override fun createCenterPanel(): JComponent = panel {
        val pr = top.pr?.let { " (#${it.number})" }.orEmpty()
        row(message("add.on.top")) {
            cell(JBLabel(top.branch + pr).apply { font = JBFont.label().asBold() })
        }
        if (needsTop) {
            row {
                cell(WrappingText(message("add.needs.top", state.snapshot.currentBranch, top.branch), AllIcons.General.Information))
                    .align(AlignX.FILL).resizableColumn()
            }
        }
        row(message("add.branch")) {
            cell(branchField).align(AlignX.FILL)
        }
        row("") { cell(pick.component) }
        row { cell(adoptNote).align(AlignX.FILL).resizableColumn() }
        row { cell(commitBox) }
        indent {
            row(message("add.message")) { cell(messageField).align(AlignX.FILL) }
            // El DSL exige que los radio buttons vivan en un buttonsGroup: es el que crea su ButtonGroup.
            buttonsGroup {
                row {
                    cell(stagingAll)
                    cell(stagingTracked)
                    cell(stagingStaged)
                }
            }
            row { cell(emptyWarning).align(AlignX.FILL).resizableColumn() }
        }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }
    }.also { center = it }

    override fun getPreferredFocusedComponent(): JComponent = branchField

    /** Escribe [name] en el campo, como el usuario. Los tests no pueden teclear en un dialogo sin pantalla. */
    internal fun enterName(name: String) {
        branchField.text = name
    }

    // Publica: los tests comprueban que el nombre que escriben vale.
    public override fun doValidate(): ValidationInfo? {
        GhCommands.branchNameProblem(branch)?.let { return ValidationInfo(branchProblemText(it, branch), branchField) }
        if (state.snapshot.layers.any { it.branch == branch } || branch == state.snapshot.trunk) {
            return ValidationInfo(message("add.exists", branch), branchField)
        }
        if (chosen?.kind == AddBranchKind.OTHER_STACK) return ValidationInfo(message("add.other.stack", branch), branchField)
        if (commitBox.isSelected && messageField.text.isBlank()) return ValidationInfo(message("add.message.empty"), messageField)
        return null
    }

    private fun update() {
        val committing = commitBox.isSelected
        listOf(messageField, stagingAll, stagingTracked, stagingStaged).forEach { it.isEnabled = committing }
        emptyWarning.isVisible = committing && topIsEmpty
        val chosen = chosen
        adoptNote.isVisible = chosen?.usable == true
        adoptNote.text = when (chosen?.kind) {
            AddBranchKind.REMOTE -> message("add.adopt.remote", branch, top.branch, chosen.remoteBranch.orEmpty())
            else -> message("add.adopt", branch, top.branch)
        }
        val shown = commit?.let { if (it.message.isEmpty()) it.copy(message = "…") else it }
        preview.showLines(Help.of(LayerPlans.add(branch.ifEmpty { "…" }, shown, needsTop, chosen?.remoteBranch).calls))
        // Un aviso que aparece no cabe en el alto de antes: el dialogo crece, nunca encoge.
        growToFit()
    }

    internal companion object {
        /** `feat/payment-domain` -> `feat/`: la capa nueva suele seguir la convencion de la anterior. */
        fun prefixOf(branch: String): String = branch.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    }
}

/**
 * Las sugerencias de *Add Layer…*: cada rama dice a la derecha que es. Las que `gh stack add` no
 * acepta salen al final y en gris: se ven, pero el dialogo no deja usarlas.
 *
 * Se buscan como en el popup de ramas del IDE (ver [BranchMatcher]), y `/`, `.` o `-` siguen
 * filtrando: por defecto, `/` cerraria la lista y `.` insertaria la rama elegida.
 */
internal class BranchSuggestions(items: List<AddBranch>) : TextFieldWithAutoCompletionListProvider<AddBranch>(items) {

    override fun getLookupString(item: AddBranch): String = item.name

    override fun getIcon(item: AddBranch): Icon = AllIcons.Vcs.Branch

    override fun getTypeText(item: AddBranch): String = when (item.kind) {
        AddBranchKind.LOCAL -> message("add.kind.local")
        AddBranchKind.REMOTE -> item.remote.orEmpty()
        AddBranchKind.THIS_STACK -> message("add.kind.this.stack")
        AddBranchKind.OTHER_STACK -> message("add.kind.other.stack")
    }

    // El orden de la lista: el mismo que LayerPlans.addSuggestions.
    override fun compare(item1: AddBranch, item2: AddBranch): Int = compareValuesBy(item1, item2, { !it.usable }, { it.name })

    override fun createLookupBuilder(item: AddBranch): LookupElementBuilder =
        super.createLookupBuilder(item).let { if (item.usable) it else it.withItemTextForeground(NamedColorUtil.getInactiveTextColor()) }

    override fun createPrefixMatcher(prefix: String): PrefixMatcher = BranchMatcher(prefix)

    // Un nombre de rama no lleva espacios: con uno se cierra la lista sin insertar nada.
    override fun acceptChar(c: Char): CharFilter.Result =
        if (c.isWhitespace()) CharFilter.Result.HIDE_LOOKUP else CharFilter.Result.ADD_TO_PREFIX

    /**
     * Por palabras, en cualquier parte del nombre y sin mirar mayusculas: `feat/pay` encuentra
     * `feat/business-configuration-pay-runs`, y `pay`, cualquier rama con esa palabra. El del
     * padre solo busca el texto tal cual.
     */
    private class BranchMatcher(prefix: String) : PrefixMatcher(prefix) {
        private val matcher = NameUtil.buildMatcher("*$prefix", MatchingMode.IGNORE_CASE)

        override fun prefixMatches(name: String): Boolean = matcher.matches(name)

        override fun isStartMatch(name: String): Boolean = name.startsWith(prefix, ignoreCase = true)

        override fun matchingDegree(string: String): Int = matcher.matchingDegree(string)

        override fun cloneWithPrefix(prefix: String): PrefixMatcher = if (prefix == this.prefix) this else BranchMatcher(prefix)
    }
}
