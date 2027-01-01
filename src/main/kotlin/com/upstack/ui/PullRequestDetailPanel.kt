package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.IdeFrame
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.ListPrFlows
import com.upstack.actions.PrTarget
import com.upstack.actions.PullRequestDataKeys
import com.upstack.actions.PrFlows
import com.upstack.gh.GhReads
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.gh.Environment
import com.upstack.actions.StackFlows
import com.upstack.stack.StackState
import com.upstack.stack.CheckStatus
import com.upstack.stack.NextStep
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.OverviewCheck
import com.upstack.stack.OverviewChecks
import com.upstack.stack.OverviewRead
import com.upstack.stack.PrLink
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.PullRequestOverviewReader
import com.upstack.stack.PullRequestProjects
import com.upstack.stack.PullRequestState
import com.upstack.stack.ReviewMarkdown
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewNotes
import com.upstack.stack.ReviewThread
import com.upstack.stack.ReviewThreadRead
import com.upstack.stack.ReviewThreadReader
import com.upstack.stack.StackService
import com.upstack.stack.pulseOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.HierarchyEvent
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.swing.ButtonGroup
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/** The tabs of the page of a pull request, in order. */
internal enum class PageTab { OVERVIEW, CHANGES, CHECKS, THREADS }

/** What the parts of the page of a pull request ask of it. */
internal interface PrPage : ConversationHost {
    fun openingOf(thread: ReviewThread): String
    fun checksLink(): JComponent
    fun goTo(thread: ReviewThread)
    fun editReviewers()
    fun editAssignees()
    fun assignSelf()
    fun editLabels()
    fun editMilestone()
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

    companion object {
        /** Closing, reopening, archiving and locking: one at a time. */
        const val STATE = "state"
    }
}

/**
 * The page of a pull request, in its editor tab, as on GitHub: its state, a summary of what merging it needs, the description,
 * every comment and conversation, and who and what it is linked to. While it is open it reads GitHub again every
 * [refreshMillis], and changes only what is different: what is being written, what is open and the scroll stay.
 * As on GitHub, its changes, its checks and its conversations are in tabs next to it ([PageTab]): each one is made the
 * first time it is opened.
 */
internal class PullRequestDetailPanel(
    private val project: Project,
    private val pr: OpenPullRequest,
    private val openedWith: PrTarget,
    private val refreshMillis: Long = REFRESH_MILLIS,
    private val timeoutMillis: Long = TIMEOUT_MILLIS,
) : JPanel(BorderLayout()), Disposable, UiDataProvider, PrPage {
    private val service = StackService.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val runGh: suspend (List<String>) -> GhResult = { args ->
        GhReads.getInstance(project).read(PrFlows.workDirFor(service, openedWith), args)
    }

    private val reader = PullRequestOverviewReader(openedWith.github, openedWith.number, runGh)
    private val writes: ConversationWrites = ConversationWrites(
        project, openedWith, redraw = { render(); repaint() },
        // Once it is done the page reads again, as whatever shows the pull request (PullRequestChanges).
        written = { afterRead += it },
        started = { showProblem(null) },
        refused = { title, error -> showProblem(message("page.write.failed", title, error)) },
        resolved = { thread, resolved -> expanded[thread.id] = !resolved },
        otherEditor = { if (it == DESCRIPTION) descriptionEditor else null },
    )
    private val conversation = writes.conversation
    private val sideBuilder = PageSide(this, ::toggleSide)
    private val statusBuilder = PageStatusBox(this) { part -> openPart = part; render() }

    override val web: String get() = writes.web

    /** With what was last read: an edit starts from the title and the labels there are now. */
    override var target: PrTarget = targetOf(pr)
        private set

    // What GitHub said last. A read that fails keeps the one before.
    private var overview: PullRequestOverview? = null
    private var threads: List<ReviewThread>? = null
    private var checks: List<OverviewCheck>? = null
    private var projects: List<PrLink>? = null
    private var projectsRead = false
    private var readAt: Instant? = null
    /** What the short question said when everything was last read, and when that was. */
    private var pulse: String? = null
    private var wholeAt = 0L
    private var triedAt = System.nanoTime()
    private var failures = 0
    private val memory = PullRequestMemory.getInstance(project)

    private var loadJob: Job? = null
    private var mergeJob: Job? = null
    private var generation = 0
    private var disposed = false

    // What the user opened or chose: it survives every refresh.
    private var openPart: StatusPart? = null
    private val closedGroups = HashSet<CheckStatus>()
    private var othersOpen = false
    private val expanded = HashMap<String, Boolean>()
    private var filter = Filter.ALL
    private var newestFirst = false
    /** Remembered in the project: the next pull request opens the same. */
    private val folded = SidePart.entries.filterTo(HashSet()) { PropertiesComponent.getInstance(project).getBoolean(FOLDED + it.name) }

    // What was accepted in a dialog and has not reached GitHub: it is there again when it is opened.
    override val edits: CommentEdits get() = writes.edits
    /** While the title and the description are written over. */
    internal var descriptionEditor: InlineEditor? = null
        private set
    /** What was accepted and is still shown as it was: what runs once the page says what GitHub has. */
    private val afterRead = ArrayList<() -> Unit>()
    private val picking = HashSet<String>()

    private val headerSlot = Slot()
    private val statusSlot = Slot()
    private val descriptionSlot = Slot()
    private val commentsHeadSlot = Slot()
    private val sideSlot = Slot()
    private val olderSlot = Slot()
    private val items = LinkedHashMap<String, Slot>()
    private val list = JPanel(VerticalLayout(JBUI.scale(12))).apply { isOpaque = false }
    private val composer = MarkdownComposer(message("page.compose.placeholder"), web)
    private val commentButton = JButton(message("page.comment"))
    private val closeButton = JButton()
    private val banner = BannerSlot().apply { border = JBUI.Borders.empty(0, 12) }
    private val status = textLabel(message("page.loading")).apply { font = JBFont.small() }
    private val page: PagePanel
    private val tabs = JBTabbedPane()
    private val views = HashMap<PageTab, PageView>()

    internal var now: () -> Instant = Instant::now
    /** Somebody may be looking at it: its tab is shown and the IDE has the focus. Otherwise it is not read on its own. */
    internal var watched: () -> Boolean = { isShowing && ApplicationManager.getApplication().isActive }
    internal val statusText: String get() = status.text
    internal val isLoaded: Boolean get() = page.isVisible
    internal val tab: PageTab get() = PageTab.entries[tabs.selectedIndex]
    internal fun titleOf(tab: PageTab): String = tabs.getTitleAt(tab.ordinal)
    /** The view of [tab], once it has been opened. */
    internal fun viewOf(tab: PageTab): PageView? = views[tab]
    /** What the banner says. */
    internal val problem: String? get() = banner.text
    internal val composerArea: JBTextArea get() = composer.area
    internal fun replyArea(threadId: String): JBTextArea = writes.replyOf(threadId).area
    /** The conversations and comments listed, by id, in order. */
    internal val shownItems: List<String> get() = items.entries.sortedBy { list.getComponentZOrder(it.value) }.map { it.key }

    init {
        commentButton.addActionListener { comment() }
        // Later: Swing's text area breaks if it is measured before it has taken in the change it announces.
        composer.area.onChange { SwingUtilities.invokeLater { if (!disposed) updateComposer() } }
        composer.area.registerKeyboardAction({ if (commentButton.isEnabled) commentButton.doClick() }, PageConversation.SUBMIT, WHEN_FOCUSED)
        closeButton.addActionListener {
            when (overview?.state) {
                PullRequestState.OPEN -> close(composer.text.trim())
                PullRequestState.CLOSED -> reopen()
                else -> Unit
            }
        }
        val buttons = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(row(closeButton, commentButton), BorderLayout.EAST)
        }
        val top = column(statusSlot, descriptionSlot, gap = 14)
        val bottom = column(commentsHeadSlot, composer, buttons, olderSlot, list, gap = 10)
        page = PagePanel(top, sideSlot, bottom).apply { isVisible = false }
        val refresh = JButton(message("checks.refresh")).apply {
            showHelp(Help(message("help.page.refresh", (REFRESH_MILLIS / 1000).toString()), readCommands()))
            addActionListener {
                reload(withProjects = true)
                views[tab]?.refreshAction?.takeIf { it.isEnabled }?.actionPerformed(null)
            }
        }
        add(JPanel(BorderLayout()).apply { add(headerSlot, BorderLayout.CENTER); add(banner, BorderLayout.SOUTH) }, BorderLayout.NORTH)
        // Its scroll bar always there: coming and going it would change the width, and with it one column or two.
        val overviewTab = JPanel(BorderLayout()).apply {
            add(JBScrollPane(page, ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER)
                .apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
        }
        tabs.tabComponentInsets = JBUI.emptyInsets()
        PageTab.entries.forEach { tab ->
            tabs.addTab(message("page.tab.${tab.name.lowercase()}"), null, if (tab == PageTab.OVERVIEW) overviewTab else JPanel(BorderLayout()),
                Help(message("help.page.tab.${tab.name.lowercase()}"), commandsOf(tab)).html)
        }
        tabs.addChangeListener { open(tab) }
        add(tabs, BorderLayout.CENTER)
        add(ends(status, refresh).apply { border = JBUI.Borders.empty(2, 12) }, BorderLayout.SOUTH)
        memory.page(pr.url)?.let(::showRemembered)
        reload(withProjects = true)
        scope.launch {
            while (true) {
                delay(wait())
                // One that is still going is not started over: a slow answer would never arrive.
                if (watched() && loadJob?.isActive != true) reload(quiet = true)
            }
        }
        // Nobody looked at it meanwhile, so it was not read: now it is.
        addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) comeBack()
        }
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {
            override fun applicationActivated(ideFrame: IdeFrame) = comeBack()
        })
        PullRequestChanges.listen(project, this) { if (it == pr.url) reload() }
        ReviewNotes.listen(project, pr.url, this) { ApplicationManager.getApplication().invokeLater({ render() }, ModalityState.any()) }
    }

    /** After an error, twice as long each time, up to five minutes. */
    private fun wait(): Long = (refreshMillis shl failures.coerceAtMost(5)).coerceAtMost(maxOf(refreshMillis, MOST_WAIT_MILLIS))

    private fun comeBack() {
        if (!disposed && watched() && loadJob?.isActive != true && System.nanoTime() - triedAt > TimeUnit.MILLISECONDS.toNanos(wait())) reload(quiet = true)
    }

    override fun uiDataSnapshot(sink: DataSink) { sink[PullRequestDataKeys.TARGET] = target }

    override fun dispose() {
        disposed = true
        generation++
        scope.cancel()
    }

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
            PageTab.CHANGES -> ReviewChangesPanel(project, target, file, ::submitReview) { thread ->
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
        target = targetOf(openPullRequest(page.overview))
        render()
    }

    private fun clock(time: Instant): String = TIME.format(time.atZone(java.time.ZoneId.systemDefault()))

    /** [quiet]: the one of every 30 seconds, which says nothing while it reads. */
    private fun reload(quiet: Boolean = false, withProjects: Boolean = false) {
        val version = ++generation
        loadJob?.cancel(null)
        if (!quiet) status.text = readAt?.let { message("page.again", clock(it)) } ?: message("page.loading")
        triedAt = System.nanoTime()
        loadJob = scope.launch {
            var asked: String? = null
            if (quiet) {
                // Before the rest: what changes while it is read is seen the next time.
                asked = try { withTimeoutOrNull(timeoutMillis) { pulseOf(runGh(GhCommands.pullRequestPulse(openedWith.github, openedWith.number)).stdout) } }
                catch (_: GhNotFoundException) { null }
                if (version != generation) return@launch
                // It does not see everything (reactions, a comment written again): every few minutes, whole anyway.
                if (asked != null && asked == pulse && System.nanoTime() - wholeAt < TimeUnit.MILLISECONDS.toNanos(WHOLE_MILLIS)) {
                    failures = 0
                    readAt = now()
                    overview?.let { memory.keep(pr.url, PullRequestMemory.Page(it, threads, checks, projects, projectsRead, now())) }
                    status.text = message("page.updated", clock(now()))
                    componentsOf(this@PullRequestDetailPanel).filterIsInstance<AgeLabel>().forEach { it.refresh(now()) }
                    return@launch
                }
            }
            val github = openedWith.github
            val number = openedWith.number
            val problems = mutableListOf<String>()
            try {
                // One that never answers would stop the ones after it.
                withTimeout(timeoutMillis) {
                    val readChecks = async { runGh(GhCommands.pullRequestChecks(github, number)) }
                    val readThreads = async { ReviewThreadReader.read(github, number, runGh) }
                    val readProjects = if (withProjects || !projectsRead) async { runGh(GhCommands.pullRequestProjects(github, number)) } else null
                    val read = reader.read()
                    val checksResult = readChecks.await()
                    val threadsResult = readThreads.await()
                    val projectsResult = readProjects?.await()
                    if (version != generation) return@withTimeout
                    when (read) {
                        is OverviewRead.Success -> {
                            if (overview?.state == PullRequestState.OPEN && read.overview.state == PullRequestState.MERGED) offerAfterMerge(read.overview)
                            overview = read.overview
                        }
                        is OverviewRead.Failure -> problems += read.message
                    }
                    val parsed = OverviewChecks.parse(checksResult.stdout)
                    if (parsed != null) checks = parsed else problems += message("page.failed.checks", checksResult.errorText)
                    when (threadsResult) {
                        is ReviewThreadRead.Success -> threads = threadsResult.threads
                        is ReviewThreadRead.Failure -> problems += message("page.failed.threads", threadsResult.message)
                    }
                    if (projectsResult != null) {
                        projects = PullRequestProjects.parse(projectsResult.stdout)
                        projectsRead = true
                    }
                }
            } catch (_: GhNotFoundException) {
                problems += message("state.gh.missing")
            } catch (_: TimeoutCancellationException) {
                problems += message("page.failed.timeout")
            }
            if (version != generation) return@launch
            val time = now()
            failures = if (problems.isEmpty()) 0 else failures + 1
            pulse = asked.takeIf { problems.isEmpty() }
            wholeAt = System.nanoTime()
            if (problems.isEmpty()) readAt = time
            overview?.let {
                target = targetOf(openPullRequest(it))
                memory.keep(pr.url, PullRequestMemory.Page(it, threads, checks, projects, projectsRead, readAt ?: time))
            }
            status.text = if (problems.isEmpty()) message("page.updated", clock(time))
            else message("page.failed", problems.first().lineSequence().first())
            status.toolTipText = if (problems.isEmpty()) null else Help(problems.joinToString("\n")).html
            status.icon = if (problems.isEmpty()) null else AllIcons.General.Warning
            if (problems.any { "gh auth login" in it }) offerLogIn()
            afterRead.toList().also { afterRead.clear() }.forEach { it() }
            render()
            feedViews()
        }
    }

    private fun openPullRequest(read: PullRequestOverview): OpenPullRequest = pr.copy(
        title = read.title, head = read.head, base = read.base, draft = read.draft, state = read.state, stack = read.stack,
        details = pr.details?.copy(title = read.title, isDraft = read.draft, labels = read.labels, baseRef = read.base),
    )

    private fun targetOf(from: OpenPullRequest): PrTarget = PrTarget.fromPullRequest(from) ?: openedWith

    // ---------------------------------------------------------------- showing

    private fun render() {
        if (disposed) return
        val read = overview ?: return
        val waiting = ReviewNotes.getInstance(project).of(target.url).size
        headerSlot.show(listOf(read.title, read.number, read.state, read.draft, read.author, read.createdAt, read.base, read.head, read.size, read.stack, read.canEdit, waiting)) { header(read, waiting) }
        statusSlot.show(PageStatusBox.Data(read, checks, threads, openPart, closedGroups.toSet(), othersOpen)) {
            statusBuilder.build(PageStatusBox.Data(read, checks, threads, openPart, closedGroups.toSet(), othersOpen)) { group ->
                if (!closedGroups.add(group)) closedGroups -= group
                render()
            }
        }
        descriptionSlot.show(listOf(read.body, read.editor, read.editedAt, read.reactions, read.canEdit, descriptionEditor, descriptionEditor?.let { read.title })) { description(read) }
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
        updateComposer()
        page.isVisible = true
        val time = now()
        componentsOf(this).filterIsInstance<AgeLabel>().forEach { it.refresh(time) }
    }

    private class Item(val id: String, val at: Instant?, val data: Any, val build: () -> JComponent)

    private fun toggleSide(part: SidePart) {
        if (!folded.add(part)) folded -= part
        PropertiesComponent.getInstance(project).setValue(FOLDED + part.name, part in folded)
        render()
    }

    private fun renderItems(read: PullRequestOverview) {
        val viewer = read.viewer
        val comments = read.comments.filter {
            when (filter) {
                Filter.ALL -> true
                Filter.UNRESOLVED -> false
                Filter.MINE -> viewer != null && it.author == viewer
            }
        }.map { Item(it.id, it.createdAt, Triple(it, read.author, edits.among(listOf(it.id)))) { conversation.comment(it, read.author) { quote(it.body) } } }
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
            Item(thread.id, thread.comments.firstOrNull()?.createdAt, listOf(thread, open, working, read.author, edits.among(thread.comments.map { it.id }))) {
                conversation.thread(thread, read.author, open, working, reply, { showDiff(thread.path) }) { expanded[thread.id] = !open; render() }
            }
        }
        val sorted = (comments + shown).sortedBy { it.at ?: Instant.MAX }.let { if (newestFirst) it.asReversed() else it }
        val before = items.toMap()
        items.clear()
        sorted.forEach { item -> items[item.id] = before[item.id] ?: Slot() }
        val slots = items.values.toList()
        if (list.components.toList() != slots) keepingFocus(list) {
            list.removeAll()
            slots.forEach(list::add)
        }
        sorted.forEach { item -> items.getValue(item.id).show(item.data, item.build) }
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
            if (read.canEdit) add(iconLink(AllIcons.Actions.Edit, message("page.edit.pr"),
                Help(message("help.page.edit.pr"), listOf(Help.gh(GhCommands.editPr(read.url, null, "TITLE", "BODY"))))) { editDescription() })
            if (read.state == PullRequestState.OPEN) add(JButton(message("page.review").let { if (waiting == 0) it else "$it ($waiting)" }).apply {
                showHelp(Help(message("help.page.review"), listOf("gh pr review ${read.url} --approve | --request-changes | --comment --body BODY")))
                addActionListener { submitReview() }
            })
        }
        return column(ends(title, JPanel(BorderLayout()).apply { isOpaque = false; add(buttons, BorderLayout.NORTH) }), about, gap = 4)
            .apply { border = JBUI.Borders.empty(8, 12) }
    }

    private fun branch(name: String): JComponent = textLink(name, Help(message("help.page.branch", name)), AllIcons.Vcs.Branch) {
        CopyPasteManager.getInstance().setContents(StringSelection(name))
        Notifier.info(project, message("page.branch.copied", name))
    }

    private fun showStack(current: OpenPullRequest, under: JComponent) {
        val repository = service.repositoryFor(openedWith.github) ?: return
        StackNavigator(current, { PrFlows.checkoutLayer(project, repository, it) }, { PrFlows.checkoutLayerCommand(repository, it) }, memory, runGh)
            .popup(openedWith.github).showUnderneathOf(under)
    }

    private fun description(read: PullRequestOverview): JComponent {
        descriptionEditor?.let { editor ->
            editor.onGitHub(read.title, read.body)
            return box(editor)
        }
        val who = if (read.editedAt != null) AgeLabel(read.editedAt, now()) { message("page.description.edited", read.editor ?: read.author.orEmpty(), it) }
        else AgeLabel(read.createdAt, now()) { message("page.description.written", read.author ?: message("review.thread.deleted.author"), it) }
        val edit = if (read.canEdit) iconLink(AllIcons.Actions.Edit, message("page.edit.pr"),
            Help(message("help.page.edit.pr"), listOf(Help.gh(GhCommands.editPr(read.url, null, "TITLE", "BODY"))))) { editDescription() } else null
        return box(column(
            ends(who, edit),
            if (read.body.isBlank()) hint(message("page.description.none")) else MarkdownView(read.body, web),
            conversation.reactions(read.id, read.reactions),
        ))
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
    private fun updateComposer() {
        val read = overview ?: return
        val written = composer.text.isNotBlank()
        val free = !writes.isBusy(COMMENT) && !writes.isBusy(PrPage.STATE)
        commentButton.isEnabled = written && free
        commentButton.showHelp(Help(message("help.page.comment"), listOf(Help.gh(GhCommands.commentOnPr(read.url, "BODY"))), if (free && !written) message("off.nothing.written") else null))
        composer.area.isEditable = free
        val open = read.state == PullRequestState.OPEN
        closeButton.isVisible = if (open) read.canClose else read.state == PullRequestState.CLOSED && read.canReopen
        closeButton.isEnabled = free
        closeButton.text = message(if (!open) "page.action.reopen" else if (written) "page.close.comment" else "page.action.close")
        closeButton.showHelp(
            if (open) Help(message(if (written) "help.page.close.comment" else "help.page.action.close"), listOf(Help.gh(GhCommands.closePr(read.url, "BODY".takeIf { written }))))
            else Help(message("help.page.action.reopen"), listOf(Help.gh(GhCommands.reopenPr(read.url)))),
        )
    }

    override fun now(): Instant = now.invoke()

    override fun avatar(login: String): Icon = writes.avatar(login)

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
            val slot = items[thread.id]
            if (!disposed && slot != null) {
                page.validate()
                slot.scrollRectToVisible(Rectangle(0, 0, slot.width, maxOf(slot.height, page.visibleRect.height)))
            }
        }, ModalityState.any())
    }

    private fun showDiff(path: String) = show(PageTab.CHANGES, path)

    internal fun quote(body: String) {
        composer.quote(body)
        composer.scrollRectToVisible(Rectangle(0, 0, composer.width, composer.height))
    }

    // ---------------------------------------------------------------- writing

    /** What is not in a card can be asked again as soon as GitHub answers. */
    private fun write(key: String, title: String, args: List<String>, done: () -> Unit = {}) = writes.write(key, title, args, holds = false, done = done)

    private fun showProblem(text: String?) = if (text == null) banner.clear() else banner.show(text, EditorNotificationPanel.Status.Error)

    /** Without a session nothing can be read: what fixes it is to log in, not the error of gh. */
    private fun offerLogIn() {
        val host = Environment.loginHost(openedWith.github)
        banner.show(message("error.signed.out", host), EditorNotificationPanel.Status.Warning,
            BannerSlot.Option(message("action.log.in")) { if (StackFlows.logIn(project, host)) reload(withProjects = true) })
    }

    /** It was merged while the page was open: what is left is to bring it here. */
    private fun offerAfterMerge(read: PullRequestOverview) {
        val stack = service.state.value as? StackState.Loaded
        val here = stack?.takeIf { it.repo.github == openedWith.github && it.snapshot.layers.any { layer -> layer.pr?.number == read.number } }
        val options = listOfNotNull(here?.let { BannerSlot.Option(message("action.Upstack.Sync.text")) { StackFlows.sync(project) } })
        banner.show(message("page.banner.merged", read.base), EditorNotificationPanel.Status.Info, *options.toTypedArray())
    }

    private fun operation(key: String): String = message("op.page.$key", openedWith.number.toString())

    private fun comment() {
        val sent = composer.text
        write(COMMENT, operation("comment"), GhCommands.commentOnPr(openedWith.url, sent.trim())) { composer.text = afterSending(composer.text, sent) }
    }

    override fun reply(threadId: String, area: JBTextArea) = writes.reply(threadId, area)
    override fun resolve(thread: ReviewThread, resolved: Boolean) = writes.resolve(thread, resolved)
    override fun react(id: String, content: String, add: Boolean) = writes.react(id, content, add)

    /** Writes over the title and the description in their place. */
    internal fun editDescription() {
        val read = overview ?: return
        show(PageTab.OVERVIEW)
        val editor = descriptionEditor ?: InlineEditor(web, read.title, read.body, { title, body ->
            if (body == read.body.trim()) GhCommands.editTitle(read.url, title) else GhCommands.editPr(read.url, null, title, body)
        }, onSave = ::saveDescription, onCancel = { descriptionEditor = null; render() },
            other = textLink(message("page.edit.more"), Help(message("help.page.edit.more"))) { PrFlows.editTitle(project, target) },
        ).also { descriptionEditor = it }
        render()
        editor.scrollRectToVisible(Rectangle(0, 0, editor.width, editor.height))
        editor.start()
    }

    private fun saveDescription(editor: InlineEditor) = write(DESCRIPTION, operation("description"), editor.args) { descriptionEditor = null }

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

    override fun editLabels() = PrFlows.editLabels(project, target)

    override fun setDraft(draft: Boolean) = PrFlows.setDraft(project, target, draft)

    override fun take(step: NextStep) = when (step) {
        NextStep.MERGE -> merge()
        NextStep.MARK_READY -> setDraft(false)
        NextStep.SEE_CHECKS -> show(PageTab.CHECKS)
        NextStep.SEE_THREADS -> show(PageTab.THREADS)
        NextStep.ASK_REVIEW -> editReviewers()
        NextStep.REVIEW -> submitReview()
        NextStep.UPDATE_BRANCH -> write(PrPage.STATE, operation("update"), GhCommands.updateBranch(openedWith.url))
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
        write(PrPage.STATE, operation("close"), GhCommands.closePr(openedWith.url, comment.ifEmpty { null })) { composer.text = afterSending(composer.text, comment) }

    override fun reopen() = write(PrPage.STATE, operation("reopen"), GhCommands.reopenPr(openedWith.url))

    override fun archive(archived: Boolean) {
        val id = overview?.id ?: return
        write(PrPage.STATE, operation(if (archived) "archive" else "unarchive"), GhCommands.archivePr(openedWith.github, id, archived))
    }

    override fun lock(locked: Boolean) = write(PrPage.STATE, operation(if (locked) "lock" else "unlock"), GhCommands.lockPr(openedWith.url, locked))

    private fun grouped(count: Int): String = String.format(java.util.Locale.US, "%,d", count)

    private enum class Filter(val key: String) { ALL("all"), UNRESOLVED("unresolved"), MINE("mine") }

    internal companion object {
        const val REFRESH_MILLIS = 30_000L
        const val TIMEOUT_MILLIS = 60_000L
        private const val MOST_WAIT_MILLIS = 300_000L
        private const val WHOLE_MILLIS = 300_000L
        private const val COMMENT = "comment"
        private const val DESCRIPTION = "description"
        private const val FOLDED = "upstack.pull.request.page.folded."
        private const val REVIEW = "review"
        private const val OPENING = 90
        private val TIME = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
