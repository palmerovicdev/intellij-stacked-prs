package com.upstack.ui

import com.intellij.ide.BrowserUtil
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.components.ActionLink
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.actions.PrTarget
import com.upstack.actions.Subject
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueState
import com.upstack.stack.Named
import com.upstack.stack.Reference
import com.upstack.stack.References
import com.upstack.stack.StackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.Component

/** Goes to an issue or a pull request without leaving the IDE. */
internal object GitHubLinks {
    fun open(from: Component, address: String) = open(DataManager.getInstance().getDataContext(from).getData(CommonDataKeys.PROJECT), address)

    /** In the browser, what is not the page of one of them. */
    fun open(project: Project?, address: String) {
        val one = References.parse(address)
        if (project == null || one == null) return BrowserUtil.browse(address)
        val memory = IssueMemory.getInstance(project)
        memory.named(one)?.takeIf { it != Named.Unreadable }?.let { return show(project, one, it, address) }
        // `#12` may be any of the two: GitHub says which.
        memory.scope.launch {
            val directory = PrFlows.workDirFor(StackService.getInstance(project), Subject(address, one.number, one.repo))
            val read = try {
                withBackgroundProgress(project, message("links.opening", "#${one.number}"), cancellable = true) {
                    memory.reader(one.repo) { GhReads.getInstance(project).read(directory, it) }.names(listOf(one))
                }
            } catch (_: GhNotFoundException) { null }
            read?.let(memory::keep)
            withContext(Dispatchers.EDT) { show(project, one, read?.get(one) ?: Named.Unreadable, address) }
        }
    }

    private fun show(project: Project, one: Reference, named: Named, address: String) = when (named) {
        is Named.AnIssue -> IssueEditors.show(project, Subject(named.url, one.number, one.repo))
        is Named.APullRequest -> PrFlows.showPage(project, PrTarget(named.url, one.number, one.repo, null, null, listTitle = named.title))
        Named.Unreadable -> {
            Notifier.info(project, message("links.unreadable", "#${one.number}"))
            BrowserUtil.browse(address)
        }
    }
}

/** Goes to the issue or the pull request at [url], here. */
internal fun pageLink(text: String, url: String): ActionLink {
    lateinit var link: ActionLink
    link = textLink(text, Help(message("help.links.page", text))) { GitHubLinks.open(link, url) }
    return link
}

internal fun issueLink(issue: IssueLink, own: String): ActionLink =
    pageLink("${issue.repository?.takeIf { !it.equals(own, ignoreCase = true) }.orEmpty()}#${issue.number} ${issue.title}", issue.url).apply { icon = issue.state.icon }

internal val IssueState.color: Color get() = when (category) {
    IssueCategory.STARTED -> StackColors.QUEUED
    IssueCategory.COMPLETED -> StackColors.MERGED
    IssueCategory.NOT_PLANNED, IssueCategory.DUPLICATE, IssueCategory.BACKLOG -> StackColors.DRAFT
    IssueCategory.PLANNED, IssueCategory.OTHER -> StackColors.READY
}
internal val IssueState.icon: DotsIcon get() = DotsIcon(color)
