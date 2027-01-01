package com.upstack.actions

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.CloseReason
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.IssueCommands
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueMemory
import com.upstack.stack.Named
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.Reference
import com.upstack.stack.References
import com.upstack.stack.Subject
import com.upstack.stack.WriteOutcome
import git4idea.repo.GitRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** An issue that a merge was to close and GitHub did not: it only does when it gets to the default branch. [root]: where it was merged from. */
internal data class LeftOpen(val root: String, val issue: IssueLink, val reference: Reference)

/** What is left to do with the issues after a merge: shown over the stack until it is done. */
@Service(Service.Level.PROJECT)
internal class LeftOpenIssues(private val project: Project, private val scope: CoroutineScope) {
    private val _all = MutableStateFlow<List<LeftOpen>>(emptyList())
    val all: StateFlow<List<LeftOpen>> = _all.asStateFlow()
    /** What GitHub takes to close them. */
    internal var waitMillis = 8_000L

    /** Looks at the ones that a merge that was just done says that it [closes]. */
    fun after(repository: GitRepository, closes: List<IssueLink>) {
        val asked = closes.mapNotNull { issue -> References.parse(issue.url)?.let { LeftOpen(repository.root.path, issue, it) } }
        if (asked.isEmpty()) return
        scope.launch {
            delay(waitMillis)
            val memory = IssueMemory.getInstance(project)
            val read = try {
                memory.reader(asked.first().reference.repo) { GhReads.getInstance(project).read(repository.root.toNioPath(), it) }.names(asked.map { it.reference })
            } catch (_: GhNotFoundException) { null } ?: return@launch
            memory.keep(read)
            _all.update { now -> (now + asked.filter { (read[it.reference] as? Named.AnIssue)?.state?.open == true }).distinctBy { it.issue.url } }
            asked.forEach { PullRequestChanges.tell(project, it.issue.url) }
        }
    }

    fun forget(one: LeftOpen) = _all.update { it - one }

    fun command(one: LeftOpen): List<String> = IssueCommands.close(one.issue.url, CloseReason.COMPLETED, null)

    fun close(one: LeftOpen) {
        val title = message("op.page.close", one.issue.number.toString())
        PrFlows.writeOnGitHub(project, Subject(one.issue.url, one.issue.number, one.reference.repo), title, command(one), waits = true) { outcome ->
            when (outcome) {
                WriteOutcome.Done -> forget(one)
                is WriteOutcome.Refused -> Notifier.error(project, title, Notifier.html(outcome.error))
                WriteOutcome.NotRun -> Unit
            }
        }
    }

    companion object {
        fun getInstance(project: Project): LeftOpenIssues = project.service()
    }
}
