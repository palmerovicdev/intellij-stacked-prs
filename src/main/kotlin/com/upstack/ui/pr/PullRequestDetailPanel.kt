package com.upstack.ui.pr

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.ListPrFlows
import com.upstack.actions.PrFlows
import com.upstack.actions.StackFlows
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.IssueCommands
import com.upstack.stack.CheckStatus
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueTies
import com.upstack.stack.NextStep
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.OverviewCheck
import com.upstack.stack.OverviewChecks
import com.upstack.stack.OverviewRead
import com.upstack.stack.PrLink
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestDataKeys
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.PullRequestOverviewReader
import com.upstack.stack.PullRequestProjects
import com.upstack.stack.PullRequestState
import com.upstack.stack.References
import com.upstack.stack.ReviewMarkdown
import com.upstack.stack.ReviewNotes
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewThread
import com.upstack.stack.ReviewThreadRead
import com.upstack.stack.ReviewThreadReader
import com.upstack.stack.Rewrite
import com.upstack.stack.StackService
import com.upstack.stack.StackState
import com.upstack.stack.pulseOf
import com.upstack.ui.issues.IssueProperties
import com.upstack.ui.kit.AgeLabel
import com.upstack.ui.kit.BannerSlot
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.ChoiceButton
import com.upstack.ui.kit.Copying
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.Slot
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.onPress
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import com.upstack.ui.kit.webLink
import com.upstack.ui.page.CardList
import com.upstack.ui.page.CommentBox
import com.upstack.ui.page.ConversationHost
import com.upstack.ui.page.GitHubPage
import com.upstack.ui.page.PageView
import com.upstack.ui.page.Written
import com.upstack.ui.page.afterSending
import com.upstack.ui.review.ReviewChangesPanel
import com.upstack.ui.review.ReviewCommentsPanel
import com.upstack.ui.stack.StackNavigator
import com.upstack.ui.stack.stackHelp
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Rectangle
import java.time.Instant
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/** The tabs of the page of a pull request, in order. */
internal enum class PageTab { OVERVIEW, CHANGES, CHECKS, THREADS }

/** What the parts of the page of a pull request ask of it. */
internal interface PrPage : ConversationHost {
    override val target: PrTarget
    fun openingOf(thread: ReviewThread): String
    fun checksLink(): JComponent
    fun goTo(thread: ReviewThread)
    fun editReviewers()
    fun editAssignees()
    fun assignSelf()
    fun editLabels()
    fun editMilestone()
    /** Chooses an issue that it closes when it gets in. */
    fun linkIssue()
    fun unlinkIssue(issue: IssueLink)
    fun setDraft(draft: Boolean)
    /** The step to merge it, and what it runs. */
    fun take(step: NextStep)
    fun commandsOf(step: NextStep): List<String>
    /** Shows or hides who only commented, here and at the side. */
    fun toggleOtherReviewers()
    fun close(comment: String)
    fun reopen()
    fun archive(archived: Boolean)
    fun lock(locked: Boolean)
}

/**
 * The page of a pull request, in its editor tab, as on GitHub: its state, a summary of what merging it needs, the description,
 * every comment and conversation, and who and what it is linked to ([GitHubPage]).
 * As on GitHub, its changes, its checks and its conversations are in tabs next to it ([PageTab]): each one is made the
 * first time it is opened.
 */
internal class PullRequestDetailPanel(
    project: Project,
    private val pr: OpenPullRequest,
    private val openedWith: PrTarget,
    refreshMillis: Long = REFRESH_MILLIS,
    timeoutMillis: Long = TIMEOUT_MILLIS,
) : GitHubPage(project, openedWith, refreshMillis, timeoutMillis, message("page.loading")), UiDataProvider, PrPage {
    private val service = StackService.getInstance(project)
    private val reader = PullRequestOverviewReader(openedWith.github, openedWith.number, runGh)
    private val sideBuilder = PageSide(this, ::toggleSide)
    private val statusBuilder = PageStatusBox(this) { part -> openPart = part; render() }

    /** With what was last read: an edit starts from the title and the labels there are now. */
    override var target: PrTarget = targetOf(pr)
        private set

    // What GitHub said last. A read that fails keeps the one before.
    private var overview: PullRequestOverview? = null
    private var threads: List<ReviewThread>? = null
    private var checks: List<OverviewCheck>? = null
    private var projects: List<PrLink>? = null
    private var projectsRead = false
    private val memory = PullRequestMemory.getInstance(project)

    private var mergeJob: Job? = null

    // What the user opened or chose: it survives every refresh.
    private var openPart: StatusPart? = null
    private val closedGroups = HashSet<CheckStatus>()
    private var othersOpen = false
    private val expanded = HashMap<String, Boolean>()
    private var filter = Filter.ALL
    private var newestFirst = false
    /** Remembered in the project: the next pull request opens the same. */
    private val folded = SidePart.entries.filterTo(HashSet()) { PropertiesComponent.getInstance(project).getBoolean(FOLDED + it.name) }

    private val picking = HashSet<String>()

    private val statusSlot = Slot()
    private val commentsHeadSlot = Slot()
    private val olderSlot = Slot()
    private val list = CardList()
    private val tabs = JBTabbedPane()
    private val views = HashMap<PageTab, PageView>()

    internal val tab: PageTab get() = PageTab.entries[tabs.selectedIndex]
    internal fun titleOf(tab: PageTab): String = tabs.getTitleAt(tab.ordinal)
    /** The view of [tab], once it has been opened. */
    internal fun viewOf(tab: PageTab): PageView? = views[tab]
    internal fun replyArea(threadId: String): JBTextArea = writes.replyOf(threadId).area
    /** The conversations and comments listed, by id, in order. */
    internal val shownItems: List<String> get() = list.shown

    init {
        listOf(statusSlot, descriptionCard()).forEach(top::add)
        listOf(commentsHeadSlot, comments, olderSlot, list).forEach(bottom::add)
        val overviewTab = scrolled()
        tabs.tabComponentInsets = JBUI.emptyInsets()
        PageTab.entries.forEach { tab ->
            tabs.addTab(message("page.tab.${tab.name.lowercase()}"), null, if (tab == PageTab.OVERVIEW) overviewTab else JPanel(BorderLayout()),
                Help(message("help.page.tab.${tab.name.lowercase()}"), commandsOf(tab)).html)
        }
        tabs.addChangeListener { open(tab) }
        lay(tabs, readCommands()) { views[tab]?.refreshAction?.takeIf { it.isEnabled }?.actionPerformed(null) }
        memory.page(pr.url)?.let(::showRemembered)
        start()
        ReviewNotes.listen(project, pr.url, this) { ApplicationManager.getApplication().invokeLater({ render() }, ModalityState.any()) }
    }

    override fun uiDataSnapshot(sink: DataSink) { sink[PullRequestDataKeys.TARGET] = target }

    // ---------------------------------------------------------------- reading

    private fun readCommands(): List<String> = with(openedWith) {
        listOf(GhCommands.pullRequestOverview(github, number), GhCommands.pullRequestChecks(github, number), GhCommands.reviewThreads(github, number),
            GhCommands.pullRequestProjects(github, number)).map(Help::gh)
    }

    private fun commandsOf(tab: PageTab): List<String> = with(openedWith) {
        when (tab) {
            PageTab.OVERVIEW -> listOf(GhCommands.pullRequestOverview(github, number))
            PageTab.CHANGES -> listOf(GhCommands.prFiles(github, number))
            PageTab.CHECKS -> listOf(PrFlows.checksCommand(openedWith))
            PageTab.THREADS -> listOf(GhCommands.reviewThreads(github, number))
        }
    }.map(Help::gh)

    // ---------------------------------------------------------------- tabs

    /** Goes to [tab]; in the changes, to [file]. */
    fun show(tab: PageTab, file: String? = null) {
        if (tab == PageTab.CHANGES) open(tab, file) else open(tab)
        tabs.selectedIndex = tab.ordinal
    }

    /** Makes the view of [tab] the first time: one that is not opened reads nothing. */
    private fun open(tab: PageTab, file: String? = null) {
        if (disposed || tab == PageTab.OVERVIEW) return
        views[tab]?.let { view ->
            if (file != null) (view as? ReviewChangesPanel)?.showFile(file)
            return
        }
        val view = when (tab) {
            PageTab.CHANGES -> ReviewChangesPanel(project, target, file, ::submitReview, known = threads) { thread ->
                show(PageTab.THREADS)
                thread?.let { (views[PageTab.THREADS] as? ReviewCommentsPanel)?.showThread(it.id) }
            }
            PageTab.CHECKS -> ChecksPanel(project, target, known = checks?.map { it.check })
            else -> ReviewCommentsPanel(project, target, known = threads) { show(PageTab.CHANGES, it) }
        }
        views[tab] = view
        Disposer.register(this, view)
        (tabs.getComponentAt(tab.ordinal) as JPanel).add(view.withButtons(), BorderLayout.CENTER)
        tabs.revalidate()
    }

    /** What the page has just read, for the views that are open: they do not read it again. */
    private fun feedViews() {
        checks?.let { read -> (views[PageTab.CHECKS] as? ChecksPanel)?.feed(read.map { it.check }) }
        threads?.let { read ->
            (views[PageTab.THREADS] as? ReviewCommentsPanel)?.feed(read)
            (views[PageTab.CHANGES] as? ReviewChangesPanel)?.feed(read, overview?.let { it.size to it.commit })
        }
    }

    private fun renderTabs(read: PullRequestOverview) {
        fun title(tab: PageTab, count: Int?) {
            val name = message("page.tab.${tab.name.lowercase()}")
            val text = if (count == null || count == 0) name else "$name ${grouped(count)}"
            if (tabs.getTitleAt(tab.ordinal) != text) tabs.setTitleAt(tab.ordinal, text)
        }
        val failed = checks.orEmpty().count { it.check.status == CheckStatus.FAIL }
        title(PageTab.CHANGES, read.size.files)
        title(PageTab.CHECKS, if (failed > 0) failed else checks?.size)
        val icon = if (failed > 0) AllIcons.General.Error else null
        if (tabs.getIconAt(PageTab.CHECKS.ordinal) !== icon) tabs.setIconAt(PageTab.CHECKS.ordinal, icon)
        title(PageTab.THREADS, threads?.size)
    }

    /** What its tab had when it was closed, until GitHub answers. */
    private fun showRemembered(page: PullRequestMemory.Page) {
        overview = page.overview
        threads = page.threads
        checks = page.checks
        projects = page.projects
        projectsRead = page.projectsRead
        readAt = page.readAt
        whole = page.whole
        target = targetOf(openPullRequest(page.overview))
        render()
    }

    override suspend fun askPulse(): String? = pulseOf(runGh(GhCommands.pullRequestPulse(openedWith.github, openedWith.number)).stdout)

    override suspend fun read(all: Boolean, problems: MutableList<String>, part: (() -> Unit) -> Unit): () -> Unit = coroutineScope {
        val github = openedWith.github
        val number = openedWith.number
        // Afterwards everything changes at once: what one part says goes with what the others say.
        val first = overview == null
        val readOverview = async { reader.read().also { if (first && it is OverviewRead.Success) part { take(it.overview) } } }
        val readChecks = async {
            runGh(GhCommands.pullRequestChecks(github, number)).also { if (first) OverviewChecks.parse(it.stdout)?.let { some -> part { checks = some } } }
        }
        val readThreads = async { ReviewThreadReader.read(github, number, runGh).also { if (first && it is ReviewThreadRead.Success) part { threads = it.threads } } }
        val readProjects = if (all || !projectsRead) async { runGh(GhCommands.pullRequestProjects(github, number)) } else null
        val read = readOverview.await()
        val checksResult = readChecks.await()
        val threadsResult = readThreads.await()
        val projectsResult = readProjects?.await()
        val parsed = OverviewChecks.parse(checksResult.stdout)
        if (read is OverviewRead.Failure) problems += read.message
        if (parsed == null) problems += message("page.failed.checks", checksResult.errorText)
        if (threadsResult is ReviewThreadRead.Failure) problems += message("page.failed.threads", threadsResult.message)
        return@coroutineScope {
            if (read is OverviewRead.Success) take(read.overview)
            if (parsed != null) checks = parsed
            if (threadsResult is ReviewThreadRead.Success) threads = threadsResult.threads
            if (projectsResult != null) {
                projects = PullRequestProjects.parse(projectsResult.stdout)
                projectsRead = true
            }
        }
    }

    private fun take(read: PullRequestOverview) {
        if (overview?.state == PullRequestState.OPEN && read.state == PullRequestState.MERGED) offerAfterMerge(read)
        overview = read
        target = targetOf(openPullRequest(read))
    }

    override fun remember(at: Instant) {
        overview?.let { memory.keep(pr.url, PullRequestMemory.Page(it, threads, checks, projects, projectsRead, at, whole)) }
    }

    override fun afterRender() = feedViews()

    private fun openPullRequest(read: PullRequestOverview): OpenPullRequest = pr.copy(
        title = read.title, head = read.head, base = read.base, draft = read.draft, state = read.state, stack = read.stack,
        details = pr.details?.copy(title = read.title, isDraft = read.draft, labels = read.labels, baseRef = read.base),
    )

    private fun targetOf(from: OpenPullRequest): PrTarget = PrTarget.fromPullRequest(from) ?: openedWith

    // ---------------------------------------------------------------- showing

    override fun render() {
        if (disposed) return
        val read = overview ?: return
        val waiting = ReviewNotes.getInstance(project).of(target.url).size
        headerSlot.show(listOf(read.title, read.number, read.state, read.draft, read.author, read.createdAt, read.base, read.head, read.size, read.stack, read.canEdit, waiting)) { header(read, waiting) }
        val box = PageStatusBox.Data(read, checks, threads, openPart, closedGroups.toSet(), othersOpen, partial)
        statusSlot.show(box) {
            statusBuilder.build(box) { group ->
                if (!closedGroups.add(group)) closedGroups -= group
                render()
            }
        }
        showDescription()
        val side = PageSide.Data(read, threads, projects, projectsRead, writes.running, folded.toSet(), othersOpen)
        page.sideFolded = SidePart.ALL in folded
        sideSlot.show(side) { sideBuilder.build(side) }
        val unresolved = threads.orEmpty().count { !it.resolved }
        commentsHeadSlot.show(listOf(unresolved, filter, newestFirst)) { commentsHead(unresolved) }
        olderSlot.show(read.olderComments) {
            if (read.olderComments == 0) JPanel().apply { isVisible = false }
            else webLink(message("page.older", read.olderComments.toString()), read.url)
        }
        renderItems(read)
        renderTabs(read)
        updateComments()
        page.isVisible = true
        refreshAges()
    }

    private fun toggleSide(part: SidePart) {
        if (!folded.add(part)) folded -= part
        PropertiesComponent.getInstance(project).setValue(FOLDED + part.name, part in folded)
        render()
    }

    private fun renderItems(read: PullRequestOverview) {
        val viewer = read.viewer
        val comments = read.comments.filter { it.id !in guesses.gone }.filter {
            when (filter) {
                Filter.ALL -> true
                Filter.UNRESOLVED -> false
                Filter.MINE -> viewer != null && it.author == viewer
            }
        }.map { CardList.Card(it.id, it.createdAt, listOf(it, read.author, writes.stamp(listOf(it.id to it.body)))) { conversation.comment(it, read.author) { quote(it.body) } } }
        val shown = threads.orEmpty().filter { thread ->
            when (filter) {
                Filter.ALL -> true
                // One being answered stays when someone else resolves it.
                Filter.UNRESOLVED -> !thread.resolved || writes.hasDraft(thread.id)
                Filter.MINE -> viewer != null && thread.comments.any { it.author == viewer }
            }
        }.map { thread ->
            val reply = writes.replyOf(thread.id)
            val working = writes.workOn(thread.id)
            // As on GitHub, a resolved conversation starts closed. One that was open stays so if someone else resolves it.
            val open = expanded.getOrPut(thread.id) { !thread.resolved }
            CardList.Card(thread.id, thread.comments.firstOrNull()?.createdAt, listOf(thread, open, working, read.author, writes.stamp(thread.comments.map { it.id to it.body }))) {
                conversation.thread(thread, read.author, open, working, reply, { showDiff(thread.path) }) { expanded[thread.id] = !open; render() }
            }
        }
        val sorted = (comments + shown).sortedBy { it.at ?: Instant.MAX }.let { if (newestFirst) it.asReversed() else it }
        list.show(sorted)
    }

    private fun header(read: PullRequestOverview, waiting: Int): JComponent {
        val title = WrappingText("${read.title} #${read.number}", textFont = JBFont.h3().asBold())
        val (state, color) = when {
            read.state == PullRequestState.MERGED -> message("status.merged") to StackColors.MERGED
            read.state == PullRequestState.CLOSED -> message("status.closed") to StackColors.CLOSED
            read.draft -> message("status.draft") to StackColors.DRAFT
            else -> message("status.open") to StackColors.READY
        }
        val author = read.author ?: message("review.thread.deleted.author")
        val about = WrapRow(Chip(state, Color.WHITE, color))
        read.stack?.let { position ->
            val current = openPullRequest(read)
            about.add(Chip.stack(position).apply {
                stackHelp(current)?.let { showHelp(it) }
                accessibleContext.accessibleName = message("prs.stack.layers")
                onPress { showStack(current, this) }
            })
        }
        about.add(textLabel(author, avatar(author)))
        about.add(AgeLabel(read.createdAt, now()) { message("page.opened", it) })
        about.add(branch(read.base))
        about.add(textLabel("←"))
        about.add(branch(read.head))
        about.add(textLink("+${grouped(read.size.additions)} −${grouped(read.size.deletions)}",
            Help(message("help.page.changes", read.size.files.toString()), listOf(Help.gh(GhCommands.prFiles(openedWith.github, openedWith.number))))) { show(PageTab.CHANGES) })
        val buttons = JPanel(HorizontalLayout(JBUI.scale(6))).apply {
            isOpaque = false
            if (read.canEdit) add(editLink())
            if (read.state == PullRequestState.OPEN) add(JButton(message("page.review").let { if (waiting == 0) it else "$it ($waiting)" }).apply {
                showHelp(Help(message("help.page.review"), listOf("gh pr review ${read.url} --approve | --request-changes | --comment --body BODY")))
                addActionListener { submitReview() }
            })
        }
        return column(ends(title, JPanel(BorderLayout()).apply { isOpaque = false; add(buttons, BorderLayout.NORTH) }), about, gap = 4)
            .apply { border = JBUI.Borders.empty(8, 12) }
    }

    private fun branch(name: String): JComponent = textLink(name, Help(message("help.page.branch", name)), AllIcons.Vcs.Branch) {
        Copying.copy(name)
        Notifier.info(project, message("page.branch.copied", name))
    }

    private fun showStack(current: OpenPullRequest, under: JComponent) {
        val repository = service.repositoryFor(openedWith.github) ?: return
        StackNavigator(current, { PrFlows.checkoutLayer(project, repository, it) }, { PrFlows.checkoutLayerCommand(repository, it) }, memory, runGh)
            .popup(openedWith.github).showUnderneathOf(under)
    }

    private fun commentsHead(unresolved: Int): JComponent {
        val group = ButtonGroup()
        val buttons = Filter.entries.map { choice ->
            ChoiceButton(if (choice == Filter.UNRESOLVED) message("page.filter.unresolved", unresolved.toString()) else message("page.filter.${choice.key}"), choice == filter).apply {
                group.add(this)
                showHelp(Help(message("help.page.filter.${choice.key}")))
                addActionListener { filter = choice; render() }
            }
        }
        val order = textLink(message(if (newestFirst) "page.order.newest" else "page.order.oldest"), Help(message("help.page.order")), AllIcons.ObjectBrowser.Sorted) {
            newestFirst = !newestFirst
            render()
        }
        val copy = JButton(message("action.Upstack.ReviewComments.text")).apply {
            showHelp(Help(message("action.Upstack.ReviewComments.description"), listOf(Help.gh(GhCommands.reviewThreads(openedWith.github, openedWith.number)))))
            addActionListener { show(PageTab.THREADS) }
        }
        return WrapRow(textLabel(message("page.tile.comments")).apply { font = JBFont.h4().asBold() }, *buttons.toTypedArray(), order, copy)
    }

    /** What the two buttons under the box say and do depends on the state and on whether something is written. */
    override fun updateComments() {
        val read = overview ?: return
        val wrote = comments.isWritten
        val toggle = when {
            read.state == PullRequestState.OPEN && read.canClose -> CommentBox.Toggle(message(if (wrote) "page.close.comment" else "page.action.close"),
                Help(message(if (wrote) "help.page.close.comment" else "help.page.action.close"), listOf(Help.gh(GhCommands.closePr(read.url, "BODY".takeIf { wrote })))))
            read.state == PullRequestState.CLOSED && read.canReopen ->
                CommentBox.Toggle(message("page.action.reopen"), Help(message("help.page.action.reopen"), listOf(Help.gh(GhCommands.reopenPr(read.url)))))
            else -> null
        }
        comments.show(canComment, commentArgs("BODY"), toggle)
    }

    override fun toggleState() = when (overview?.state) {
        PullRequestState.OPEN -> close(comments.composer.text.trim())
        PullRequestState.CLOSED -> reopen()
        else -> Unit
    }

    override val written: Written? get() = overview?.let {
        Written(CommentKind.PULL_REQUEST, it.id, it.title, it.body, it.author, it.createdAt, it.editor, it.editedAt, it.canEdit, it.reactions)
    }

    override fun textArgs(title: String, body: String?): List<String> =
        if (body == null) GhCommands.editTitle(openedWith.url, title) else GhCommands.editPr(openedWith.url, null, title, body)

    override fun otherWays(): JComponent = textLink(message("page.edit.more"), Help(message("help.page.edit.more"))) { PrFlows.editTitle(project, target) }

    override fun commentArgs(body: String): List<String> = GhCommands.commentOnPr(openedWith.url, body)

    override fun showComments() = show(PageTab.OVERVIEW)

    override fun resolved(thread: ReviewThread, resolved: Boolean) { expanded[thread.id] = !resolved }

    override fun texts(): List<String> = listOfNotNull(overview?.body) + overview?.comments.orEmpty().map { it.body } +
        threads.orEmpty().flatMap { thread -> thread.comments.map { it.body } }

    override fun openingOf(thread: ReviewThread): String = thread.comments.firstOrNull()?.let { comment ->
        ReviewReport.parts(comment.body).filterIsInstance<ReviewReport.BodyPart.Text>().firstOrNull()
            ?.text?.lineSequence()?.map(ReviewMarkdown::plain)?.firstOrNull { it.isNotBlank() }
    }?.let { if (it.length > OPENING) it.take(OPENING) + "…" else it } ?: message("comments.suggestion")

    override fun checksLink(): JComponent = textLink(message("page.checks.window"),
        Help(message("help.page.checks.window"), listOf(Help.gh(PrFlows.checksCommand(target))))) { show(PageTab.CHECKS) }

    override fun goTo(thread: ReviewThread) {
        show(PageTab.OVERVIEW)
        if (filter == Filter.MINE) filter = Filter.ALL
        expanded[thread.id] = true
        render()
        // Once it is laid out: it may have just been opened.
        ApplicationManager.getApplication().invokeLater({
            val slot = list[thread.id]
            if (!disposed && slot != null) {
                page.validate()
                slot.scrollRectToVisible(Rectangle(0, 0, slot.width, maxOf(slot.height, page.visibleRect.height)))
            }
        }, ModalityState.any())
    }

    private fun showDiff(path: String) = show(PageTab.CHANGES, path)

    // ---------------------------------------------------------------- writing

    /** It was merged while the page was open: what is left is to bring it here. */
    private fun offerAfterMerge(read: PullRequestOverview) {
        val stack = service.state.value as? StackState.Loaded
        val here = stack?.takeIf { it.repo.github == openedWith.github && it.snapshot.layers.any { layer -> layer.pr?.number == read.number } }
        val options = listOfNotNull(here?.let { BannerSlot.Option(message("action.Upstack.Sync.text")) { StackFlows.sync(project) } })
        banner.show(message("page.banner.merged", read.base), EditorNotificationPanel.Status.Info, *options.toTypedArray())
    }

    private fun submitReview() {
        val read = overview ?: return
        if (writes.isBusy(REVIEW)) return
        // One window for each pull request: asked again, it comes to the front.
        scope.launch {
            val review = ListPrFlows.askReview(project, target, read) ?: return@launch
            write(REVIEW, operation("review"), review.args) {
                review.sent(project, target)
                // From another tab what comes next is not seen.
                val options = if (tab == PageTab.OVERVIEW) emptyList() else listOf(BannerSlot.Option(message("page.banner.overview")) { show(PageTab.OVERVIEW) })
                banner.show(message("page.banner.reviewed"), EditorNotificationPanel.Status.Info, *options.toTypedArray())
            }
        }
    }

    override fun editReviewers() {
        val read = overview ?: return
        // Only who has not answered can be taken out; asking again someone who did starts their review over.
        val asked = read.reviewers.filter { it.state == null }.map { it.handle }.toSet()
        pick("reviewers", ListPrFlows.Names.PEOPLE, asked, except = read.author) {
            GhCommands.editReviewers(read.url, it - asked, asked - it)
        }
    }

    override fun editAssignees() {
        val read = overview ?: return
        val now = read.assignees.toSet()
        pick("assignees", ListPrFlows.Names.PEOPLE, now) {
            GhCommands.editAssignees(read.url, it - now, now - it)
        }
    }

    override fun assignSelf() = write("assignees", operation("assignees"), GhCommands.editAssignees(openedWith.url, listOf("@me"), emptyList()))

    override fun editMilestone() {
        val read = overview ?: return
        pick("milestone", ListPrFlows.Names.MILESTONE, setOfNotNull(read.milestone?.title)) {
            GhCommands.editMilestone(read.url, it.firstOrNull())
        }
    }

    /** Reads what there is to choose from, asks, and writes the difference. */
    private fun pick(key: String, names: ListPrFlows.Names, before: Set<String>, except: String? = null, commandOf: (Set<String>) -> List<String>) {
        // Not two dialogs for a double click: the second one would start from what there was before the first.
        if (writes.isBusy(key) || !picking.add(key)) return
        scope.launch {
            val failed = { error: String -> showProblem(message("page.write.failed", operation(key), error)) }
            ListPrFlows.askNames(project, target, operation(key), names, before, except, failed, commandOf)?.let { write(key, operation(key), commandOf(it)) }
        }.invokeOnCompletion { picking -= key }
    }

    override fun editLabels() {
        val read = overview ?: return
        val now = read.labels.mapTo(LinkedHashSet()) { it.name }
        pick("labels", ListPrFlows.Names.LABELS, now) { GhCommands.editLabels(read.url, it - now, now - it) }
    }

    internal val issuesShown: List<IssueLink> get() = overview?.issues.orEmpty()

    override fun linkIssue() {
        val read = overview ?: return
        scope.launch {
            val title = message("page.issue.link")
            val properties = IssueProperties(project, openedWith.github) { showProblem(message("page.write.failed", title, it)) }
            val one = properties.issues(title, single = true, except = read.issues.mapTo(HashSet()) { it.url }, commandOf = null)?.singleOrNull() ?: return@launch
            write("issues", title, IssueCommands.tie(openedWith.github, one.id, read.id, true))
        }
    }

    /** When its description says it, it has to go from there: otherwise GitHub ties it again. */
    override fun unlinkIssue(issue: IssueLink) {
        val read = overview ?: return
        val title = message("page.issue.unlink", issue.number.toString())
        scope.launch {
            val answer = try { runGh(GhCommands.prBodies(openedWith.github, listOf(read.number))) } catch (_: GhNotFoundException) { null }
            val body = answer?.let { Rewrite.bodies(it.stdout, listOf(read.number)) }?.getValue(read.number)?.second
                ?: return@launch showProblem(message("page.write.failed", title, answer?.problem ?: message("state.gh.missing")))
            val ties = IssueTies(openedWith.github)
            val reference = References.parse(issue.url)
            write("issues", title, if (reference != null && ties.closes(body, reference)) GhCommands.editBody(read.url, ties.tied(body, reference, null))
                else IssueCommands.tie(openedWith.github, issue.id, read.id, false))
        }
    }

    override fun setDraft(draft: Boolean) = PrFlows.setDraft(project, target, draft)

    override fun take(step: NextStep) = when (step) {
        NextStep.MERGE -> merge()
        NextStep.MARK_READY -> setDraft(false)
        NextStep.SEE_CHECKS -> show(PageTab.CHECKS)
        NextStep.SEE_THREADS -> show(PageTab.THREADS)
        NextStep.ASK_REVIEW -> editReviewers()
        NextStep.REVIEW -> submitReview()
        NextStep.UPDATE_BRANCH -> write(STATE, operation("update"), GhCommands.updateBranch(openedWith.url))
        NextStep.CHECK_OUT -> checkOut()
    }

    override fun commandsOf(step: NextStep): List<String> = when (step) {
        NextStep.MERGE -> emptyList()
        NextStep.MARK_READY -> listOf(Help.gh(GhCommands.markReady(openedWith.url)))
        NextStep.SEE_CHECKS -> commandsOf(PageTab.CHECKS)
        NextStep.SEE_THREADS -> commandsOf(PageTab.THREADS)
        NextStep.ASK_REVIEW -> listOf(Help.gh(GhCommands.editReviewers(openedWith.url, listOf("LOGIN"), emptyList())))
        NextStep.REVIEW -> listOf("gh pr review ${openedWith.url} --approve | --request-changes | --comment --body BODY")
        NextStep.UPDATE_BRANCH -> listOf(Help.gh(GhCommands.updateBranch(openedWith.url)))
        NextStep.CHECK_OUT -> target.listPr?.let { pr -> service.repositoryFor(openedWith.github)?.let { listOf(PrFlows.checkoutLayerCommand(it, pr)) } }.orEmpty()
    }

    private fun checkOut() {
        val repository = service.repositoryFor(openedWith.github)
            ?: return showProblem(message("checkout.no.repository", openedWith.github.cliName))
        PrFlows.checkoutLayer(project, repository, target.listPr ?: return)
    }

    private fun merge() {
        // Not two windows for a double click: the first one takes a moment to open.
        if (mergeJob?.isActive != true) mergeJob = ListPrFlows.merge(project, target)
    }

    override fun toggleOtherReviewers() {
        othersOpen = !othersOpen
        render()
    }

    override fun close(comment: String) =
        write(STATE, operation("close"), GhCommands.closePr(openedWith.url, comment.ifEmpty { null })) { comments.composer.text = afterSending(comments.composer.text, comment) }

    override fun reopen() = write(STATE, operation("reopen"), GhCommands.reopenPr(openedWith.url))

    override fun archive(archived: Boolean) {
        val id = overview?.id ?: return
        write(STATE, operation(if (archived) "archive" else "unarchive"), GhCommands.archivePr(openedWith.github, id, archived))
    }

    override fun lock(locked: Boolean) = write(STATE, operation(if (locked) "lock" else "unlock"), GhCommands.lockPr(openedWith.url, locked))

    private fun grouped(count: Int): String = String.format(java.util.Locale.US, "%,d", count)

    private enum class Filter(val key: String) { ALL("all"), UNRESOLVED("unresolved"), MINE("mine") }

    internal companion object {
        private const val FOLDED = "upstack.pull.request.page.folded."
        private const val REVIEW = "review"
        private const val OPENING = 90
    }
}
