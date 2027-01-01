package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.gh.CloseReason
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.stack.Issue
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.Relation
import com.upstack.stack.Suggestion
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.icon
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import com.upstack.ui.kit.webLink
import com.upstack.ui.page.GitHubPage
import com.upstack.ui.page.gear
import com.upstack.ui.page.issueLink
import com.upstack.ui.page.onGitHub
import com.upstack.ui.page.pageLink
import com.upstack.ui.page.sideSection
import com.upstack.ui.page.sideToggle
import javax.swing.Icon
import javax.swing.JComponent

/** The right side of the page of an issue: how it is, who and what it is linked to, and what can be done with it. What can be changed has a gear. */
internal class IssueSide(private val page: IssueDetailPanel, private val fold: () -> Unit) {
    private val url: String get() = page.target.url

    fun build(read: Issue, folded: Boolean, busy: Set<String>): JComponent {
        val row = read.row
        val can = read.can
        val setup = page.properties.known
        val content = column(gap = 14)
        content.add(row(sideToggle(folded, message("help.issue.side"), fold)))
        if (folded) return content
        fun section(name: String, gear: JComponent?, all: List<JComponent>, empty: String = message("page.side.none")) = content.add(sideSection(name, gear, all, empty))
        /** The gear of a part that is changed with `gh issue edit`. */
        fun edit(key: String, name: String, allowed: Boolean, change: IssueChange, action: (JComponent) -> Unit) =
            if (allowed) gear(name, Help(message("help.issue.edit.$key"), listOf(Help.gh(IssueCommands.edit(url, change)))), action) else null

        if (read.suggestions.isNotEmpty()) section(message("issue.side.suggestions"), null, read.suggestions.map { suggestion(it, row.id, can.edit) })
        if (row.state.status != null || setup?.statuses?.isNotEmpty() == true) section(message("issue.side.status"),
            if (can.status) gear(message("issue.side.status"), Help(message("help.issue.edit.status"), listOf(Help.gh(IssueCommands.setStatus(page.target.github, row.id, "STATUS"))))) { page.chooseStatus(it) } else null,
            listOf(textLabel(row.state.text, row.state.icon)))
        section(message("page.side.assignees"), edit("assignees", message("page.side.assignees"), can.assign, IssueChange(addPeople = listOf("USER"))) { page.editAssignees() },
            row.assignees.map { textLabel(it, page.avatar(it)) } + listOfNotNull(if (row.assignees.isEmpty() && can.assign) textLink(message("page.assign.self"),
                Help(message("help.issue.assign.self"), listOf(Help.gh(IssueCommands.edit(url, IssueChange(addPeople = listOf("@me"))))))) { page.assignSelf() } else null))
        section(message("page.side.labels"), edit("labels", message("page.side.labels"), can.labels, IssueChange(addLabels = listOf("LABEL"))) { page.editLabels() },
            if (row.labels.isEmpty()) emptyList() else listOf(WrapRow(*row.labels.map { Chip.label(it.name, it.color) }.toTypedArray())))
        if (row.type != null || setup?.types?.isNotEmpty() == true) section(message("issue.side.type"),
            edit("type", message("issue.side.type"), can.type, IssueChange(type = "TYPE")) { page.chooseType(it) }, listOfNotNull(row.type?.let { textLabel(it.name) }))
        fields(read)?.let { section(message("issue.side.fields"), null, it) }
        section(message("page.side.milestone"), edit("milestone", message("page.side.milestone"), can.milestone, IssueChange(milestone = "MILESTONE")) { page.editMilestone() },
            listOfNotNull(row.milestone?.let { webLink(it.title, it.url) }), message("page.milestone.none"))

        content.add(page.projects.section(read))
        val own = with(page.target.github) { "$owner/$name" }
        read.duplicateOf?.let { section(message("issue.side.duplicate"), null, listOf(issueLink(it, own))) }
        for (relation in Relation.entries) relation.of(read).ifEmpty { null }?.let { all ->
            val name = message("issue.side.${relation.key}") + if (relation == Relation.CHILD) "  ${row.children.first}/${row.children.second}" else ""
            section(name, if (can.edit) page.relations.gear(relation, name, read) else null, all.map { one ->
                ends(issueLink(one, own), if (can.edit) iconLink(AllIcons.Actions.More, message("page.more"), Help(message("help.issue.relate.more", one.named))) { showMenu(it, page.relations.menu(relation, one, read)) } else null)
            })
        }
        if (can.edit) content.add(row(textLink(message("issue.relate"), Help(message("help.issue.relate")), AllIcons.General.Add) { showMenu(content, page.relations.items(read)) }))
        section(message("page.side.development"), null, row.pulls.map(::pull), message("issue.side.no.pulls"))
        read.subscription?.let { state ->
            section(message("issue.side.notifications"), gear(message("issue.side.notifications"), Help(message("help.issue.edit.notifications"),
                listOf(Help.gh(IssueCommands.subscribe(page.target.github, row.id, "SUBSCRIBED"))))) { showMenu(it, subscriptions(read, state)) },
                listOf(WrappingText(message("issue.notifications.${state.lowercase()}"))))
        }
        section(message(if (read.participantCount == 1) "page.side.participant" else "page.side.participants", read.participantCount.toString()), null,
            listOf(WrapRow(*read.participants.map { login ->
                textLabel("", page.avatar(login)).apply { toolTipText = Help(login).html; accessibleContext.accessibleName = login }
            }.toTypedArray())), "")
        content.add(actions(read, GitHubPage.STATE !in busy))
        return content
    }

    /** What each field says: the ones that can be changed, also when they say nothing. */
    private fun fields(read: Issue): List<JComponent>? {
        val known = page.properties.known?.fields.orEmpty()
        val all = if (read.can.fields && known.isNotEmpty()) known.map { field ->
            val said = read.row.fields[field.name]
            val help = Help(message("help.issue.edit.field", field.name), listOf(Help.gh(IssueCommands.setField(page.target.github, read.row.id, field.id, field.kind, emptyList()))))
            lateinit var link: JComponent
            link = textLink(said ?: message("issue.field.none"), help) { page.chooseField(link, field) }
            ends(textLabel(field.name), link)
        } else read.row.fields.map { (name, said) -> ends(textLabel(name), textLabel(said)) }
        return all.ifEmpty { null }
    }

    /** What an agent proposes, why, and whether it is accepted. */
    private fun suggestion(one: Suggestion, id: String, allowed: Boolean): JComponent {
        fun answer(accept: Boolean) = textLink(message(if (accept) "issue.suggest.accept" else "issue.suggest.refuse"), Help(message(if (accept) "help.issue.suggest.accept" else "help.issue.suggest.refuse"),
            listOf(Help.gh(IssueCommands.answer(page.target.github, id, one, accept))))) { page.answer(one, accept) }
        return column(*listOfNotNull<JComponent>(WrappingText(one.text), one.why?.let { WrappingText(it, textFont = JBFont.small(), textColor = NamedColorUtil.getInactiveTextColor()) }, hint(one.who),
            if (allowed) row(answer(true), answer(false)) else null).toTypedArray(), gap = 3)
    }

    private fun subscriptions(read: Issue, now: String): List<MenuItem> = listOf("SUBSCRIBED", "UNSUBSCRIBED", "IGNORED").map { state ->
        MenuItem(message("issue.notifications.do.${state.lowercase()}"), Help(message("help.issue.notifications"), listOf(Help.gh(IssueCommands.subscribe(page.target.github, read.row.id, state)))),
            if (state == now) AllIcons.Actions.Checked else null) { if (state != now) page.subscribe(state) }
    }

    private fun pull(pr: OpenPullRequest): JComponent = pageLink("#${pr.number} ${pr.title}", pr.url).apply {
        icon = pr.icon
    }

    private fun actions(read: Issue, free: Boolean): JComponent {
        val list = column(gap = 8)
        fun action(text: String, help: Help, icon: javax.swing.Icon, run: () -> Unit) = list.add(textLink(text, help, icon, run).apply { isEnabled = free })
        if (read.row.state.open) action(message("issue.start"), page.flows.startHelp(url), AllIcons.General.Add) { page.flows.startWork(page.target, read.row) }
        if (read.row.state.open && read.can.close) {
            for (reason in CloseReason.entries) {
                val key = reason.name.lowercase()
                action(message("issue.action.close.$key"), Help(message("help.issue.action.close.$key"), listOf(Help.gh(IssueCommands.close(url, reason, null)))), AllIcons.Actions.Close) { page.close(reason) }
            }
            action(message("issue.action.close.duplicate"), Help(message("help.issue.action.close.duplicate"), listOf(Help.gh(IssueCommands.closeAsDuplicate(url, "ISSUE")))), AllIcons.Actions.Close) { page.closeAsDuplicate() }
        }
        if (!read.row.state.open && read.can.reopen) {
            action(message("issue.action.reopen"), Help(message("help.issue.action.reopen"), listOf(Help.gh(IssueCommands.reopen(url)))), AllIcons.Actions.Restart) { page.reopen() }
            read.duplicateOf?.let { of ->
                action(message("issue.action.not.duplicate"), Help(message("help.issue.action.not.duplicate"),
                    listOf(Help.gh(IssueCommands.unmarkDuplicate(page.target.github, read.row.id, of.id)), Help.gh(IssueCommands.reopen(url)))), AllIcons.Actions.Undo) { page.notDuplicate() }
            }
        }
        list.add(textLink(message("issue.more"), Help(message("help.issue.more")), AllIcons.Actions.More) { showMenu(list, page.more.items(read)) }.apply { isEnabled = free })
        list.add(onGitHub(url))
        return list
    }
}
