package com.upstack.ui.stack

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.upstack.UpstackBundle.message
import com.upstack.stack.Checkouts
import com.upstack.stack.GitHubRepo
import com.upstack.stack.PrFile
import com.upstack.stack.PrText
import com.upstack.stack.PublishPlans
import com.upstack.stack.PublishedLayer
import com.upstack.stack.StackLayer
import com.upstack.stack.StackSnapshot
import com.upstack.stack.TiedIssue
import com.upstack.ui.issues.PublishIssues
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.PrTextEditor
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import java.nio.file.Path
import javax.swing.JComponent

/**
 * *Publish as Draft…* / *Publish Ready for Review…* desde el menu de una capa sin PR: su titulo
 * (el nombre de la rama) y su descripcion (de sus commits), que se pueden cambiar, y los comandos
 * de [PublishPlans.layerPlan].
 * Es la confirmacion.
 */
internal class PublishLayerDialog(
    project: Project,
    private val snapshot: StackSnapshot,
    private val layer: StackLayer,
    proposal: PrText,
    private val ready: Boolean,
    private val github: GitHubRepo?,
    /** La rama actual, a la que se vuelve si hay que rehacer la pila, y las de otros worktrees. */
    private val checkouts: Checkouts,
    /** La raiz del repositorio, donde esta el md de la capa (`.upstack/<rama>.md`). */
    root: Path? = null,
    /** Las capas que ya tienen PR, desde abajo, y los issues que se sabe que son de alguna (ver [PublishIssues]). */
    published: List<PublishedLayer> = emptyList(),
    known: List<TiedIssue> = emptyList(),
) : DialogWrapper(project) {

    internal val editor = PrTextEditor(
        project, proposal, layer.branch, proposal.body, root?.let { PrFile.path(it, layer.branch) }, 6,
        onOpen = { close(PrTextEditor.OPEN_EXIT_CODE) }, issue = { issues?.issueOf(layer.branch) },
    )
    internal val issues: PublishIssues? = github?.let { own ->
        val with = published.mapTo(HashSet()) { it.branch } + PublishPlans.unpublishedBelow(snapshot, layer).map { it.branch } + layer.branch
        PublishIssues(project, own, snapshot.layers.map { it.branch }.filter { it in with }, published, listOf(layer.branch), known, disposable)
    }
    private val below = PublishPlans.unpublishedBelow(snapshot, layer)
    private val above = PublishPlans.unpublishedAbove(snapshot, layer)
    private val preview = CommandPreview()

    val text: PrText get() = editor.text.let { it.copy(body = issues?.written(layer.branch, it.body) ?: it.body) }

    /** Se cerro con *Open in Editor*: nada se publica y el md se abre en el IDE (ver [openFile]). */
    val openedFile: Boolean get() = exitCode == PrTextEditor.OPEN_EXIT_CODE

    fun openFile() = editor.openInEditor()

    init {
        title = message(if (ready) "publish.layer.title.ready" else "publish.layer.title.draft", layer.branch)
        setOKButtonText(message(if (ready) "publish.layer.ok.ready" else "publish.layer.ok.draft"))
        editor.onChange(::update)
        issues?.onChange(::update)
        init()
        update()
    }

    override fun createCenterPanel(): JComponent = panel {
        row(message("publish.layer.base")) { label("${layer.branch} → ${snapshot.parentOf(layer)}") }
        row { cell(editor.component).align(Align.FILL) }.resizableRow()
        if (below.isNotEmpty()) {
            row {
                cell(WrappingText(message("publish.layer.below", below.size, below.joinToString(", ") { it.branch }), AllIcons.General.Information))
                    .align(AlignX.FILL).resizableColumn()
            }
        }
        if (above.isNotEmpty()) {
            row {
                cell(WrappingText(message("publish.layer.above", above.size, above.joinToString(", ") { it.branch }), AllIcons.General.Information))
                    .align(AlignX.FILL).resizableColumn()
            }
        }
        issues?.let { row(message("publish.issues")) { cell(it.component).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL) }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL)
    }

    override fun getPreferredFocusedComponent(): JComponent = editor.focusTarget

    // Publica: los tests comprueban que lo propuesto vale.
    public override fun doValidate(): ValidationInfo? = editor.problem?.let { ValidationInfo(it, editor.focusTarget) }

    private fun update() {
        preview.showLines(Help.of(PublishPlans.layerPlan(snapshot, layer, text, ready, github, checkouts).calls + issues?.rewrites.orEmpty().map { it.edit("…") }))
    }
}
