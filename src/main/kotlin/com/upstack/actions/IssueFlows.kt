package com.upstack.actions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GitCommands
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.gh.Tool
import com.upstack.stack.CloseWith
import com.upstack.stack.Fate
import com.upstack.stack.GhCall
import com.upstack.stack.GitHubRepo
import com.upstack.stack.Issue
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueRow
import com.upstack.stack.IssueSetup
import com.upstack.stack.IssueStatus
import com.upstack.stack.KnownIssues
import com.upstack.stack.Named
import com.upstack.stack.Operation
import com.upstack.stack.PublishedLayer
import com.upstack.stack.References
import com.upstack.stack.Rewrite
import com.upstack.stack.StackService
import com.upstack.stack.StackState
import com.upstack.stack.StartedIssues
import com.upstack.stack.Subject
import com.upstack.stack.TiedIssue
import com.upstack.stack.WorkHere
import com.upstack.stack.WorkPiece
import com.upstack.stack.WriteOutcome
import com.upstack.ui.issues.IssueProperties
import com.upstack.ui.issues.StackOfDialog
import com.upstack.ui.issues.StartWorkDialog
import com.upstack.ui.kit.Help
import com.upstack.ui.page.GitHubLinks
import com.upstack.ui.stack.StackToolWindow
import git4idea.repo.GitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The [issues] that closing a stack leaves without work. [status]: the one of what is to be done; null: there is none. */
internal data class LeftWithout(val github: GitHubRepo, val issues: List<IssueLink>, val status: IssueStatus?)

/** What joins an issue with the branches, the stacks and the pull requests of this project. */
internal class IssueFlows(private val project: Project) {
    private val service = StackService.getInstance(project)
    private val started = StartedIssues.getInstance(project)

    private fun repositoryOf(subject: Subject): GitRepository? = service.repositoryFor(subject.github)
    private fun rootOf(subject: Subject): String? = repositoryOf(subject)?.root?.path

    /** What of here may be for the issue. null: its repository is not open. Reads the file of gh-stack. */
    fun here(subject: Subject): WorkHere? {
        val repository = repositoryOf(subject) ?: return null
        return WorkHere(subject.github, repository.branches.localBranches.mapTo(HashSet()) { it.name }, service.localStacks(repository).map { it.stack }, started.of(repository.root.path))
    }

    fun currentBranch(subject: Subject): String? = repositoryOf(subject)?.currentBranchName

    // ---------------------------------------------------------------- what is done with a piece of its work

    fun open(url: String) = GitHubLinks.open(project, url)

    /** How to go to the branch of [piece], and what it runs. null: git does not know it yet. */
    fun checkout(subject: Subject, piece: WorkPiece): Pair<String, () -> Unit>? {
        val repository = repositoryOf(subject) ?: return null
        if (piece.isHere) return Help.checkout(piece.branch) to { service.checkout(repository, piece.branch) }
        piece.pull?.let { pull -> return PrFlows.checkoutLayerCommand(repository, pull) to { PrFlows.checkoutLayer(project, repository, pull) } }
        val remote = repository.branches.remoteBranches.firstOrNull { it.nameForRemoteOperations == piece.branch }?.name ?: return null
        val call = GhCall(GitCommands.switchTracking(remote), tool = Tool.GIT)
        return Help.of(listOf(call)).single() to { service.execute(Operation(title = message("op.checkout.branch", piece.branch), calls = listOf(call), repository = repository)) }
    }

    /** The stack on screen is the one of [branch]. */
    fun isShown(subject: Subject, branch: String): Boolean {
        val state = service.state.value as? StackState.Loaded ?: return false
        return service.repositoryFor(state.repo) == repositoryOf(subject) && state.snapshot.layers.any { it.branch == branch }
    }

    fun showLayer(branch: String) = StackToolWindow.showLayer(project, branch)
    fun publish(branch: String) = StackFlows.publishStack(project, focus = branch)

    fun isStarted(subject: Subject, branch: String): Boolean = rootOf(subject)?.let { root -> started.of(root, branch).any { it.url == subject.url } } == true

    /** [branch] is for the issue, or it is not. Only this computer knows it. */
    fun setFor(subject: Subject, title: String, branch: String, isFor: Boolean) {
        val root = rootOf(subject) ?: return
        if (isFor) started.start(root, subject.url, title, branch) else started.stop(root, subject.url, branch)
    }

    // ---------------------------------------------------------------- starting

    fun startHelp(url: String): Help = Help(message("help.issue.start"), listOf("gh stack init BRANCH", "gh stack add BRANCH", Help.gh(IssueCommands.develop(url, "BRANCH", null))))

    /** *Start work…*: a branch for [issue], where it is chosen, and the issue says that it is being done. */
    fun startWork(subject: Subject, issue: IssueRow) {
        val repository = repositoryOf(subject) ?: return Notifier.warning(project, message("issue.start"), message("issue.start.nowhere", subject.github.cliName))
        IssueMemory.getInstance(project).scope.launch {
            // Without it there is only no status to put.
            val setup = IssueProperties(project, subject.github) {}.setup()
            withContext(Dispatchers.EDT) { askStart(subject, issue, repository, setup) }
        }
    }

    private fun askStart(subject: Subject, issue: IssueRow, repository: GitRepository, setup: IssueSetup?) {
        val state = service.state.value.takeIf { service.repository() == repository }
        val shown = state as? StackState.Loaded
        val leave = StackFlows.leaveLayerFor(state, repository.currentBranchName)
        val status = setup?.statuses?.firstOrNull { it.category == IssueCategory.STARTED }?.takeIf { issue.state.category != IssueCategory.STARTED }
        val dialog = StartWorkDialog(project, subject.github, issue, repository, shown?.snapshot, leave, status)
        dialog.show()
        if (!dialog.isOK) return
        val branch = dialog.branch
        val plan = dialog.plan
        val operation = Operation(
            title = message("op.issue.start", issue.number.toString()), calls = plan.calls, repository = repository, cleanup = plan.cleanup,
            successMessage = message("op.issue.start.done", branch, issue.number.toString()),
            onSuccess = {
                started.start(repository.root.path, issue.url, issue.title, branch)
                if (service.repository() != repository) withContext(Dispatchers.EDT) { service.selectRepository(repository) }
                // Each one alone: the branch is made whatever GitHub says of them.
                dialog.writes.forEach { (what, args) -> tell(subject, message("op.issue.start", issue.number.toString()), message("issue.start.refused", branch, what), args) }
            },
        )
        if (dialog.leaves == null) service.execute(operation) else StackFlows.fromTrunk(project, repository, dialog.leaves!!, operation)
    }

    fun stackHelp(off: String?): Help = Help(message("help.issue.stack.of"), listOf("gh stack init BRANCH…"), off)

    /** A stack with a layer for each sub-issue of [issue], which are chosen and put in order. */
    fun stackOf(subject: Subject, issue: Issue) {
        val title = message("op.issue.stack", issue.row.number.toString())
        val repository = repositoryOf(subject) ?: return Notifier.warning(project, title, message("issue.start.nowhere", subject.github.cliName))
        val leave = StackFlows.leaveLayerFor(service.state.value.takeIf { service.repository() == repository }, repository.currentBranchName)
        val dialog = StackOfDialog(project, issue, repository, leave)
        dialog.show()
        if (!dialog.isOK) return
        val layers = dialog.layers.map { it.link to it.branch }
        val plan = dialog.plan
        val operation = Operation(
            title = title, calls = plan.calls, repository = repository, cleanup = plan.cleanup,
            successMessage = message("op.issue.stack.done", layers.size, issue.row.number.toString()),
            onSuccess = {
                val root = repository.root.path
                for ((link, branch) in layers) {
                    started.start(root, link.url, link.title, branch)
                    if (dialog.closesBox.isSelected) started.closeWith(root, link.url, CloseWith.LAYER)
                    // All of them are for the one they are part of, which stays open.
                    started.start(root, issue.row.url, issue.row.title, branch)
                }
                if (service.repository() != repository) withContext(Dispatchers.EDT) { service.selectRepository(repository) }
                if (dialog.assignBox.isSelected) for ((link, branch) in layers) References.parse(link.url)?.let { of ->
                    tell(Subject(link.url, link.number, of.repo), title, message("issue.start.refused", branch, message("issue.start.assign")), IssueCommands.edit(link.url, IssueChange(addPeople = listOf("@me"))))
                }
            },
        )
        if (leave == null) service.execute(operation) else StackFlows.fromTrunk(project, repository, leave, operation)
    }

    /** Writes [args] on GitHub after something else. If it is refused, [refused] says what stays as it was. */
    private fun tell(subject: Subject, title: String, refused: String, args: List<String>) =
        PrFlows.writeOnGitHub(project, subject, title, args, waits = true) { if (it is WriteOutcome.Refused) Notifier.warning(project, title, refused + "<br>" + Notifier.html(it.error)) }

    // ---------------------------------------------------------------- what a publish says of them

    /** The layers of [state] with an open pull request, from the bottom, with what each one closes. */
    fun published(state: StackState.Loaded, github: GitHubRepo?): List<PublishedLayer> = state.snapshot.layers.mapNotNull { layer ->
        val pr = layer.pr?.takeIf { !layer.isMerged } ?: return@mapNotNull null
        PublishedLayer(layer.branch, pr.number, PrFlows.urlOf(layer, github ?: return@mapNotNull null), state.detailsOf(layer)?.issues.orEmpty().map { it.url })
    }

    /** The open issues that the layers of [state] are for. */
    fun known(repository: GitRepository, state: StackState.Loaded): List<TiedIssue> {
        val active = state.snapshot.layers.filter { !it.isMerged }
        val closing = active.flatMap { layer -> state.detailsOf(layer)?.issues.orEmpty().filter { it.state.open }.map { layer.branch to it } }
        return KnownIssues.of(closing, started.of(repository.root.path), active.map { it.branch })
    }

    /**
     * The commands that make the pull requests of [rewrites] say what was chosen, made from the description each one has now.
     * null: they could not be read, which was said.
     */
    suspend fun calls(github: GitHubRepo, repository: GitRepository, rewrites: List<Rewrite>): List<GhCall>? {
        if (rewrites.isEmpty()) return emptyList()
        val numbers = rewrites.map { it.layer.number }
        val read = try {
            withBackgroundProgress(project, message("publish.issues.reading")) { GhReads.getInstance(project).read(repository.root.toNioPath(), GhCommands.prBodies(github, numbers)) }
        } catch (_: GhNotFoundException) { null }
        val bodies = read?.let { Rewrite.bodies(it.stdout, numbers) }
        if (bodies == null) {
            Notifier.error(project, message("op.publish"), message("publish.issues.unread") + "<br>" + Notifier.html(read?.problem ?: message("state.gh.missing")))
            return null
        }
        return rewrites.flatMap { one -> bodies.getValue(one.layer.number).let { (id, body) -> one.calls(github, id, body) } }
    }

    /** What was chosen for each issue in a publish is what is proposed in the next one. */
    fun remember(root: String, all: List<TiedIssue>) = all.forEach { issue ->
        if (issue.fate != Fate.Nothing) issue.branches.forEach { started.start(root, issue.url, issue.title, it) }
        started.closeWith(root, issue.url, when (issue.fate) {
            Fate.Nothing, Fate.PartOf -> CloseWith.NOTHING
            Fate.WithStack -> CloseWith.STACK
            is Fate.WithLayer -> CloseWith.LAYER
        })
    }

    // ---------------------------------------------------------------- what is left without work

    /** The issues that [branch] is for, by their names; null: none that is known. */
    fun namesOf(repository: GitRepository, branch: String): String? = started.of(repository.root.path, branch).joinToString(", ") { it.name }.ifEmpty { null }

    /** The open issues whose only work is the stack of [state]; null: none. */
    suspend fun leftWithoutWork(repository: GitRepository, state: StackState.Loaded, github: GitHubRepo): LeftWithout? {
        val layers = state.snapshot.layers.mapTo(HashSet()) { it.branch }
        val elsewhere = started.of(repository.root.path).filter { one -> one.branches.any { it !in layers } }.map { it.url }.toSet()
        val all = known(repository, state).filter { it.url !in elsewhere && it.reference.repo == github }.ifEmpty { return null }
        val memory = IssueMemory.getInstance(project)
        val properties = IssueProperties(project, github) {}
        // Their ids, and whether they are still open: what was started here only has their address.
        val names = try {
            withBackgroundProgress(project, message("close.reading")) { memory.reader(github) { GhReads.getInstance(project).read(repository.root.toNioPath(), it) }.names(all.map { it.reference }) }
        } catch (_: GhNotFoundException) { null } ?: return null
        val open = all.mapNotNull { one -> (names[one.reference] as? Named.AnIssue)?.takeIf { it.state.open }?.let { IssueLink(one.reference.number, it.title, it.url, null, it.state, it.id) } }
        if (open.isEmpty()) return null
        return LeftWithout(github, open, properties.setup(quiet = true)?.statuses?.firstOrNull { it.category == IssueCategory.PLANNED })
    }

    /** [status]: what each one goes back to, by its address. [leave]: whoever is logged in is no longer in charge. */
    fun putBack(github: GitHubRepo, issues: List<IssueLink>, status: String?, leave: Boolean) = issues.forEach { issue ->
        val subject = Subject(issue.url, issue.number, github)
        val title = message("op.issue.back", issue.number.toString())
        if (leave) tell(subject, title, message("issue.back.refused", issue.number.toString()), IssueCommands.edit(issue.url, IssueChange(removePeople = listOf("@me"))))
        if (status != null && issue.id.isNotEmpty()) tell(subject, title, message("issue.back.refused", issue.number.toString()), IssueCommands.setStatus(github, issue.id, status))
    }
}
