package com.upstack.ui.stack

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.MergeMethod
import com.upstack.stack.GhCall
import com.upstack.stack.MergeBlock
import com.upstack.stack.MergeCandidate
import com.upstack.stack.MergeChoice
import com.upstack.stack.MergePlans
import com.upstack.stack.MergeSettings
import com.upstack.stack.MergeTargets
import com.upstack.stack.OnMerge
import com.upstack.stack.PrState
import com.upstack.stack.StackLayer
import com.upstack.stack.StackState
import com.upstack.ui.issues.textOf
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.IssueIcon
import com.upstack.ui.kit.LayerStatus
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.growToFit
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import com.upstack.ui.pr.MergeMethods
import com.upstack.ui.pr.mergeChips
import com.upstack.ui.pr.mergeWarnings
import java.awt.BorderLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * *Merge Up to Here…* y *Merge Stack…*: hasta que PR se fusiona, que capas entran (con su review
 * y su CI) y con que metodo. Es la confirmacion: nada se fusiona sin pulsar el boton.
 *
 * [settings]: lo que admite el repositorio; null si no se pudo leer, y entonces se ofrecen los
 * tres metodos y GitHub lo comprueba al fusionar. Con cola de merge no se elige metodo.
 *
 * [plan]: los comandos de una eleccion, los mismos que se ejecutan (MergePlans.calls): el merge y,
 * antes, la label de capa final si Settings lo pide.
 */
internal class MergeStackDialog(
    project: Project,
    private val state: StackState.Loaded,
    private val targets: MergeTargets,
    private val settings: MergeSettings?,
    lastMethod: MergeMethod?,
    private val initial: MergeCandidate,
    private val plan: (MergeChoice) -> List<GhCall>,
) : DialogWrapper(project) {

    private val trunk = targets.trunk

    /** Arriba la cima, como en la ventana Stacks. */
    private val upTo = ComboBox(targets.candidates.asReversed().toTypedArray()).apply {
        renderer = textListCellRenderer("") { "#${it.number} ${it.layer.branch}" }
        selectedItem = initial
    }
    private val ways = MergeMethods(settings, lastMethod) { update() }
    private val rows = state.snapshot.layers
        .filter { !it.isMerged && state.detailsOf(it)?.state != PrState.MERGED }
        .map(::LayerRow)
    private val warning = WrappingText(icon = AllIcons.General.Warning)
    private val issues = WrappingText(icon = IssueIcon(StackColors.READY))
    private val preview = CommandPreview()

    val choice: MergeChoice
        get() = MergeChoice(target, ways.chosen)

    private val target: MergeCandidate get() = upTo.item ?: initial

    /** What it does to the issues of the stack. */
    val onMerge: OnMerge get() = OnMerge.of(state.snapshot.layers.mapNotNull(state::detailsOf), targets.upTo(target).mapTo(HashSet()) { it.number })

    init {
        title = message("merge.title")
        upTo.addActionListener { update() }
        init()
        update()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { cell(WrappingText(message("merge.intro", trunk))).align(AlignX.FILL).resizableColumn() }
        row(message("merge.up.to")) { cell(upTo).align(AlignX.FILL) }.topGap(TopGap.SMALL)
        row {
            val graph = DialogGraph().apply {
                rows.asReversed().forEachIndexed { index, row -> add(row.component(lineAbove = index > 0)) }
                addBase(trunk, lineAbove = rows.isNotEmpty())
            }
            cell(ScrollPaneFactory.createScrollPane(graph, true)).align(Align.FILL)
        }.resizableRow()
        targets.blocker?.let { blocker ->
            row { note(message("merge.blocked", describe(blocker.layer), mergeBlockText(blocker.reason)), AllIcons.General.Information) }
        }
        row { cell(warning).align(AlignX.FILL).resizableColumn() }
        row { cell(issues).align(AlignX.FILL).resizableColumn() }
        when {
            ways.queue -> row { note(message("merge.queue", trunk), AllIcons.General.Information) }.topGap(TopGap.SMALL)
            else -> {
                // Las casillas solo se agrupan dentro de buttonsGroup: el UI DSL no admite otra cosa.
                buttonsGroup(message("merge.method")) {
                    ways.buttons.values.forEach { button -> row { cell(button) } }
                }
                if (settings == null) row { note(message("merge.settings.unknown"), AllIcons.General.Information) }
            }
        }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL)
    }

    override fun getPreferredFocusedComponent(): JComponent = upTo

    private fun Row.note(text: String, icon: Icon) =
        cell(WrappingText(text, icon)).align(AlignX.FILL).resizableColumn()

    private fun update() {
        val included = targets.upTo(target)
        val numbers = included.mapTo(HashSet()) { it.number }
        rows.forEach { it.update(it.layer.pr?.number in numbers) }

        warning.text = mergeWarnings(included.map { it.number to it.details }, trunk)
        warning.isVisible = warning.text.isNotEmpty()
        issues.text = textOf(onMerge)
        issues.isVisible = issues.text.isNotEmpty()
        setOKButtonText(message(if (ways.queue) "merge.ok.queue" else "merge.ok", included.size))

        val calls = plan(choice)
        upTo.showHelp(Help(message("help.merge.up.to", trunk), calls.map { Help.gh(it.args) }))
        ways.showHelp { listOf(Help.gh(GhCommands.merge(target.number, it))) }
        preview.show(calls.map { it.args })
        // La nota de avisos aparece y desaparece.
        growToFit()
    }

    private fun describe(layer: StackLayer): String = layer.pr?.let { "#${it.number} ${layer.branch}" } ?: layer.branch

    /** Una capa: rama, PR, estado, review y CI, y a la derecha si entra en el merge o por que no. */
    private inner class LayerRow(val layer: StackLayer) {

        private val details = state.detailsOf(layer)
        private val status = LayerStatus.of(layer, details)
        private val candidate = targets.candidateOf(layer.branch)
        private val fate = JBLabel().apply { font = JBFont.small() }

        fun update(merges: Boolean) {
            val block = targets.blocker?.takeIf { it.layer == layer }?.reason
            fate.text = when {
                merges -> message("merge.fate.merges")
                block != null -> mergeBlockText(block)
                else -> message("merge.fate.stays")
            }
            fate.foreground = if (merges) StackColors.MERGED else NamedColorUtil.getInactiveTextColor()
        }

        fun component(lineAbove: Boolean): JComponent {
            val name = textLabel(layer.branch).apply { if (layer.isCurrent) font = JBFont.label().asBold() }
            val left = JPanel(HorizontalLayout(JBUI.scale(6))).apply {
                isOpaque = false
                add(name)
                layer.pr?.let { add(secondary("#${it.number}")) }
                add(Chip.status(status.text, status.color))
            }
            val header = JPanel(BorderLayout(JBUI.scale(12), 0)).apply {
                isOpaque = false
                add(left, BorderLayout.CENTER)
                add(fate, BorderLayout.EAST)
            }
            val node = Rail.Node(if (candidate != null) Rail.Shape.FILLED else Rail.Shape.RING, status.color)
            return graphRow(header, badges(), null, node, lineAbove, lineBelow = true)
        }

        /** El titulo y, debajo, review, CI y conflictos: lo que GitHub mira al fusionar. */
        private fun badges(): JComponent? {
            val info = details ?: return null
            val chips = mergeChips(info)
            val title = info.title.takeIf { it.isNotBlank() }?.let { secondary(it).apply { font = JBFont.small() } }
            if (chips.isEmpty()) return title
            return JPanel(HorizontalLayout(JBUI.scale(4))).apply {
                isOpaque = false
                title?.let(::add)
                chips.forEach(::add)
            }
        }

        private fun secondary(text: String) = textLabel(text).apply { foreground = NamedColorUtil.getInactiveTextColor() }
    }
}

/** Por que una capa no se puede fusionar, en la fila del dialogo y en los avisos. */
internal fun mergeBlockText(block: MergeBlock): String = when (block) {
    MergeBlock.DRAFT -> message("merge.block.draft")
    MergeBlock.CLOSED -> message("merge.block.closed")
    MergeBlock.UNPUBLISHED -> message("merge.block.unpublished")
    MergeBlock.UNKNOWN -> message("merge.block.unknown")
}
