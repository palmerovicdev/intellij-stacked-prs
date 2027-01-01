package com.upstack.ui.review

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCli
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.gh.GitCommands
import com.upstack.gh.Tool
import com.upstack.stack.FileChanges
import com.upstack.stack.LocalChanges
import com.upstack.stack.LocalRead
import com.upstack.stack.ReviewBlob
import com.upstack.stack.ReviewFileRead
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.iconLink
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.swing.Action

/** What a layer adds over the one below it, read with git: it needs no pull request, nor GitHub. */
internal class LayerChangesPanel(project: Project, private val repository: GitRepository, private val layer: LocalLayer) : ChangesView(project, null) {
    /** [ref] and [parentRef]: how git calls them, which may be only on the remote. */
    internal data class LocalLayer(val branch: String, val parent: String, val ref: String, val parentRef: String)

    private val run: suspend (List<String>) -> GhResult = { GhCli.run(repository.root.toNioPath(), it, tool = Tool.GIT) }
    private var read: FileChanges? = null
    private var job: Job? = null

    override val changes: FileChanges? get() = read
    override val baseTitle: String get() = layer.parent
    override val headTitle: String get() = layer.branch
    override val branch: String get() = layer.branch
    override val folder: VirtualFile? get() = repository.root.takeIf { repository.currentBranchName == layer.branch }
    override val refreshAction: Action = ViewAction(message("checks.refresh"), refreshHelp()) { reload() }

    init {
        build(listOf(iconLink(AllIcons.Actions.Refresh, message("checks.refresh"), refreshHelp()) { reload() }))
        project.messageBus.connect(this).subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener { if (it.root == repository.root) onEdt { reload() } })
        reload()
    }

    private fun refreshHelp() = Help(message("help.layer.changes", layer.branch, layer.parent), listOf(Help.git(listOf("diff", "${layer.parentRef}...${layer.ref}"))))

    internal fun reload() {
        job?.cancel(null)
        if (read == null) startReading()
        job = edt.launch {
            val now = try { LocalChanges.read(layer.parentRef, layer.ref, run) } catch (_: GhNotFoundException) { LocalRead.Failure(message("state.git.missing")) }
            when (now) {
                is LocalRead.Failure -> showError(now.message)
                // The same commits: nothing moves on screen.
                is LocalRead.Success -> if (now.changes != read) { read = now.changes; showChanges() }
            }
            updateFile()
        }
    }

    override suspend fun contents(blobs: List<ReviewBlob>): Map<ReviewBlob, ReviewFileRead> = blobs.associateWith { blob ->
        val text = run(GitCommands.content(blob.commit, blob.path))
        when {
            !text.ok -> ReviewFileRead.Failure(text.errorText)
            '\u0000' in text.stdout -> ReviewFileRead.Failure(message("changes.binary", blob.path))
            else -> ReviewFileRead.Text(text.stdout)
        }
    }
}
