package com.upstack.ui.stack

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.upstack.UpstackBundle.message
import com.upstack.stack.Checkouts
import com.upstack.stack.LayerPlans
import com.upstack.stack.Plan
import com.upstack.stack.StackLayer
import com.upstack.stack.StackSnapshot
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.IssueIcon
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import javax.swing.JComponent

/**
 * *Delete Layer…*: borrar la capa de arriba (ver [LayerPlans.drop]), con o sin su rama, aqui y en
 * el remoto, y los comandos en el orden en que se ejecutan. Es la confirmacion.
 */
internal class DeleteLayerDialog(
    project: Project,
    private val snapshot: StackSnapshot,
    private val layer: StackLayer,
    private val checkouts: Checkouts,
    /** La rama esta en local. Sin ella (P44) solo queda sacarla de la pila. */
    private val layerExists: Boolean,
    /** El remoto donde git sabe que esta la rama, o null. */
    private val remote: String?,
    /** The issues it is for, or null. */
    private val issues: String? = null,
) : DialogWrapper(project) {

    private val localBox = JBCheckBox(message("delete.layer.local", layer.branch), true)
    private val remoteBox = JBCheckBox(message("delete.layer.remote", layer.branch, remote.orEmpty()), false)
    private val preview = CommandPreview()

    val plan: Plan
        get() = LayerPlans.drop(
            snapshot, layer, checkouts,
            deleteLocal = layerExists && localBox.isSelected,
            deleteOn = remote?.takeIf { remoteBox.isSelected },
            layerExists = layerExists,
        )

    val deletesBranch: Boolean get() = layerExists && localBox.isSelected

    init {
        title = message("delete.layer.title", layer.branch)
        setOKButtonText(message("delete.layer.ok"))
        localBox.showHelp(Help(message("help.delete.layer.local"), listOf(Help.git(listOf("branch", "-D", layer.branch)))))
        remote?.let { remoteBox.showHelp(Help(message("help.delete.layer.remote", it), listOf(Help.git(listOf("push", it, "--delete", layer.branch))))) }
        listOf(localBox, remoteBox).forEach { it.addActionListener { update() } }
        init()
        update()
    }

    override fun createCenterPanel(): JComponent = panel {
        row {
            cell(WrappingText(message("delete.layer.text", layer.branch, snapshot.parentOf(layer)))).align(AlignX.FILL).resizableColumn()
        }
        if (checkouts.here == layer.branch) {
            row { cell(WrappingText(message("delete.layer.leave", snapshot.parentOf(layer)), AllIcons.General.Information)).align(AlignX.FILL).resizableColumn() }
        }
        if (issues != null) row { cell(WrappingText(message("delete.layer.issues", issues), IssueIcon(StackColors.READY))).align(AlignX.FILL).resizableColumn() }
        if (layerExists) row { cell(localBox) }.topGap(TopGap.SMALL)
        if (remote != null) row { cell(remoteBox) }
        row { cell(preview).align(AlignX.FILL).resizableColumn() }.topGap(TopGap.SMALL)
    }

    private fun update() {
        preview.showLines(Help.of(plan.calls))
    }

    companion object {
        /** Lo que se ejecutaria con las opciones por defecto: para la ayuda de la accion. */
        fun defaultCommands(snapshot: StackSnapshot, layer: StackLayer, checkouts: Checkouts, layerExists: Boolean): List<String> =
            Help.of(LayerPlans.drop(snapshot, layer, checkouts, deleteLocal = layerExists, deleteOn = null, layerExists = layerExists).calls)
    }
}
