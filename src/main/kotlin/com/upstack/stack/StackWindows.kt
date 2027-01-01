package com.upstack.stack

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import git4idea.repo.GitRepository

/** What the stack asks of the windows, which know it and not the other way round. On the EDT. */
interface StackWindows {
    fun showLog()
    fun openSettings()

    /** Signs in to [host]. false when it was left. */
    fun logIn(host: String): Boolean

    /** One of the remotes of [repository]. null when it was left. */
    fun chooseRemote(repository: GitRepository): String?

    companion object {
        fun getInstance(project: Project): StackWindows = project.service()
    }
}
