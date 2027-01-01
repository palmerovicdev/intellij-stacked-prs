package com.upstack.ui.stack

import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.upstack.settings.UpstackConfigurable
import com.upstack.stack.StackWindows
import git4idea.repo.GitRepository

/** The windows of the plugin for what the stack asks. Registered in plugin.xml. */
internal class IdeStackWindows(private val project: Project) : StackWindows {
    override fun showLog() = StackToolWindow.showLog(project)
    override fun openSettings() = ShowSettingsUtil.getInstance().showSettingsDialog(project, UpstackConfigurable::class.java)
    override fun logIn(host: String): Boolean = LoginDialog.logIn(project, host)
    override fun chooseRemote(repository: GitRepository): String? = RemoteChooser.choose(project, repository)
}
