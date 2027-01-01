package com.upstack.actions

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueNews
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueWatch
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.StackService
import com.upstack.ui.page.GitHubLinks
import com.upstack.ui.stack.StackToolWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Says what others do in the issues of whoever is logged in, while they look at something else. It asks once every
 * [PERIOD_MILLIS], only while the IDE is the window in use, and one's own changes are never news.
 */
@Service(Service.Level.PROJECT)
internal class IssueNewsWatcher(private val project: Project, private val scope: CoroutineScope) {
    private val started = AtomicBoolean()
    private val watches = HashMap<GitHubRepo, IssueWatch>()
    internal var now: () -> Instant = Instant::now

    fun start() {
        if (ApplicationManager.getApplication().isUnitTestMode || !started.compareAndSet(false, true)) return
        scope.launch {
            while (true) {
                if (UpstackSettings.getInstance().issueNews && ApplicationManager.getApplication().isActive) look()
                delay(PERIOD_MILLIS)
            }
        }
    }

    /** Asks once. What cannot be read is asked the next time: nobody is waiting for it. */
    internal suspend fun look() {
        val service = StackService.getInstance(project)
        val repository = service.repository() ?: return
        val github = service.githubOf(repository)?.takeUnless { it.isSshAlias } ?: return
        val read = try {
            IssueMemory.getInstance(project).reader(github) { GhReads.getInstance(project).read(repository.root.toNioPath(), it) }.watched()
        } catch (_: GhNotFoundException) { return }
        if (read is IssueRead.Success) watches.getOrPut(github) { IssueWatch() }.look(read.value, now()).groupBy { it.issue.url }.let(::tell)
    }

    private fun tell(news: Map<String, List<IssueNews>>) {
        // A page or a list that shows one reads it again.
        news.keys.forEach { PullRequestChanges.tell(project, it) }
        // Back from hours away, one balloon is enough.
        if (news.size > MANY) return Notifier.info(project, message("issue.news.many", news.size), news.values.joinToString("<br>") { Notifier.html(it.first().issue.named) },
            Notifier.action(message("issue.news.see")) { StackToolWindow.showIssues(project) })
        for ((url, some) in news) Notifier.info(project, Notifier.html(some.first().issue.named),
            some.joinToString(" · ") { Notifier.html(message("issue.news.${it.what.name.lowercase()}", it.who.joinToString(", "))) },
            Notifier.action(message("issue.news.open")) { GitHubLinks.open(project, url) })
    }

    companion object {
        private const val PERIOD_MILLIS = 120_000L
        private const val MANY = 3

        fun getInstance(project: Project): IssueNewsWatcher = project.service()
    }
}
