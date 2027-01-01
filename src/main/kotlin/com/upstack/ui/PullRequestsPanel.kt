package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.actions.PullRequestDataKeys
import com.upstack.actions.PrFlows
import com.upstack.actions.StackFlows
import com.upstack.gh.Environment
import com.upstack.gh.GhAnswers
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.gh.GhNotFoundException
import com.upstack.settings.UpstackSettings
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.OpenPullRequestRead
import com.upstack.stack.OpenPullRequestReader
import com.upstack.stack.PullRequestPage
import com.upstack.stack.PullRequestState
import com.upstack.stack.ReviewDecision
import com.upstack.stack.GitHubRepo
import com.upstack.stack.StackService
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.HierarchyEvent
import java.awt.event.MouseAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JViewport
import javax.swing.Scrollable
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/** Independent list state; changing repository uses the same selection as the Stack tab. */
internal class PullRequestsPanel(private val project: Project) : SimpleToolWindowPanel(true, true), UiDataProvider, Disposable {
    private val service = StackService.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val repositories = FilterChip<GitRepository>({ AllIcons.Nodes.Folder to it.root.name }, { it.root.name })
    private val model = CollectionListModel<OpenPullRequest>()
    private val list = PullRequestList(model) { service.repository()?.currentBranchName }.apply { border = JBUI.Borders.empty(0, 6) }
    private val search = SearchTextField(false)
    private var labelColors: Map<String, String> = emptyMap()
    private val statusFilter = chip<StatusFilter>(null, { false }) { it.icon }
    private val avatars = AvatarCache { repaint() }
    private val authors = chip<String>(message("prs.author.filter"), { it == message("prs.author.all") }) {
        if (it == message("prs.author.all")) AllIcons.General.User else avatars.of(it, shownGithub?.host)
    }
    private val labels = chip<LabelOption>(message("prs.label.filter"), { it.name == null }) {
        if (it.name == null) AllIcons.General.Filter else DotsIcon.forLabel(labelColors[it.name.lowercase()])
    }
    private val assignees = chip<AssigneeOption>(message("prs.assignee.filter"), { it.name == null && !it.unassigned }) {
        when {
            it.unassigned -> IconLoader.getDisabledIcon(AllIcons.General.User)
            it.name != null -> avatars.of(it.name, shownGithub?.host)
            else -> AllIcons.General.User
        }
    }
    private val sortOrder = chip<SortOrder>(message("prs.sort"), { it == SortOrder.DEFAULT }) { it.icon }
    private val reviewFilter = chip<ReviewFilter>(message("prs.review.filter"), { it == ReviewFilter.ALL }) { it.icon }
    private val status = JBLabel()
    private var allPrs: List<OpenPullRequest> = emptyList()
    private var assigneesByPr: Map<Int, List<String>> = emptyMap()
    private var filling = false
    private var fillingAuthors = false
    private var fillingLabels = false
    private var fillingAssignees = false
    private var load: Job? = null
    private var nextCursor: String? = null
    private var loadedPages = 0
    /** Why the last read failed; null while it reads and when it did not. */
    private var problem: String? = null
    private var lastRead = System.nanoTime()
    /** A pull request changed while the list was not on screen: however recent, it is read again. */
    private var outOfDate = false
    internal var periodicSecondMs = 1_000L
    internal var periodicVisible: () -> Boolean = { isShowing && ApplicationManager.getApplication().isActive }
    /** How long a list is recent: coming back to it in that time asks nothing. */
    internal var recentMs = 30_000L
    /** Not in the tests, which would see the lists of one another. */
    internal var answersOnDisk: GhAnswers? = if (ApplicationManager.getApplication().isUnitTestMode) null else GhAnswers.getInstance()
    private val loadMoreButton = JButton(message("prs.load.more"), AllIcons.General.ArrowDown).apply {
        isVisible = false
        addActionListener { loadMore() }
    }
    private var shownRoot: String? = null
    private var shownGithub: GitHubRepo? = null

    init {
        PullRequestChanges.listen(project, this) { changed() }
        repositories.addActionListener {
            if (!filling) repositories.selectedItem?.let {
                service.selectRepository(it)
                refresh()
            }
        }
        // Just the icon: no fill, no border, only as big as the icon plus a little air.
        val refresh = object : JButton(AllIcons.Actions.Refresh) {
            override fun getPreferredSize(): Dimension = Dimension(icon.iconWidth + JBUI.scale(8), icon.iconHeight + JBUI.scale(8))
            override fun getMaximumSize(): Dimension = preferredSize
            override fun paintComponent(g: java.awt.Graphics) { super.paintComponent(g); paintFocus(g) }
        }.apply {
            followFocus()
            toolTipText = message("prs.refresh")
            accessibleContext.accessibleName = message("prs.refresh")
            isOpaque = false
            isContentAreaFilled = false
            isBorderPainted = false
            isFocusPainted = false
            border = JBUI.Borders.empty()
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener { refresh() }
        }
        search.textEditor.emptyText.text = message("prs.search.placeholder")
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = filterRows()
        })
        StatusFilter.entries.forEach(statusFilter::addItem)
        kept<StatusFilter>("status")?.let { statusFilter.selectedItem = it }
        statusFilter.addActionListener { remember("status", statusFilter.selectedItem); refresh(clear = true) }
        authors.addItem(message("prs.author.all"))
        authors.addActionListener { if (!fillingAuthors) filterRows() }
        labels.addItem(LabelOption(null))
        labels.addActionListener { if (!fillingLabels) filterRows() }
        assignees.addItem(AssigneeOption())
        assignees.addItem(AssigneeOption(unassigned = true))
        assignees.addActionListener { if (!fillingAssignees) filterRows() }
        SortOrder.entries.forEach(sortOrder::addItem)
        kept<SortOrder>("sort")?.let { sortOrder.selectedItem = it }
        sortOrder.addActionListener { remember("sort", sortOrder.selectedItem); filterRows() }
        ReviewFilter.entries.forEach(reviewFilter::addItem)
        kept<ReviewFilter>("review")?.let { reviewFilter.selectedItem = it }
        reviewFilter.addActionListener { remember("review", reviewFilter.selectedItem); filterRows() }
        // The search field with Refresh beside it, as the lists of IntelliJ have their toolbar.
        val searchRow = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(6, 6, 2, 6)
            add(search, BorderLayout.CENTER)
            add(refresh, BorderLayout.EAST)
        }
        val filterRow = FilterRow().apply {
            border = JBUI.Borders.empty(0, 4)
            add(JLabel(AllIcons.General.Filter).apply { border = JBUI.Borders.empty(0, 4, 0, 6) })
            listOf(statusFilter, authors, labels, assignees, sortOrder, reviewFilter).forEach(::add)
        }
        // One row that scrolls sideways (wheel and trackpad) instead of wrapping onto several lines. A plain
        // viewport with no bars: IntelliJ's scroll pane squeezes a view to the window when it has no bar.
        val filters = object : JViewport() {
            override fun getPreferredSize(): Dimension = Dimension(0, view?.preferredSize?.height ?: 0)
        }.apply {
            isOpaque = false
            view = filterRow
            addMouseWheelListener { event ->
                val most = maxOf(0, (view?.width ?: 0) - width)
                val x = (viewPosition.x + event.preciseWheelRotation * JBUI.scale(24)).toInt().coerceIn(0, most)
                viewPosition = Point(x, 0)
            }
        }
        val controls = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            add(searchRow, BorderLayout.NORTH)
            add(filters, BorderLayout.CENTER)
        }
        val actions = ActionManager.getInstance()
        list.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val index = list.locationToIndex(Point(x, y))
                if (index < 0 || list.getCellBounds(index, index)?.contains(x, y) != true) return
                list.selectedIndex = index
                val popup = JBPopupFactory.getInstance().createActionGroupPopup(
                    null, actions.getAction("Upstack.PullRequest.Popup") as ActionGroup,
                    selectionContext(), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
                    true, "UpstackPullRequestPopup",
                )
                if (popup.listStep.values.isEmpty()) Disposer.dispose(popup) else popup.show(RelativePoint(comp, Point(x, y)))
            }
        })
        ListSpeedSearch.installOn(list) { "#${it.number} ${it.title} ${it.head} ${it.author.orEmpty()}" }
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount != 1 || !SwingUtilities.isLeftMouseButton(event)) return
                list.reviewCommentsAt(event.point)?.let { pr ->
                    list.setSelectedValue(pr, false)
                    currentTarget()?.let { PrFlows.showPage(project, it, PageTab.THREADS) }
                    event.consume()
                    return
                }
                list.stackAt(event.point)?.let { pr ->
                    list.setSelectedValue(pr, false)
                    showStack(pr, event.point)
                    event.consume()
                    return
                }
                val pr = list.checksAt(event.point) ?: return
                list.setSelectedValue(pr, false)
                currentTarget()?.let { PrFlows.showPage(project, it, PageTab.CHECKS) }
                event.consume()
            }
        })
        list.registerKeyboardAction({ list.selectedValue?.let(::open) }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                if (list.checksAt(event.point) != null || list.reviewCommentsAt(event.point) != null ||
                    list.stackAt(event.point) != null) return false
                val index = list.locationToIndex(event.point)
                if (index < 0 || list.getCellBounds(index, index)?.contains(event.point) != true) return false
                return open(list.model.getElementAt(index))
            }
        }.installOn(list)
        val content = JPanel(BorderLayout()).apply {
            add(controls, BorderLayout.NORTH)
            add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER)
            // Under everything: the repository, the count and Load more.
            add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                border = JBUI.Borders.empty(2, 2)
                add(repositories, BorderLayout.WEST)
                add(status.apply { border = JBUI.Borders.empty(0, 4) }, BorderLayout.CENTER)
                add(loadMoreButton, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        }
        setContent(content)
        addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && isShowing) {
                updateRepositories(refreshOnChange = false)
                comeBack()
            }
        }
        // A branch change (checkout from anywhere) moves the mark of the pull request that comes from it.
        project.messageBus.connect(this).subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener {
            ApplicationManager.getApplication().invokeLater({ list.repaint() }, ModalityState.any())
        })
        scope.launch { service.state.collect { updateRepositories() } }
        scope.launch { refreshPeriodically() }
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[PullRequestDataKeys.TARGET] = currentTarget()
    }

    internal fun selectionContext(): DataContext {
        val builder = SimpleDataContext.builder().setParent(DataManager.getInstance().getDataContext(list))
            .add(CommonDataKeys.PROJECT, project)
        currentTarget()?.let { builder.add(PullRequestDataKeys.TARGET, it) }
        return builder.build()
    }

    internal fun currentTarget(): PrTarget? = list.selectedValue?.let { pr ->
        PrTarget.fromPullRequest(pr)
    }

    private fun showStack(pr: OpenPullRequest, point: Point) {
        val github = GitHubRepo.fromPullRequestUrl(pr.url) ?: return
        val repository = service.repository() ?: return
        val navigator = StackNavigator(
            pr,
            onChosen = { layer ->
                model.items.firstOrNull { it.url == layer.url }?.let { list.setSelectedValue(it, true) }
                PrFlows.checkoutLayer(project, repository, layer)
            },
            commandOf = { PrFlows.checkoutLayerCommand(repository, it) },
            PullRequestMemory.getInstance(project),
        ) { args -> GhReads.getInstance(project).read(repository.root.toNioPath(), args) }
        navigator.popup(github).show(RelativePoint(list, point))
    }

    private fun filterRows() {
        val selectedUrl = list.selectedValue?.url
        val query = search.text.trim().removePrefix("#")
        val author = authors.selectedItem?.takeUnless { authors.selectedIndex == 0 }
        val label = labels.selectedItem?.name
        val assignee = assignees.selectedItem
        val review = reviewFilter.selectedItem ?: ReviewFilter.ALL
        val filtered = allPrs.filter { pr ->
            (author == null || pr.author?.equals(author, ignoreCase = true) == true) &&
                (label == null || pr.details?.hasLabel(label) == true) &&
                (review == ReviewFilter.ALL || (if (review == ReviewFilter.MINE) pr.waitsForMe else pr.details?.review == review.decision)) &&
                (assignee == null || when {
                    assignee.unassigned -> assigneesByPr[pr.number].isNullOrEmpty()
                    assignee.name != null -> assigneesByPr[pr.number].orEmpty().any { it.equals(assignee.name, ignoreCase = true) }
                    else -> true
                }) &&
                (query.isEmpty() || listOf(pr.number.toString(), pr.title, pr.head, pr.base, pr.author.orEmpty())
                    .any { it.contains(query, ignoreCase = true) })
        }
        val ordered = when (sortOrder.selectedItem) {
            SortOrder.NEWEST -> filtered.sortedWith(compareBy(nullsLast(reverseOrder<Instant>())) { createdAt(it) })
            SortOrder.OLDEST -> filtered.sortedWith(compareBy(nullsLast(naturalOrder<Instant>())) { createdAt(it) })
            else -> filtered
        }
        model.replaceAll(ordered)
        ordered.firstOrNull { it.url == selectedUrl }?.let { list.setSelectedValue(it, false) }
        val filters = query.isNotEmpty() || author != null || label != null || assignee?.name != null || assignee?.unassigned == true || review != ReviewFilter.ALL
        if (filters && allPrs.isNotEmpty()) showEmpty(message("prs.search.empty"), message("prs.filters.clear")) { clearFilters() }
        else if (problem == null) showEmpty("")
    }

    /** What the list says when it is empty, and what can be done about it. */
    private fun showEmpty(text: String, link: String? = null, run: () -> Unit = {}) {
        list.emptyText.clear()
        list.emptyText.text = text
        if (link != null) list.emptyText.appendSecondaryText(link, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { run() }
    }

    internal fun clearFilters() {
        search.text = ""
        listOf(authors, labels, assignees, reviewFilter).forEach { if (it.itemCount > 0) it.selectedIndex = 0 }
        filterRows()
    }

    /** It could not be read: says so where the rows go if there are none, with what can fix it. */
    private fun failed(text: String) {
        problem = text
        status.text = text
        status.toolTipText = Help(text).html
        val host = shownGithub
        if ("gh auth login" in text && host != null) {
            val name = Environment.loginHost(host)
            status.text = message("error.signed.out", name)
            showEmpty(message("error.signed.out", name), message("action.log.in")) { if (StackFlows.logIn(project, name)) refresh() }
        } else showEmpty(text.lineSequence().first(), message("prs.again")) { refresh() }
    }

    /** What was chosen last time in this project: who, label and assignee are of a repository, and are not kept. */
    private fun remember(key: String, choice: Enum<*>?) = PropertiesComponent.getInstance(project).setValue(KEPT + key, choice?.name)

    private inline fun <reified T : Enum<T>> kept(key: String): T? =
        PropertiesComponent.getInstance(project).getValue(KEPT + key)?.let { name -> enumValues<T>().firstOrNull { it.name == name } }

    private fun updateAuthors(reset: Boolean = false) {
        val selected = authors.selectedItem?.takeUnless { reset || authors.selectedIndex == 0 }
        val names = (allPrs.mapNotNull { it.author?.takeIf(String::isNotBlank) } + listOfNotNull(selected))
            .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
        fillingAuthors = true
        try {
            authors.removeAllItems()
            authors.addItem(message("prs.author.all"))
            names.forEach(authors::addItem)
            if (selected != null) authors.selectedItem = names.first { it.equals(selected, ignoreCase = true) }
        } finally {
            fillingAuthors = false
        }
    }

    private fun updateLabels(reset: Boolean = false) {
        labelColors = allPrs.flatMap { it.details?.labels.orEmpty() }.associate { it.name.lowercase() to it.color }
        val selected = labels.selectedItem?.name?.takeUnless { reset }
        val names = (allPrs.flatMap { it.details?.labels.orEmpty() }.map { it.name } + listOfNotNull(selected))
            .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
        fillingLabels = true
        try {
            labels.removeAllItems()
            labels.addItem(LabelOption(null))
            names.forEach { labels.addItem(LabelOption(it)) }
            if (selected != null) labels.selectedItem = LabelOption(names.first { it.equals(selected, ignoreCase = true) })
        } finally {
            fillingLabels = false
        }
    }

    /** The row of chips keeps the width its chips need, however narrow the window: the scroll pane moves it sideways. */
    private class FilterRow : JPanel(HorizontalLayout(JBUI.scale(2))), Scrollable {
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(24)
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = visibleRect.width
        override fun getScrollableTracksViewportWidth(): Boolean = false
        override fun getScrollableTracksViewportHeight(): Boolean = true
    }

    private data class LabelOption(val name: String?) {
        override fun toString(): String = name ?: message("prs.label.all")
    }

    private fun updateAssignees(reset: Boolean = false) {
        val selected = assignees.selectedItem?.takeUnless { reset } ?: AssigneeOption()
        val names = (assigneesByPr.values.flatten() + listOfNotNull(selected.name))
            .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
        fillingAssignees = true
        try {
            assignees.removeAllItems()
            assignees.addItem(AssigneeOption())
            assignees.addItem(AssigneeOption(unassigned = true))
            names.forEach { assignees.addItem(AssigneeOption(name = it)) }
            assignees.selectedItem = if (selected.name == null) selected
                else AssigneeOption(name = names.first { it.equals(selected.name, ignoreCase = true) })
        } finally {
            fillingAssignees = false
        }
    }

    private data class AssigneeOption(val name: String? = null, val unassigned: Boolean = false) {
        override fun toString(): String = when {
            unassigned -> message("prs.assignee.none")
            name != null -> name
            else -> message("prs.assignee.all")
        }
    }

    private enum class SortOrder(private val textKey: String, val icon: Icon) {
        DEFAULT("prs.sort.default", AllIcons.ObjectBrowser.Sorted),
        NEWEST("prs.sort.newest", AllIcons.General.ArrowDown),
        OLDEST("prs.sort.oldest", AllIcons.General.ArrowUp);
        override fun toString(): String = message(textKey)
    }

    private enum class ReviewFilter(private val textKey: String, val decision: ReviewDecision?, val icon: Icon) {
        ALL("prs.review.all", null, AllIcons.General.Filter),
        /** They asked who is signed in, and they have not answered yet. */
        MINE("prs.review.mine", null, AllIcons.General.User),
        APPROVED("prs.review.approved", ReviewDecision.APPROVED, DotsIcon(StackColors.READY)),
        CHANGES_REQUESTED("prs.review.changes", ReviewDecision.CHANGES_REQUESTED, DotsIcon(StackColors.CLOSED)),
        REVIEW_REQUIRED("prs.review.required", ReviewDecision.REVIEW_REQUIRED, DotsIcon(StackColors.DRAFT));
        override fun toString(): String = message(textKey)
    }

    /** Which pull requests GitHub is asked for; changing it reloads the list. */
    private enum class StatusFilter(
        private val textKey: String, val states: Set<PullRequestState>, val icon: Icon, val countKey: String, val emptyKey: String,
    ) {
        OPEN("status.open", setOf(PullRequestState.OPEN), DotsIcon(StackColors.READY), "prs.count", "prs.empty"),
        CLOSED("status.closed", setOf(PullRequestState.CLOSED), DotsIcon(StackColors.CLOSED), "prs.count.closed", "prs.empty.closed"),
        MERGED("status.merged", setOf(PullRequestState.MERGED), DotsIcon(StackColors.MERGED), "prs.count.merged", "prs.empty.merged"),
        ALL(
            "prs.status.all", PullRequestState.entries.toSet(),
            DotsIcon(listOf(StackColors.READY, StackColors.MERGED, StackColors.CLOSED)), "prs.count.all", "prs.empty.all",
        );
        override fun toString(): String = message(textKey)
    }

    private fun createdAt(pr: OpenPullRequest): Instant? = try {
        pr.createdAt?.let(Instant::parse)
    } catch (_: DateTimeParseException) {
        null
    }

    private fun updateRepositories(refreshOnChange: Boolean = true) {
        val all = service.repositories()
        val selected = service.repository()
        filling = true
        try {
            repositories.removeAllItems()
            all.forEach(repositories::addItem)
            repositories.selectedItem = selected
        } finally {
            filling = false
        }
        val root = selected?.root?.path
        val github = selected?.let(service::githubOf)
        if (refreshOnChange && isShowing && (root != shownRoot || github != shownGithub)) refresh()
    }

    internal fun refresh(clear: Boolean = false) {
        load?.cancel(null)
        val repository = service.repository()
        val root = repository?.root?.path
        val github = repository?.let(service::githubOf)
        if (clear || root != shownRoot || github != shownGithub || github == null || github.isSshAlias) {
            allPrs = emptyList()
            assigneesByPr = emptyMap()
            nextCursor = null
            loadedPages = 0
            model.removeAll()
            updateAuthors(reset = true)
            updateLabels(reset = true)
            updateAssignees(reset = true)
            // The first list keeps the one chosen the last time.
            if (clear || shownRoot != null) reviewFilter.selectedIndex = 0
        }
        shownRoot = root
        shownGithub = github
        updateLoadMore()
        if (repository == null) {
            status.text = message("prs.no.repository")
            return
        }
        if (github == null) {
            status.text = message("prs.no.remote")
            return
        }
        if (github.isSshAlias) {
            status.text = message("prs.ssh.alias")
            return
        }
        fetch(repository, github, after = null)
    }

    private fun open(pr: OpenPullRequest): Boolean {
        PullRequestEditors.show(project, pr, PrTarget.fromPullRequest(pr) ?: return false)
        return true
    }

    /** A pull request was changed from here. */
    private fun changed() {
        if (isShowing) refresh() else outOfDate = true
    }

    /** The tab is shown again: a list that is recent stays as it was, and an old one is read with every page it had. */
    internal fun comeBack() {
        val repository = service.repository()
        val github = repository?.let(service::githubOf)
        if (repository == null || github == null || loadedPages == 0 || repository.root.path != shownRoot || github != shownGithub) return refresh()
        if (!outOfDate && (load?.isActive == true || System.nanoTime() - lastRead < TimeUnit.MILLISECONDS.toNanos(recentMs))) return
        load?.cancel(null)
        fetch(repository, github, after = null, pages = loadedPages)
    }

    /** The next page of the same list, appended to the rows already shown. */
    private fun loadMore() {
        val after = nextCursor ?: return
        val repository = service.repository() ?: return
        val github = service.githubOf(repository) ?: return
        if (repository.root.path != shownRoot || github != shownGithub) return refresh()
        load?.cancel(null)
        fetch(repository, github, after)
    }

    private suspend fun refreshPeriodically() {
        while (true) {
            delay(periodicSecondMs)
            val seconds = UpstackSettings.getInstance().refreshIntervalSeconds
            if (seconds <= 0 || !periodicVisible() || loadedPages == 0 || load?.isActive == true || service.running.value != null) continue
            if (System.nanoTime() - lastRead < TimeUnit.MILLISECONDS.toNanos(seconds * periodicSecondMs)) continue
            val repository = service.repository() ?: continue
            val github = service.githubOf(repository) ?: continue
            if (repository.root.path != shownRoot || github != shownGithub || github.isSshAlias) continue
            fetch(repository, github, after = null, pages = loadedPages)
        }
    }

    private fun fetch(repository: GitRepository, github: GitHubRepo, after: String?, pages: Int = 1) {
        outOfDate = false
        problem = null
        status.text = message("prs.loading")
        status.toolTipText = null
        loadMoreButton.isEnabled = false
        lastRead = System.nanoTime()
        val filter = statusFilter.selectedItem ?: StatusFilter.OPEN
        val pageSize = UpstackSettings.getInstance().pullRequestsPageSize
        load = scope.launch {
            val page = PullRequestPage(after, pageSize)
            if (after == null && allPrs.isEmpty()) showKept(github, filter, page)
            val answers = mutableListOf<GhResult>()
            val (result, pagesRead) = try {
                withContext(Dispatchers.IO) {
                    var cursor = after
                    var count = 0
                    val seenCursors = mutableSetOf<String>()
                    val prs = mutableListOf<OpenPullRequest>()
                    val assignees = mutableMapOf<Int, List<String>>()
                    var failure: OpenPullRequestRead.Failure? = null
                    do {
                        val page = OpenPullRequestReader.read(github, filter.states, PullRequestPage(cursor, pageSize)) { args ->
                            GhReads.getInstance(project).read(repository.root.toNioPath(), args)
                                .also { if (after == null && count == 0) answers += it }
                        }
                        if (page is OpenPullRequestRead.Failure) { failure = page; break }
                        page as OpenPullRequestRead.Success
                        val known = prs.mapTo(HashSet()) { it.number }
                        prs += page.pullRequests.filter { it.number !in known }
                        assignees.putAll(page.assignees)
                        count++
                        cursor = page.nextCursor
                        if (cursor != null && !seenCursors.add(cursor)) {
                            failure = OpenPullRequestRead.Failure("Repeated pull request page cursor", invalid = true)
                            break
                        }
                    } while (cursor != null && count < pages)
                    if (after == null && count > 0) answersOnDisk?.keep(answers)
                    (failure ?: OpenPullRequestRead.Success(prs, assignees, cursor)) to count
                }
            } catch (_: GhNotFoundException) {
                failed(message("state.gh.missing"))
                updateLoadMore()
                lastRead = System.nanoTime()
                return@launch
            }
            lastRead = System.nanoTime()
            if (result is OpenPullRequestRead.Failure) {
                failed(if (result.invalid) message("prs.invalid") else message("prs.failed", result.message))
                updateLoadMore()
                return@launch
            }
            val success = result as OpenPullRequestRead.Success
            if (after == null) {
                allPrs = success.pullRequests
                assigneesByPr = success.assignees
                loadedPages = pagesRead
            } else {
                // A PR opened meanwhile shifts the pages: skip what is already listed.
                val known = allPrs.mapTo(HashSet()) { it.number }
                allPrs = allPrs + success.pullRequests.filter { it.number !in known }
                assigneesByPr = assigneesByPr + success.assignees
                loadedPages += pagesRead
            }
            nextCursor = success.nextCursor
            updateAuthors()
            updateLabels()
            updateAssignees()
            filterRows()
            updateLoadMore()
            status.text = when {
                allPrs.isEmpty() -> message(filter.emptyKey)
                nextCursor != null -> message("prs.count.partial", allPrs.size)
                else -> message(filter.countKey, allPrs.size)
            }
        }
    }

    /** What the first page said the last time, while it is read again: the first list of a project takes seconds. */
    private suspend fun showKept(github: GitHubRepo, filter: StatusFilter, page: PullRequestPage) {
        val disk = answersOnDisk ?: return
        val last = withContext(Dispatchers.IO) {
            OpenPullRequestReader.read(github, filter.states, page) { args -> disk.last(args) ?: GhResult(args, -1, "", "") }
        } as? OpenPullRequestRead.Success ?: return
        if (last.pullRequests.isEmpty()) return
        allPrs = last.pullRequests
        assigneesByPr = last.assignees
        updateAuthors()
        updateLabels()
        updateAssignees()
        filterRows()
        status.text = message("prs.loading.kept")
    }

    private fun updateLoadMore() {
        loadMoreButton.isVisible = nextCursor != null
        loadMoreButton.isEnabled = true
    }

    override fun dispose() = scope.cancel()

    private companion object {
        const val KEPT = "upstack.prs."
    }
}
