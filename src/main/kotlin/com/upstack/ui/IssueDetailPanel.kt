package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBTabbedPane
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.Subject
import com.upstack.gh.CloseReason
import com.upstack.gh.CommentKind
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.IssueCommands
import com.upstack.stack.Issue
import com.upstack.stack.IssueEvent
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueRead
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestState
import kotlinx.coroutines.launch
import java.awt.Color
import java.time.Instant
import javax.swing.JComponent
import javax.swing.JPanel

/** The tabs of the page of an issue, in order. */
internal enum class IssueTab { OVERVIEW, ACTIVITY }

/**
 * The page of an issue, in its editor tab, as the one of a pull request ([GitHubPage]): its description, its comments with
 * the main things that happened between them, and who and what it is linked to. *Activity* has everything that happened.
 */
internal class IssueDetailPanel(
    project: Project, override val target: Subject, refreshMillis: Long = REFRESH_MILLIS, timeoutMillis: Long = TIMEOUT_MILLIS,
) : GitHubPage(project, target, refreshMillis, timeoutMillis, message("issue.loading")) {
    private val memory = IssueMemory.getInstance(project)
    private val reader = memory.reader(target.github, runGh)
    /** What GitHub said last. A read that fails keeps the one before. */
    private var issue: Issue? = null
    private var readingEarlier = false
    private var folded = PropertiesComponent.getInstance(project).getBoolean(FOLDED)

    private val headSlot = Slot()
    private val earlierSlots = List(2) { Slot() }
    private val list = CardList()
    private val activity = CardList()
    private val tabs = JBTabbedPane()

    internal val tab: IssueTab get() = IssueTab.entries[tabs.selectedIndex]
    internal fun titleOf(tab: IssueTab): String = tabs.getTitleAt(tab.ordinal)
    /** The comments and the events listed among them, by id, in order. */
    internal val shownItems: List<String> get() = list.shown
    internal val shownActivity: List<String> get() = activity.shown

    init {
        top.add(descriptionCard())
        listOf(headSlot, comments, earlierSlots[0], list).forEach(bottom::add)
        val reads = listOf(Help.gh(IssueCommands.issue(target.github, target.number)))
        val everything = Column().apply {
            border = JBUI.Borders.empty(12)
            add(earlierSlots[1])
            add(activity)
        }
        tabs.tabComponentInsets = JBUI.emptyInsets()
        for ((tab, view) in listOf(IssueTab.OVERVIEW to scrolled(), IssueTab.ACTIVITY to scroll(everything))) {
            tabs.addTab(message("issue.tab.${tab.name.lowercase()}"), null, view, Help(message("help.issue.tab.${tab.name.lowercase()}"), reads).html)
        }
        lay(tabs, reads)
        memory.page(target.url)?.let { issue = it.issue; readAt = it.readAt; render() }
        start()
    }

    fun show(tab: IssueTab) { tabs.selectedIndex = tab.ordinal }

    // ---------------------------------------------------------------- reading

    override suspend fun askPulse(): String? = reader.pulse(target.number)

    override suspend fun read(all: Boolean, problems: MutableList<String>): () -> Unit = when (val read = reader.issue(target.number)) {
        is IssueRead.Failure -> { problems += read.message; {} }
        // What was read before the last hundred is not read again: it stays.
        is IssueRead.Success -> { { issue = read.value.copy(events = issue?.let { read.value.events.after(it.events) } ?: read.value.events) } }
    }

    override fun remember(at: Instant) { issue?.let { memory.keep(target.url, IssueMemory.Page(it, at)) } }

    private fun readEarlier() {
        val now = issue ?: return
        val before = now.events.before ?: return
        if (readingEarlier) return
        readingEarlier = true
        render()
        scope.launch {
            val read = try { reader.earlier(target.number, before) } catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }
            readingEarlier = false
            when (read) {
                is IssueRead.Failure -> showProblem(message("page.failed", read.message))
                is IssueRead.Success -> issue = issue?.let { it.copy(events = it.events.after(read.value)) }
            }
            render()
        }
    }

    // ---------------------------------------------------------------- showing

    override fun render() {
        if (disposed) return
        val read = issue ?: return
        val row = read.row
        headerSlot.show(listOf(row.title, row.state, row.type, row.author, row.createdAt, read.locked, read.canEdit)) { header(read) }
        showDescription()
        page.sideFolded = folded
        sideSlot.show(listOf(read.copy(body = "", events = read.events.copy(all = emptyList())), folded, writes.running)) { side(read) }
        headSlot.show(row.comments) { textLabel(message("page.tile.comments")).apply { font = JBFont.h4().asBold() } }
        for (slot in earlierSlots) slot.show(listOf(read.events.before, read.events.total - read.events.all.size, readingEarlier)) { earlier(read) }
        list.show(read.events.all.filter { it.main }.map { event -> card(event, row.author) })
        // The newest first: what one looks for is what has just happened.
        activity.show(read.events.all.asReversed().map { CardList.Card(it.id, it.at, it) { line(it) } })
        val title = message("issue.tab.activity").let { if (read.events.total == 0) it else "$it ${read.events.total}" }
        if (tabs.getTitleAt(IssueTab.ACTIVITY.ordinal) != title) tabs.setTitleAt(IssueTab.ACTIVITY.ordinal, title)
        updateComments()
        page.isVisible = true
        refreshAges()
    }

    private fun card(event: IssueEvent, author: String?): CardList.Card {
        val comment = event.comment ?: return CardList.Card(event.id, event.at, event) { line(event) }
        return CardList.Card(event.id, event.at, listOf(comment, shown(comment.id, comment.body), author, edits.among(listOf(comment.id)), writes.names)) {
            conversation.comment(comment, author) { quote(comment.body) }
        }
    }

    /** One line: who did what, where it leads and when. */
    private fun line(event: IssueEvent): JComponent {
        val who = event.who ?: message("review.thread.deleted.author")
        return WrapRow(*listOfNotNull(
            textLabel(who, avatar(who)).apply { font = JBFont.label().asBold() },
            textLabel(if (event.comment == null) event.text else message("issue.event.commented")),
            event.label?.let { Chip.label(it.name, it.color) },
            event.link?.let { pageLink(it.text, it.url) },
            AgeLabel(event.at, now()),
        ).toTypedArray<JComponent>()).apply { border = JBUI.Borders.emptyLeft(12) }
    }

    private fun earlier(read: Issue): JComponent {
        if (read.events.before == null) return JPanel().apply { isVisible = false }
        if (readingEarlier) return hint(message("issue.earlier.reading"))
        return textLink(message("issue.earlier", (read.events.total - read.events.all.size).coerceAtLeast(1)),
            Help(message("help.issue.earlier"), listOf(Help.gh(IssueCommands.earlier(target.github, target.number, read.events.before))))) { readEarlier() }
    }

    private fun header(read: Issue): JComponent {
        val row = read.row
        val author = row.author ?: message("review.thread.deleted.author")
        val about = WrapRow(*listOfNotNull(
            Chip(row.state.text, Color.WHITE, row.state.color),
            row.type?.let { Chip.status(it.name, StackColors.CURRENT) },
            textLabel(author, avatar(author)),
            AgeLabel(row.createdAt, now()) { message("page.opened", it) },
            if (read.locked) textLabel(message("issue.locked"), AllIcons.Nodes.Padlock) else null,
        ).toTypedArray<JComponent>())
        return column(ends(WrappingText("${row.title} #${row.number}", textFont = JBFont.h3().asBold()), if (read.canEdit) editLink() else null), about, gap = 4)
            .apply { border = JBUI.Borders.empty(8, 12) }
    }

    // ---------------------------------------------------------------- the side

    private fun side(read: Issue): JComponent {
        val row = read.row
        val content = column(gap = 14)
        content.add(row(sideToggle(folded, message("help.issue.side")) {
            folded = !folded
            PropertiesComponent.getInstance(project).setValue(FOLDED, folded)
            render()
        }))
        if (folded) return content
        val own = with(target.github) { "$owner/$name" }
        fun links(key: String, all: List<IssueLink>, more: String = "") {
            if (all.isNotEmpty()) content.add(sideSection(message("issue.side.$key") + more, null, all.map { issueLink(it, own) }, ""))
        }
        content.add(sideSection(message("page.side.assignees"), onGitHub("assignees"), row.assignees.map { textLabel(it, avatar(it)) }, message("page.side.none")))
        content.add(sideSection(message("page.side.labels"), onGitHub("labels"),
            if (row.labels.isEmpty()) emptyList() else listOf(WrapRow(*row.labels.map { Chip.label(it.name, it.color) }.toTypedArray())), message("page.side.none")))
        content.add(sideSection(message("page.side.milestone"), onGitHub("milestone"), listOfNotNull(row.milestone?.let { webLink(it.title, it.url) }), message("page.milestone.none")))
        links("parent", listOfNotNull(read.parent))
        links("children", read.children, "  ${row.children.first}/${row.children.second}")
        links("blocked", read.blockedBy)
        links("blocking", read.blocking)
        content.add(sideSection(message("page.side.development"), onGitHub("development"), row.pulls.map(::pull), message("issue.side.no.pulls")))
        content.add(sideSection(message(if (read.participantCount == 1) "page.side.participant" else "page.side.participants", read.participantCount.toString()), null,
            listOf(WrapRow(*read.participants.map { login ->
                textLabel("", avatar(login)).apply { toolTipText = Help(login).html; accessibleContext.accessibleName = login }
            }.toTypedArray())), ""))
        content.add(actions(read))
        return content
    }

    private fun pull(pr: OpenPullRequest): JComponent = pageLink("#${pr.number} ${pr.title}", pr.url).apply {
        icon = DotsIcon(when (pr.state) {
            PullRequestState.MERGED -> StackColors.MERGED
            PullRequestState.CLOSED -> StackColors.CLOSED
            PullRequestState.OPEN -> if (pr.draft) StackColors.DRAFT else StackColors.READY
        })
    }

    private fun onGitHub(key: String): JComponent = iconLink(AllIcons.General.GearPlain, message("page.side.edit", message("page.side.$key")),
        Help(message("help.issue.side.edit", target.url))) { BrowserUtil.browse(target.url) }

    private fun actions(read: Issue): JComponent {
        val list = column(gap = 8)
        val free = !writes.isBusy(STATE)
        if (read.row.state.open && read.canClose) for (reason in CloseReason.entries) {
            val key = reason.name.lowercase()
            list.add(textLink(message("issue.action.close.$key"), Help(message("help.issue.action.close.$key"), listOf(Help.gh(IssueCommands.close(target.url, reason, null)))),
                AllIcons.Actions.Close) { close(reason, "") }.apply { isEnabled = free })
        }
        if (!read.row.state.open && read.canReopen) list.add(textLink(message("issue.action.reopen"),
            Help(message("help.issue.action.reopen"), listOf(Help.gh(IssueCommands.reopen(target.url)))), AllIcons.Actions.Restart) { toggleState() }.apply { isEnabled = free })
        list.add(webLink(message("page.open.github"), target.url).apply { icon = AllIcons.Ide.External_link_arrow })
        return list
    }

    // ---------------------------------------------------------------- writing

    override val written: Written? get() = issue?.let {
        Written(CommentKind.ISSUE, it.row.id, it.row.title, it.body, it.row.author, it.row.createdAt, it.editor, it.editedAt, it.canEdit, it.reactions)
    }

    override fun textArgs(title: String, body: String?): List<String> = IssueCommands.edit(target.url, title, body)
    override fun commentArgs(body: String): List<String> = IssueCommands.comment(target.url, body)
    override fun showComments() = show(IssueTab.OVERVIEW)
    override fun texts(): List<String> = listOfNotNull(issue?.body) + issue?.comments.orEmpty().map { it.body }

    override fun updateComments() {
        val read = issue ?: return
        val wrote = comments.isWritten
        val toggle = when {
            read.row.state.open && read.canClose -> CommentBox.Toggle(message(if (wrote) "page.close.comment" else "issue.action.close.completed"),
                Help(message(if (wrote) "help.issue.action.close.comment" else "help.issue.action.close.completed"),
                    listOf(Help.gh(IssueCommands.close(target.url, CloseReason.COMPLETED, "BODY".takeIf { wrote })))))
            !read.row.state.open && read.canReopen -> CommentBox.Toggle(message("issue.action.reopen"),
                Help(message("help.issue.action.reopen"), listOf(Help.gh(IssueCommands.reopen(target.url)))))
            else -> null
        }
        comments.show(canComment, commentArgs("BODY"), toggle)
    }

    override fun toggleState() {
        val read = issue ?: return
        if (read.row.state.open) close(CloseReason.COMPLETED, comments.composer.text.trim())
        else write(STATE, operation("reopen"), IssueCommands.reopen(target.url))
    }

    private fun close(reason: CloseReason, comment: String) = write(STATE, operation("close"), IssueCommands.close(target.url, reason, comment)) {
        comments.composer.text = afterSending(comments.composer.text, comment)
    }

    private companion object {
        const val FOLDED = "upstack.issue.page.folded"
    }
}
