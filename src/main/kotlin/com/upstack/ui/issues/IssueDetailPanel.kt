package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.components.JBTabbedPane
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.IssueFlows
import com.upstack.actions.PrFlows
import com.upstack.gh.CloseReason
import com.upstack.gh.CommentKind
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import com.upstack.stack.GhCall
import com.upstack.stack.Issue
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueEvent
import com.upstack.stack.IssueField
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueSetup
import com.upstack.stack.IssueStarts
import com.upstack.stack.IssueState
import com.upstack.stack.IssueStatus
import com.upstack.stack.IssueWork
import com.upstack.stack.PrComment
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.Reference
import com.upstack.stack.StackService
import com.upstack.stack.StartedIssues
import com.upstack.stack.Subject
import com.upstack.stack.Suggestion
import com.upstack.stack.WorkHere
import com.upstack.stack.WriteOutcome
import com.upstack.ui.kit.AgeLabel
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.Column
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.Slot
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.card
import com.upstack.ui.kit.color
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.CardList
import com.upstack.ui.page.CommentBox
import com.upstack.ui.page.GitHubPage
import com.upstack.ui.page.PageEditors
import com.upstack.ui.page.Written
import com.upstack.ui.page.afterSending
import com.upstack.ui.page.pageLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Color
import java.time.Instant
import javax.swing.JComponent
import javax.swing.JPanel

/** The tabs of the page of an issue, in order. */
internal enum class IssueTab { OVERVIEW, WORK, ACTIVITY }

/**
 * The page of an issue, in its editor tab, as the one of a pull request ([GitHubPage]): its description, its comments with
 * the main things that happened between them, and who and what it is linked to. *Work* has its branches and its pull requests
 * ([IssueWorkTab]), and *Activity* everything that happened.
 */
internal class IssueDetailPanel(
    project: Project, override val target: Subject, refreshMillis: Long = REFRESH_MILLIS, timeoutMillis: Long = TIMEOUT_MILLIS,
) : GitHubPage(project, target, refreshMillis, timeoutMillis, message("issue.loading")) {
    private val memory = IssueMemory.getInstance(project)
    private val reader = memory.reader(target.github, runGh)
    /** What GitHub said last. A read that fails keeps the one before. */
    private var issue: Issue? = null
    /** What was changed here and GitHub does not say yet, by what it changes. */
    private val changes = LinkedHashMap<String, (Issue) -> Issue>()
    /** What is shown: what GitHub said, with what was changed here. */
    internal val current: Issue? get() = issue?.let { changes.values.fold(it) { now, change -> change(now) } }
    internal val properties = IssueProperties(project, target.github) { showProblem(message("page.write.failed", operation("read"), it)) }
    internal val flows = IssueFlows(project)
    private val work = IssueWorkTab(this, flows)
    internal val relations = IssueRelationsMenu(project, this)
    internal val projects = IssueProjectsPart(this)
    internal val more = IssueMoreMenu(project, this)
    /** What of this project may be for it. */
    private var here: WorkHere? = null
    private var hereJob: Job? = null
    private val workSlot = Slot()
    private val side = IssueSide(this, ::fold)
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
        val pieces = Column().apply {
            border = JBUI.Borders.empty(12)
            add(workSlot)
        }
        for ((tab, view) in listOf(IssueTab.OVERVIEW to scrolled(), IssueTab.WORK to scroll(pieces), IssueTab.ACTIVITY to scroll(everything))) {
            tabs.addTab(message("issue.tab.${tab.name.lowercase()}"), null, view, Help(message("help.issue.tab.${tab.name.lowercase()}"), reads).html)
        }
        lay(tabs, reads)
        memory.page(target.url)?.let { issue = it.issue; readAt = it.readAt; whole = it.whole; it.projects?.let(projects::take); render() }
        start()
        // A branch, a stack or what was started for it: they change here, not on GitHub.
        scope.launch { StackService.getInstance(project).state.collect { readHere() } }
        scope.launch { StartedIssues.getInstance(project).version.collect { readHere() } }
        // Its menus open at once with what the repository offers.
        scope.launch { if (properties.setup(quiet = true) != null) render() }
    }

    fun show(tab: IssueTab) { tabs.selectedIndex = tab.ordinal }

    // ---------------------------------------------------------------- reading

    override suspend fun askPulse(): String? = reader.pulse(target.number)

    override suspend fun read(all: Boolean, problems: MutableList<String>, part: (() -> Unit) -> Unit): () -> Unit {
        // Apart: what the login cannot read stops nothing else.
        if (all || projects.last == null) readProjects()
        return readIssue(problems)
    }

    private fun readProjects() = scope.launch {
        try { projects.read(reader) } catch (_: GhNotFoundException) { return@launch }
        readAt?.let(::remember)
        render()
    }

    private suspend fun readIssue(problems: MutableList<String>): () -> Unit = when (val read = reader.issue(target.number)) {
        is IssueRead.Failure -> { problems += read.message; {} }
        // What was read before the last hundred is not read again: it stays.
        is IssueRead.Success -> { { issue = read.value.copy(events = issue?.let { read.value.events.after(it.events) } ?: read.value.events) } }
    }

    override fun remember(at: Instant) { issue?.let { memory.keep(target.url, IssueMemory.Page(it, at, whole, projects.last)) } }

    private fun readHere() {
        hereJob?.cancel(null)
        hereJob = scope.launch {
            val now = withContext(Dispatchers.IO) { flows.here(target) }
            if (now == here) return@launch
            here = now
            render()
        }
    }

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
        val read = current ?: return
        val row = read.row
        headerSlot.show(listOf(row.title, row.state, row.type, row.author, row.createdAt, read.locked, read.can.edit)) { header(read) }
        showDescription()
        page.sideFolded = folded
        sideSlot.show(listOf(read.copy(body = "", events = read.events.copy(all = emptyList())), folded, writes.running, properties.known, projects.stamp)) { side.build(read, folded, writes.running) }
        headSlot.show(row.comments) { textLabel(message("page.tile.comments")).apply { font = JBFont.h4().asBold() } }
        for (slot in earlierSlots) slot.show(listOf(read.events.before, read.events.total - read.events.all.size, readingEarlier)) { earlier(read) }
        list.show(read.events.all.filter { it.main && it.id !in guesses.gone }.sortedBy { it.id != read.pinnedComment }.map { event -> card(event, read) })
        val current = flows.currentBranch(target)
        workSlot.show(listOf(row, read.branches, read.blockedBy, read.events.all.mapNotNull { it.pull }, here, current)) { work.build(read, here, current) }
        val pieces = IssueWork.of(read, here).sumOf { it.pieces.size }
        title(IssueTab.WORK, if (pieces == 0) "" else " $pieces")
        // The newest first: what one looks for is what has just happened.
        activity.show(read.events.all.asReversed().map { CardList.Card(it.id, it.at, it) { line(it) } })
        title(IssueTab.ACTIVITY, if (read.events.total == 0) "" else " ${read.events.total}")
        updateComments()
        page.isVisible = true
        refreshAges()
    }

    private fun title(tab: IssueTab, more: String) {
        val title = message("issue.tab.${tab.name.lowercase()}") + more
        if (tabs.getTitleAt(tab.ordinal) != title) tabs.setTitleAt(tab.ordinal, title)
    }

    private fun card(event: IssueEvent, read: Issue): CardList.Card {
        val comment = event.comment ?: return CardList.Card(event.id, event.at, event) { line(event) }
        val pinned = comment.id == read.pinnedComment
        val author = read.row.author
        return CardList.Card(event.id, event.at, listOf(comment, author, pinned, read.can.edit, writes.stamp(listOf(comment.id to comment.body)))) {
            conversation.comment(comment, author, commentItems(comment, pinned, read), pinned) { quote(comment.body) }
        }
    }

    private fun commentItems(comment: PrComment, pinned: Boolean, read: Issue): List<MenuItem> = listOfNotNull(
        if (read.can.edit) pin(comment.id, pinned) else null,
        if (comment.editedAt == null) null else MenuItem(message("issue.do.history"), Help(message("help.issue.do.history"), listOf(Help.gh(IssueCommands.versions(target.github, comment.id)))), AllIcons.Vcs.History) { more.history(comment.id, canPutBack = false) },
        MenuItem(message("issue.about.new"), Help(message("help.issue.about"), listOf(Help.gh(IssueCommands.create(target.github, IssueDraft("TITLE", "BODY"))))), AllIcons.General.Add) {
            NewIssue.open(project, target.github, IssueStarts.about(comment.author, comment.body, comment.url), keeps = false)
        },
    )

    private fun pin(id: String, pinned: Boolean): MenuItem {
        val args = IssueCommands.pinComment(target.github, id, !pinned)
        val key = if (pinned) "unpin" else "pin"
        return MenuItem(message("issue.comment.$key"), Help(message("help.issue.comment.$key"), listOf(Help.gh(args))), AllIcons.General.Pin_tab) {
            change(key, args) { it.copy(pinnedComment = id.takeIf { !pinned }) }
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
        return column(ends(WrappingText("${row.title} #${row.number}", textFont = JBFont.h3().asBold()), if (read.can.edit) editLink() else null), about, gap = 4)
            .apply { border = JBUI.Borders.empty(8, 12) }
    }

    private fun fold() {
        folded = !folded
        PropertiesComponent.getInstance(project).setValue(FOLDED, folded)
        render()
    }

    // ---------------------------------------------------------------- writing

    override val written: Written? get() = issue?.let {
        Written(CommentKind.ISSUE, it.row.id, it.row.title, it.body, it.row.author, it.row.createdAt, it.editor, it.editedAt, it.can.edit, it.reactions)
    }

    override fun textArgs(title: String, body: String?): List<String> = IssueCommands.edit(target.url, title, body)
    override fun commentArgs(body: String): List<String> = IssueCommands.comment(target.url, body)
    override fun showComments() = show(IssueTab.OVERVIEW)
    override fun texts(): List<String> = listOfNotNull(issue?.body) + issue?.comments.orEmpty().map { it.body }

    override fun updateComments() {
        val read = current ?: return
        val wrote = comments.isWritten
        val toggle = when {
            read.row.state.open && read.can.close -> CommentBox.Toggle(message(if (wrote) "page.close.comment" else "issue.action.close.completed"),
                Help(message(if (wrote) "help.issue.action.close.comment" else "help.issue.action.close.completed"),
                    listOf(Help.gh(IssueCommands.close(target.url, CloseReason.COMPLETED, "BODY".takeIf { wrote })))))
            !read.row.state.open && read.can.reopen -> CommentBox.Toggle(message(if (wrote) "issue.reopen.comment" else "issue.action.reopen"),
                Help(message(if (wrote) "help.issue.reopen.comment" else "help.issue.action.reopen"), listOf(Help.gh(IssueCommands.reopen(target.url, "BODY".takeIf { wrote })))))
            else -> null
        }
        comments.show(canComment, commentArgs("BODY"), toggle)
    }

    override fun toggleState() {
        val read = current ?: return
        val comment = comments.composer.text.trim()
        if (read.row.state.open) close(CloseReason.COMPLETED, comment) else reopen(comment)
    }

    internal fun close(reason: CloseReason, comment: String = "") = changeState("close", comment, IssueCommands.close(target.url, reason, comment), IssueCategory.valueOf(reason.name))

    internal fun reopen(comment: String = "") = changeState("reopen", comment, IssueCommands.reopen(target.url, comment), IssueCategory.PLANNED)

    /** The comment stays in its box if it is refused. */
    private fun changeState(operation: String, comment: String, args: List<String>, category: IssueCategory, then: List<String>? = null) {
        if (writes.isBusy(STATE)) return
        val status = properties.known?.statuses?.firstOrNull { it.category == category }
        changes[STATE] = { it.copy(row = it.row.copy(state = IssueState(category !in IssueProperties.CLOSED, category.name, status?.name, status?.category))) }
        writes.write(STATE, operation(operation), args, waits = false, then = then?.let { next -> { _: GhResult -> listOf(GhCall(next)) } }, ended = { changes -= STATE }) {
            if (comment.isNotEmpty()) comments.composer.text = afterSending(comments.composer.text, comment)
        }
    }

    /** Runs [args], which changes the part [key] of the issue: [change] shows it at once, and it goes back if GitHub refuses it. */
    internal fun change(key: String, args: List<String>, done: () -> Unit = {}, change: (Issue) -> Issue) {
        if (writes.isBusy(key)) return
        changes[key] = change
        writes.write(key, operation(key), args, ended = { changes -= key }, done = done)
    }

    internal suspend fun chains(of: List<Reference>): IssueRead<List<List<IssueLink>>> =
        try { reader.chains(of) } catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }

    /** Changes the description there is now with [change]; null from it: what it was about is not there any more. */
    internal fun rewrite(what: String = "checks", change: (String) -> String?) {
        val read = issue ?: return
        writes.rewrite(read.row.id, operation(what), { IssueCommands.editBody(target.url, it) }, change) { showProblem(message("issue.check.gone")) }
    }

    /** Reads something that is seen only when it is asked for. */
    internal fun <T : Any> ask(key: String, args: List<String>, parse: (String) -> T?, then: (T) -> Unit) = choose("ask/$key") {
        val read = try { withBackgroundProgress(project, operation(key)) { reader.one(args, parse) } } catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }
        when (read) {
            is IssueRead.Failure -> showProblem(message("page.write.failed", operation(key), read.message))
            is IssueRead.Success -> then(read.value)
        }
    }

    internal fun say(text: String) = banner.show(text)

    /** [calls] change its projects: [change] shows it once GitHub took them, and then they are read again. */
    internal fun writeProjects(calls: List<List<String>>, change: () -> Unit) =
        writes.write("projects", operation("projects"), calls.first(), then = { calls.drop(1).map { GhCall(it) } }, holds = false) { change(); render(); readProjects() }

    /** Runs what leaves the repository without the issue: its tab closes. [then] gets what it printed. */
    internal fun leave(key: String, args: List<String>, then: (String) -> Unit) {
        var said = ""
        PrFlows.writeOnGitHub(project, target, operation(key), args, changes = false, waits = true, then = { said = it.stdout; emptyList() }) { outcome ->
            ApplicationManager.getApplication().invokeLater({
                when (outcome) {
                    is WriteOutcome.Refused -> showProblem(message("page.write.failed", operation(key), outcome.error))
                    WriteOutcome.NotRun -> Unit
                    WriteOutcome.Done -> {
                        PageEditors.close(project, target.url)
                        memory.forget(target.url)
                        PullRequestChanges.tell(project, target.url)
                        then(said)
                    }
                }
            }, ModalityState.any())
        }
    }

    internal fun answer(suggestion: Suggestion, accept: Boolean) =
        change(if (accept) "suggestion" else "suggestion.no", IssueCommands.answer(target.github, issue?.row?.id.orEmpty(), suggestion, accept)) { it.copy(suggestions = it.suggestions - suggestion) }

    override fun descriptionMenu(): JComponent? = current?.takeIf { it.can.edit }?.let { read ->
        iconLink(AllIcons.Actions.Checked, message("issue.checks"), Help(message("help.issue.checks"))) { showMenu(it, relations.checks(current ?: read)) }
    }

    internal fun change(key: String, change: IssueChange) = change(key, IssueCommands.edit(target.url, change)) { now ->
        change.on(now).let { it.copy(row = it.row.copy(labels = it.row.labels.map { one -> if (one.color.isEmpty()) properties.label(one.name) else one })) }
    }

    // ---------------------------------------------------------------- its properties

    /** What is being chosen: not two windows for a double click. */
    private val choosing = HashSet<String>()

    internal fun choose(key: String, ask: suspend (Issue) -> Unit) {
        val read = current ?: return
        if (writes.isBusy(key) || !choosing.add(key)) return
        scope.launch { ask(read) }.invokeOnCompletion { choosing -= key }
    }

    /** Asks which ones, and writes only the difference. */
    private fun pick(key: String, what: String, before: (Issue) -> Collection<String>, changeOf: (add: Set<String>, remove: Set<String>) -> IssueChange) = choose(key) { read ->
        val had = before(read).toSet()
        fun change(now: Set<String>) = changeOf(now - had, had - now)
        properties.pick(what, operation(key), had) { IssueCommands.edit(target.url, change(it)) }?.let { change(key, change(it)) }
    }

    internal fun editLabels() = pick("labels", "label", { it.row.labels.map { one -> one.name } }) { add, remove -> IssueChange(addLabels = add, removeLabels = remove) }
    internal fun editAssignees() = pick("assignees", "assignee", { it.row.assignees }) { add, remove -> IssueChange(addPeople = add, removePeople = remove) }
    internal fun editMilestone() = pick("milestone", "milestone", { listOfNotNull(it.row.milestone?.title) }) { add, _ -> IssueChange(milestone = add.firstOrNull().orEmpty()) }
    internal fun assignSelf() = change("assignees", IssueChange(addPeople = listOf("@me")))

    internal fun chooseType(anchor: JComponent) = choose("type") { read ->
        val setup = properties.setup() ?: return@choose
        showMenu(anchor, typeItems(setup, read))
    }

    internal fun typeItems(setup: IssueSetup, read: Issue): List<MenuItem> = IssueChange(type = "").let { change ->
        properties.types(setup, read.row.type?.name, { IssueCommands.edit(target.url, change.copy(type = it)) }) { change("type", change.copy(type = it)) }
    }

    internal fun chooseStatus(anchor: JComponent) = choose("status") { read ->
        val setup = properties.setup() ?: return@choose
        showMenu(anchor, statusItems(setup, read))
    }

    internal fun statusItems(setup: IssueSetup, read: Issue): List<MenuItem> = properties.statuses(setup, read.row.state.status, ::statusArgs) { status ->
        if (status.category == IssueCategory.DUPLICATE) closeAsDuplicate()
        else change("status", statusArgs(status)) { it.copy(row = it.row.copy(state = IssueState(status.category !in IssueProperties.CLOSED, status.category.name, status.name, status.category))) }
    }

    private fun statusArgs(status: IssueStatus): List<String> =
        if (status.category == IssueCategory.DUPLICATE) IssueCommands.closeAsDuplicate(target.url, "ISSUE") else IssueCommands.setStatus(target.github, issue?.row?.id.orEmpty(), status.id)

    internal fun chooseField(anchor: JComponent, field: IssueField) = choose(field.id) { read ->
        fun args(values: List<String>) = IssueCommands.setField(target.github, read.row.id, field.id, field.kind, values)
        properties.field(anchor, field, read.row.fields[field.name], ::args) { values, said ->
            changes[field.id] = { it.copy(row = it.row.copy(fields = if (values.isEmpty()) it.row.fields - field.name else it.row.fields + (field.name to said))) }
            writes.write(field.id, operation("field"), args(values), ended = { changes -= field.id })
        }
    }

    internal fun closeAsDuplicate() = choose(STATE) {
        val of = properties.issues(operation("duplicate"), single = true, except = setOf(target.url)) { IssueCommands.closeAsDuplicate(target.url, it.firstOrNull() ?: "ISSUE") }?.single() ?: return@choose
        changeState("duplicate", "", IssueCommands.closeAsDuplicate(target.url, of.url), IssueCategory.DUPLICATE)
    }

    /** It is not one any more: it opens again. */
    internal fun notDuplicate() {
        val read = current ?: return
        val of = read.duplicateOf ?: return
        changeState("not.duplicate", "", IssueCommands.unmarkDuplicate(target.github, read.row.id, of.id), IssueCategory.PLANNED, then = IssueCommands.reopen(target.url))
    }

    internal fun subscribe(state: String) = change("notifications", IssueCommands.subscribe(target.github, issue?.row?.id.orEmpty(), state)) { it.copy(subscription = state) }

    private companion object {
        const val FOLDED = "upstack.issue.page.folded"
    }
}
