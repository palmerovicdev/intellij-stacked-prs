package com.upstack.ui.stack

import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.ComboboxSpeedSearch
import com.upstack.UpstackBundle.message
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.showHelp
import git4idea.repo.GitRepository
import javax.swing.JComponent

/** Una opcion de base: una rama concreta, o la rama por defecto del repositorio (null). */
internal data class BaseOption(val branch: String?, val remoteOnly: String? = null)

/** The branches a stack can go over, as wide as [like], with [selected] chosen if it is one of them. */
internal fun baseCombo(repository: GitRepository, like: JComponent, selected: String? = null, changed: () -> Unit): ComboBox<BaseOption> {
    val options = InitStackDialog.baseOptions(repository)
    return ComboBox(options.toTypedArray()).apply {
        renderer = InitStackDialog.BaseOptionRenderer(this, repository.currentBranchName, options)
        setMinimumAndPreferredWidth(like.preferredSize.width)
        ComboboxSpeedSearch.installSpeedSearch(this) { it.branch ?: message("init.base.default") }
        selectedItem = options.firstOrNull { it.branch == selected } ?: options.first()
        showHelp(Help(message("help.init.base"), listOf("--base BASE")))
        addActionListener { changed() }
    }
}
