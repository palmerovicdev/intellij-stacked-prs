package com.upstack.actions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.GhExit
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.settings.UpstackProjectSettings
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GhCall
import com.upstack.stack.GitHubRepo
import com.upstack.stack.MergeOutcome
import com.upstack.stack.MergePlans
import com.upstack.stack.MergeSettings
import com.upstack.stack.NotesRead
import com.upstack.stack.NumberCheck
import com.upstack.stack.OnMerge
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.Operation
import com.upstack.stack.OverviewRead
import com.upstack.stack.PrState
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.PullRequestOverviewReader
import com.upstack.stack.PullRequestStack
import com.upstack.stack.PullRequestStackRead
import com.upstack.stack.PullRequestStackReader
import com.upstack.stack.PullRequestState
import com.upstack.stack.RepositoryNames
import com.upstack.stack.ReviewDiff
import com.upstack.stack.ReviewDiffRead
import com.upstack.stack.ReviewDiffReader
import com.upstack.stack.ReviewDraft
import com.upstack.stack.ReviewNotes
import com.upstack.stack.ReviewNotesReader
import com.upstack.stack.StackJson
import com.upstack.stack.StackService
import com.upstack.ui.kit.Choice
import com.upstack.ui.kit.PickDialog
import com.upstack.ui.pr.ClosePrDialog
import com.upstack.ui.pr.MergePrDialog
import com.upstack.ui.review.SubmitReviewDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

/** What the menu of the Pull Requests list does to a pull request that need not be checked out. */
internal object ListPrFlows {

    /**
     * *Merge…*: `gh pr merge`, or `gh stack merge` for a pull request of a stack, which merges it with
     * every one below. The dialog is the confirmation: nothing is merged without it.
     */
    fun merge(project: Project, target: PrTarget): Job? {
        val pr = target.listPr ?: return null
        val service = StackService.getInstance(project)
        val repository = service.repositoryFor(target.github)
        val title = message("merge.pr.title", pr.number.toString())
        return service.launch {
            val run = runner(project, target)
            val shown: MergeScope
            val settings: MergeSettings?
            try {
                val read = withBackgroundProgress(project, message("merge.reading")) {
                    val scope = readScope(target, pr, run)
                    scope to (scope as? MergeScope.Ready)?.let {
                        StackJson.parseMergeSettings(run(GhCommands.mergeSettings(target.github, it.base)).stdout)
                    }
                }
                shown = read.first
                settings = read.second
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, title, message("state.gh.missing"))
            }
            if (shown !is MergeScope.Ready) return@launch Notifier.warning(project, title, (shown as MergeScope.Refused).reason)
            val stack = shown.stack
            val layers = shown.layers
            // gh stack only runs inside the repository.
            if (stack != null && repository == null) {
                return@launch Notifier.error(project, title, message("checkout.no.repository", target.github.cliName))
            }
            val trunk = shown.base
            val queue = settings?.usesMergeQueue == true
            val labelCalls = stack?.let { labelCalls(target, pr, it) }.orEmpty()
            val calls = { choice: MergePrDialog.Choice ->
                if (stack == null) listOf(GhCall(GhCommands.mergePr(target.url, choice.method, choice.auto)))
                else labelCalls + GhCall(GhCommands.merge(pr.number, choice.method))
            }
            val onMerge = OnMerge.of((stack?.layers ?: layers).mapNotNull { one -> one.details?.copy(state = PrState.parse(one.state.name)) }, layers.mapTo(HashSet()) { it.number })
            val remembered = UpstackProjectSettings.getInstance(project)
            val choice = withContext(Dispatchers.EDT) {
                val dialog = MergePrDialog(project, pr.number, trunk, layers, stack != null, settings, remembered.mergeMethod, calls, onMerge)
                dialog.show()
                if (dialog.isOK) dialog.choice else null
            } ?: return@launch
            choice.method?.let { remembered.mergeMethod = it }

            // The window can stay open for long: what was confirmed must still be what would be merged.
            val now = try {
                withBackgroundProgress(project, message("merge.reading")) { readScope(target, pr, run) }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, title, message("state.gh.missing"))
            }
            if (now !is MergeScope.Ready || now.base != trunk || now.layers.map { it.number } != layers.map { it.number } ||
                (now.stack == null) != (stack == null)
            ) {
                return@launch Notifier.warning(project, title, message("merge.pr.changed"))
            }

            val prs = layers.joinToString(", ") { "#${it.number}" }
            val done = when {
                choice.auto -> message("op.merge.auto", prs)
                // Without the settings it is not known whether gh merged it or left it in a queue.
                settings == null -> message("op.list.merge.requested", prs, trunk)
                queue -> message("op.merge.queued", prs, trunk)
                else -> message("op.list.merge.done", prs, trunk)
            }
            if (stack == null) {
                PrFlows.executeOnPr(project, target, message("op.merge", prs), calls(choice), done, onDone = {
                    if (!choice.auto && !queue && repository != null) LeftOpenIssues.getInstance(project).after(repository, onMerge.closes)
                })
                return@launch
            }

            val check = try {
                withBackgroundProgress(project, message("merge.checking", pr.number.toString())) { run(GhCommands.remoteStack(target.github, pr.number)) }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, title, message("state.gh.missing"))
            }
            when (MergePlans.numberCheck(pr.number, check)) {
                null -> return@launch Notifier.error(
                    project, message("merge.check.failed.title"), message("merge.check.failed", pr.number.toString()) + "<br>" + Notifier.html(check.errorText),
                )
                NumberCheck.OTHER_STACK -> return@launch Notifier.warning(project, message("merge.number.taken.title"), message("merge.number.taken", pr.number.toString()))
                NumberCheck.PULL_REQUEST, NumberCheck.SAME_MERGE -> Unit
            }
            service.execute(
                Operation(
                    title = message("op.merge", prs),
                    calls = calls(choice),
                    repository = repository,
                    onOutput = { result ->
                        Notifier.info(
                            project,
                            when (MergePlans.outcome(result)) {
                                MergeOutcome.QUEUED -> message("op.merge.queued", prs, trunk)
                                MergeOutcome.ALREADY_MERGED -> message("op.merge.already", prs)
                                MergeOutcome.MERGED -> message("op.list.merge.done", prs, trunk)
                                null -> done
                            },
                        )
                        PullRequestChanges.tell(project, target.url)
                        if (!queue && MergePlans.outcome(result) != MergeOutcome.QUEUED && repository != null) LeftOpenIssues.getInstance(project).after(repository, onMerge.closes)
                    },
                    onFailure = { result ->
                        // gh-stack exits with 3 when GitHub found conflicts: it is not a local rebase.
                        (result.exitCode == GhExit.CONFLICT).also {
                            if (it) Notifier.error(project, message("operation.failed", message("op.merge", prs)), message("merge.conflict", trunk))
                        }
                    },
                )
            )
        }
    }

    /** What merging a pull request takes with it, as GitHub has it now: the card may be old. */
    private sealed interface MergeScope {
        class Ready(val base: String, val stack: PullRequestStack?, val layers: List<OpenPullRequest>) : MergeScope
        class Refused(val reason: String) : MergeScope
    }

    /**
     * Refuses unless everything that would be merged is known: gh stack merge takes every layer below,
     * also one GitHub did not list here, and gh pr merge must never get a pull request of a stack.
     */
    private suspend fun readScope(target: PrTarget, card: OpenPullRequest, run: suspend (List<String>) -> GhResult): MergeScope {
        fun failed(why: String?) = MergeScope.Refused(message("merge.pr.unreadable", card.number.toString(), Notifier.html(why.orEmpty())))
        val overview = when (val read = PullRequestOverviewReader(target.github, card.number, run).read()) {
            is OverviewRead.Success -> read.overview
            is OverviewRead.Failure -> return failed(read.message)
        }
        if (overview.state != PullRequestState.OPEN) return MergeScope.Refused(message("merge.pr.not.open", card.number.toString()))
        val stack = when (val read = PullRequestStackReader.read(target.github, card.number, run)) {
            is PullRequestStackRead.Success -> read.stack
            // A GitHub Enterprise Server without stacks does not know the field.
            is PullRequestStackRead.Failure -> if (NO_STACKS.containsMatchIn(read.message.orEmpty())) null else return failed(read.message)
        }
        val fresh = card.copy(
            draft = overview.draft, state = overview.state, base = overview.base,
            details = card.details?.copy(
                isDraft = overview.draft, review = overview.decision,
                hasConflicts = overview.mergeable == "CONFLICTING", isBehind = overview.mergeState == "BEHIND",
            ),
        )
        val layers = if (stack == null) listOf(fresh) else {
            val position = stack.layers.firstOrNull { it.number == card.number }?.stack?.position
            val below = stack.layers.filter { position != null && (it.stack?.position ?: 0) in 1..position }
            if (position == null || below.map { it.stack?.position }.toSet() != (1..position).toSet()) {
                return MergeScope.Refused(message("merge.pr.layers.missing", card.number.toString()))
            }
            below.filter { it.state != PullRequestState.MERGED }.map { if (it.number == card.number) fresh else it }
        }
        layers.firstOrNull { it.draft || it.state == PullRequestState.CLOSED }?.let {
            val why = message(if (it.draft) "merge.block.draft" else "merge.block.closed")
            return MergeScope.Refused(message("merge.pr.blocked", it.number.toString(), why))
        }
        return MergeScope.Ready(stack?.base ?: overview.base, stack, layers)
    }

    private val NO_STACKS = Regex("doesn't exist on type|isn't a defined|No such type")

    /** The final-layer label, when Settings asks for it before merging a stack (see MergePlans.calls). */
    private fun labelCalls(target: PrTarget, pr: OpenPullRequest, stack: PullRequestStack): List<GhCall> {
        val label = UpstackSettings.getInstance().labelBeforeMerge ?: return emptyList()
        if (pr.details?.hasLabel(label.name) == true) return emptyList()
        val others = stack.layers.filter { it.number != pr.number && it.details?.hasLabel(label.name) == true }
        return listOf(GhCall(label.create(target.github)), GhCall(GhCommands.editLabels(target.url, listOf(label.name), emptyList()))) +
            others.map { GhCall(GhCommands.editLabels(it.url, emptyList(), listOf(label.name))) }
    }

    fun submitReview(project: Project, target: PrTarget) = withOverview(project, target) { overview ->
        StackService.getInstance(project).launch {
            val review = askReview(project, target, overview) ?: return@launch
            withContext(Dispatchers.EDT) { write(project, target, "review", review.args) { review.sent(project, target) } }
        }
    }

    /** What is said in a review, with the comments that waited for it. */
    internal class Review(val args: List<String>, private val notes: List<Long>) {
        /** GitHub has them. */
        fun sent(project: Project, target: PrTarget) {
            PullRequestMemory.getInstance(project).keep(target.url, null as ReviewDraft?)
            ReviewNotes.getInstance(project).forget(target.url, notes)
        }
    }

    /** Asks what to say of [target]. The comments on lines that wait go with it: their lines are looked for first. */
    internal suspend fun askReview(project: Project, target: PrTarget, overview: PullRequestOverview): Review? {
        if (withContext(Dispatchers.EDT) { SubmitReviewDialog.toFront(project, target.url) }) return null
        val notes = ReviewNotes.getInstance(project)
        if (notes.of(target.url).isNotEmpty()) {
            val title = message("review.notes.reading", target.number.toString())
            val read = try { withBackgroundProgress(project, title) { followNotes(project, target) } }
            catch (_: GhNotFoundException) { NotesRead.Failure(message("state.gh.missing")) }
            if (read is NotesRead.Failure) {
                Notifier.error(project, title, Notifier.html(read.message))
                return null
            }
        }
        return withContext(Dispatchers.EDT) {
            // It may have been opened from another place while the lines were looked for.
            if (SubmitReviewDialog.toFront(project, target.url)) return@withContext null
            val memory = PullRequestMemory.getInstance(project)
            val dialog = SubmitReviewDialog(project, target, overview.id, own = overview.author != null && overview.author == overview.viewer, memory.draft(target.url))
            val accepted = dialog.ask()
            // Closed without sending it, or refused by GitHub, what was written is there the next time.
            memory.keep(target.url, if (accepted || dialog.text.isNotEmpty()) ReviewDraft(dialog.verdict, dialog.text) else null)
            if (accepted) Review(dialog.args, dialog.notes.map { it.id }) else null
        }
    }

    /** Looks for the lines of the comments that wait in the last commit of [target]. */
    private suspend fun followNotes(project: Project, target: PrTarget): NotesRead {
        val run = runner(project, target)
        val notes = ReviewNotes.getInstance(project)
        val waiting = notes.of(target.url)
        val first = run(GhCommands.prRevisions(target.url))
        val head = ReviewDiff.parseRevisions(first.stdout)?.head ?: return NotesRead.Failure(first.errorText.ifBlank { message("review.changes.error.unknown") })
        if (waiting.all { it.commit == head && !it.lost }) return NotesRead.Success(head, waiting)
        val memory = PullRequestMemory.getInstance(project)
        val snapshot = when (val read = ReviewDiffReader.read(target.github, target.number, target.url, memory.changes(target.url), run = run)) {
            is ReviewDiffRead.Failure -> return NotesRead.Failure(read.message)
            is ReviewDiffRead.Success -> read.snapshot.also { memory.keep(target.url, it) }
        }
        return ReviewNotesReader.follow(snapshot, waiting) { memory.contents(target.github, it, run) }
            .also { if (it is NotesRead.Success) notes.move(target.url, it.notes) }
    }

    fun close(project: Project, target: PrTarget) {
        val dialog = ClosePrDialog(project, target.url, target.number)
        dialog.show()
        if (!dialog.isOK) return
        write(project, target, "close", GhCommands.closePr(target.url, dialog.comment.ifEmpty { null }))
    }

    fun editReviewers(project: Project, target: PrTarget) = withOverview(project, target) { overview ->
        // Only who has not answered can be taken out; asking again someone who did starts their review over.
        val asked = overview.reviewers.filter { it.state == null }.map { it.handle }.toSet()
        pick(project, target, "reviewers", asked, except = overview.author) {
            GhCommands.editReviewers(target.url, it - asked, asked - it)
        }
    }

    fun editAssignees(project: Project, target: PrTarget) = withOverview(project, target) { overview ->
        val now = overview.assignees.toSet()
        pick(project, target, "assignees", now) { GhCommands.editAssignees(target.url, it - now, now - it) }
    }

    /** Reads who can be chosen, asks, and writes the difference. */
    private fun pick(
        project: Project, target: PrTarget, key: String, before: Set<String>, except: String? = null,
        commandOf: (Set<String>) -> List<String>,
    ) {
        val title = operation(key, target)
        StackService.getInstance(project).launch {
            val chosen = askNames(project, target, title, Names.PEOPLE, before, except, { Notifier.error(project, title, Notifier.html(it)) }, commandOf)
            if (chosen != null) write(project, target, key, commandOf(chosen))
        }
    }

    /** What is chosen by its name in a repository. [choices]: the ones in an answer of [read]; null: it is not one. */
    internal enum class Names(val read: (GitHubRepo) -> List<String>, val single: Boolean, val choices: (GhResult) -> List<Choice>?) {
        PEOPLE(GhCommands::assignableUsers, false, { named(it, "assignableUsers", "login") }),
        MILESTONE(GhCommands::openMilestones, true, { named(it, "milestones", "title") }),
        LABELS(GhCommands::repoLabels, false, { read -> if (read.ok) StackJson.parseRepoLabels(read.stdout).map { Choice(it.name, it.color, it.description) } else null }),
    }

    private fun named(read: GhResult, connection: String, field: String): List<Choice>? = RepositoryNames.parse(read.stdout, connection, field)?.map { Choice(it) }

    /** Reads the [names] of the repository and asks which ones. null if nothing changes, or if they cannot be read, which [failed] says. */
    internal suspend fun askNames(
        project: Project, target: PrTarget, title: String, names: Names, before: Set<String>, except: String?, failed: (String) -> Unit,
        commandOf: (Set<String>) -> List<String>,
    ): Set<String>? {
        val result = try {
            withBackgroundProgress(project, title) {
                GhReads.getInstance(project).readKept(PrFlows.workDirFor(StackService.getInstance(project), target), names.read(target.github))
            }
        } catch (_: GhNotFoundException) {
            failed(message("state.gh.missing"))
            return null
        }
        val found = names.choices(result)
        if (found == null) {
            failed(result.problem)
            return null
        }
        return PickDialog.ask(project, title, found.filter { it.name != except }, before, names.single, commandOf)
    }

    /** Reads the pull request as its page does and, on the EDT, goes on with it. */
    private fun withOverview(project: Project, target: PrTarget, then: (PullRequestOverview) -> Unit) {
        val service = StackService.getInstance(project)
        val title = message("merge.pr.reading", target.number.toString())
        service.launch {
            val read = try {
                withBackgroundProgress(project, title) {
                    PullRequestOverviewReader(target.github, target.number, runner(project, target)).read()
                }
            } catch (_: GhNotFoundException) {
                return@launch Notifier.error(project, title, message("state.gh.missing"))
            }
            when (read) {
                is OverviewRead.Success -> withContext(Dispatchers.EDT) { then(read.overview) }
                is OverviewRead.Failure -> Notifier.error(project, title, Notifier.html(read.message))
            }
        }
    }

    private fun runner(project: Project, target: PrTarget): suspend (List<String>) -> GhResult {
        val directory = PrFlows.workDirFor(StackService.getInstance(project), target)
        return { args -> GhReads.getInstance(project).read(directory, args) }
    }

    private fun operation(key: String, target: PrTarget): String = message("op.page.$key", target.number.toString())

    private fun write(project: Project, target: PrTarget, key: String, args: List<String>, done: () -> Unit = {}) = PrFlows.executeOnPr(
        project, target, operation(key, target), listOf(GhCall(args)), message("op.list.$key.done", target.number.toString()), onDone = done,
    )
}
