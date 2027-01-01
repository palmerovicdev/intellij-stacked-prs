package com.upstack.ui.pr

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.upstack.UpstackBundle.message
import com.upstack.stack.PrFile
import com.upstack.stack.PrText
import com.upstack.ui.kit.PrTextEditor
import com.upstack.ui.kit.row
import com.upstack.ui.stack.RenameBranchDialog
import java.nio.file.Path
import javax.swing.JComponent

/**
 * *Edit Title and Description…*: el titulo y la descripcion de un PR, en los campos o en el md de su
 * capa (ver [PrTextEditor]), y el `gh pr edit` que los cambia.
 *
 * [body]: la descripcion de ahora, o null si no se pudo leer: entonces solo se manda si se escribe
 * algo, para no borrar la que hay. [branch] y [root] son null desde Pull Requests: sin md.
 */
internal class EditPrDialog(
    project: Project,
    private val number: Int,
    private val url: String,
    title: String,
    private val body: String?,
    branch: String?,
    root: Path?,
) : DialogWrapper(project) {

    internal val editor = PrTextEditor(
        project, PrText(title, body.orEmpty()), branch.orEmpty(), "",
        if (branch != null && root != null) PrFile.path(root, branch) else null, 6,
        onOpen = { close(PrTextEditor.OPEN_EXIT_CODE) },
    )
    val newTitle: String get() = editor.text.title

    /** La descripcion nueva, o null si no cambia (o no se sabia cual era y se dejo vacia). */
    val newBody: String? get() = editor.text.body.takeIf { it != body.orEmpty().trim() }

    /** Se cerro con *Open in Editor*: nada se cambia y el md se abre en el IDE (ver [openFile]). */
    val openedFile: Boolean get() = exitCode == PrTextEditor.OPEN_EXIT_CODE

    fun openFile() = editor.openInEditor()

    init {
        this.title = message("title.title", number.toString())
        setOKButtonText(message("title.ok"))
        init()
    }

    public override fun createCenterPanel(): JComponent = panel {
        row { cell(editor.component).align(Align.FILL) }.resizableRow()
    }

    override fun getPreferredFocusedComponent(): JComponent = editor.focusTarget

    /** Como [RenameBranchDialog.enterName]. */
    internal fun enterTitle(title: String) {
        editor.titleField.text = title
    }

    // Publica: los tests comprueban que el titulo que escriben vale.
    public override fun doValidate(): ValidationInfo? = editor.problem?.let { ValidationInfo(it, editor.focusTarget) }
}
