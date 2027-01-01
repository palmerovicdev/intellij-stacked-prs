package com.upstack.stack

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic

/**
 * "This pull request changed on GitHub, from here". Who writes says it once, in the place where every write ends, and
 * whatever shows that pull request reads it again: its page, the list. Nobody has to know who is looking.
 */
internal object PullRequestChanges {
    fun interface Listener {
        fun changed(url: String)
    }

    private val TOPIC: Topic<Listener> = Topic.create("Upstack pull request changed", Listener::class.java)

    /** From any thread; who listens runs on the EDT, whatever dialog is open. */
    fun tell(project: Project, url: String) = ApplicationManager.getApplication().invokeLater(
        { if (!project.isDisposed) project.messageBus.syncPublisher(TOPIC).changed(url) }, ModalityState.any(),
    )

    fun listen(project: Project, owner: Disposable, run: (url: String) -> Unit) =
        project.messageBus.connect(owner).subscribe(TOPIC, Listener(run))
}
