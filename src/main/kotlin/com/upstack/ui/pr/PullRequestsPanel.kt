package com.upstack.ui.pr

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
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
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.gh.GhCommands
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueMemory
import com.upstack.stack.Named
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.OpenPullRequestRead
import com.upstack.stack.OpenPullRequestReader
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.PullRequestDataKeys
import com.upstack.stack.PullRequestFilter
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.PullRequestPage
import com.upstack.stack.PullRequestState
import com.upstack.stack.References
import com.upstack.stack.ReviewDecision
import com.upstack.ui.issues.showIssues
import com.upstack.ui.kit.AvatarCache
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.RepositoryListPanel
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.chip
import com.upstack.ui.kit.filterBar
import com.upstack.ui.kit.indexAt
import com.upstack.ui.kit.paintedRowAt
import com.upstack.ui.page.PullRequestEditors
import com.upstack.ui.stack.StackNavigator
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/**
 * The pull requests of the repository the window shows, as many pages as were asked for. The state is asked to GitHub;
 * the rest of the filters narrow the ones that are loaded.
 */
internal class PullRequestsPanel(project: Project) : RepositoryListPanel<OpenPullRequest>(project, message("prs.loading")), UiDataProvider {
    private val model = CollectionListModel<OpenPullRequest>()
    override val list = PullRequestList(model) { service.repository()?.currentBranchName }.apply { border = JBUI.Borders.empty(0, 6) }
    private val search = SearchTextField(false)
    private var labelColors: Map<String, String> = emptyMap()
    private val statusFilter = chip<StatusFilter>(null, { false }) { it.icon }
    private val avatars = AvatarCache { repaint() }
    private val authors = chip<String>(message("prs.author.filter"), { it == message("prs.author.all") }) {
        if (it == message("prs.author.all")) AllIcons.General.User else avatars.of(it, shownOf?.github?.host)
    }
    private val labels = chip<LabelOption>(message("prs.label.filter"), { it.name == null }) {
        if (it.name == null) AllIcons.General.Filter else DotsIcon.forLabel(labelColors[it.name.lowercase()])
    }
    private val assignees = chip<AssigneeOption>(message("prs.assignee.filter"), { it.name == null && !it.unassigned }) {
        when {
            it.unassigned -> IconLoader.getDisabledIcon(AllIcons.General.User)
            it.name != null -> avatars.of(it.name, shownOf?.github?.host)
            else -> AllIcons.General.User
        }
    }
    private val sortOrder = chip<SortOrder>(message("prs.sort"), { it == SortOrder.DEFAULT }) { it.icon }
    private val reviewFilter = chip<ReviewFilter>(message("prs.review.filter"), { it == ReviewFilter.ALL }) { it.icon }
    private var allPrs: List<OpenPullRequest> = emptyList()
    private var assigneesByPr: Map<Int, List<String>> = emptyMap()
    private var filling = false
    private var fillingAuthors = false
    private var fillingLabels = false
    private var fillingAssignees = false
    private var nextCursor: String? = null
    private var loadedPages = 0
    override val hasList: Boolean get() = loadedPages > 0

    init {
        PullRequestChanges.listen(project, this) { if ("/pull/" in it) changed() }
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
        val actions = ActionManager.getInstance()
        list.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                list.selectedIndex = list.indexAt(Point(x, y)) ?: return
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
                list.issuesAt(event.point)?.let { pr ->
                    list.setSelectedValue(pr, false)
                    showIssues(project, pr.details?.issues.orEmpty(), event)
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
                val row = list.paintedRowAt(event.point)?.takeUnless { Chip.isPressed(it.under) } ?: return false
                return open(model.getElementAt(row.index))
            }
        }.installOn(list)
        build(search, filterBar(statusFilter, authors, labels, assignees, sortOrder, reviewFilter), ScrollPaneFactory.createScrollPane(list, true))
        // A branch change (checkout from anywhere) moves the mark of the pull request that comes from it.
        project.messageBus.connect(this).subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener {
            ApplicationManager.getApplication().invokeLater({ list.repaint() }, ModalityState.any())
        })
        start()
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
        val review = reviewFilter.selectedItem ?: ReviewFilter.ALL
        val filter = PullRequestFilter(
            text = search.text,
            author = authors.selectedItem?.takeUnless { authors.selectedIndex == 0 },
            label = labels.selectedItem?.name,
            assignee = assignees.selectedItem?.name,
            unassigned = assignees.selectedItem?.unassigned == true,
            review = review.decision,
            waitsForMe = review == ReviewFilter.MINE,
            order = sortOrder.selectedItem?.order ?: PullRequestFilter.Order.DEFAULT,
        )
        val rows = filter.of(allPrs, assigneesByPr)
        if (rows != model.items) model.replaceAll(rows)
        rows.firstOrNull { it.url == selectedUrl }?.let { list.setSelectedValue(it, false) }
        if (filter.narrows && allPrs.isNotEmpty()) showEmpty(message("prs.search.empty"), message("prs.filters.clear")) { clearFilters() }
        else if (problem == null) showEmpty(message(if (hasList) shownStatus.emptyKey else "prs.loading"))
    }

    private val shownStatus: StatusFilter get() = statusFilter.selectedItem ?: StatusFilter.OPEN

    internal fun clearFilters() {
        search.text = ""
        listOf(authors, labels, assignees, reviewFilter).forEach { if (it.itemCount > 0) it.selectedIndex = 0 }
        filterRows()
    }

    /** What was chosen last time in this project: who, label and assignee are of a repository, and are not kept. */
    private fun remember(key: String, choice: Enum<*>?) = PropertiesComponent.getInstance(project).setValue(KEPT + key, choice?.name)

    private inline fun <reified T : Enum<T>> kept(key: String): T? =
        PropertiesComponent.getInstance(project).getValue(KEPT + key)?.let { name -> enumValues<T>().firstOrNull { it.name == name } }

    /** What the filters offer: what the loaded ones have. */
    private fun updateFilters(reset: Boolean = false) {
        updateAuthors(reset)
        updateLabels(reset)
        updateAssignees(reset)
    }

    private fun updateAuthors(reset: Boolean) {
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

    private fun updateLabels(reset: Boolean) {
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

    private data class LabelOption(val name: String?) {
        override fun toString(): String = name ?: message("prs.label.all")
    }

    private fun updateAssignees(reset: Boolean) {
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

    private enum class SortOrder(private val textKey: String, val order: PullRequestFilter.Order, val icon: Icon) {
        DEFAULT("prs.sort.default", PullRequestFilter.Order.DEFAULT, AllIcons.ObjectBrowser.Sorted),
        NEWEST("prs.sort.newest", PullRequestFilter.Order.NEWEST, AllIcons.General.ArrowDown),
        OLDEST("prs.sort.oldest", PullRequestFilter.Order.OLDEST, AllIcons.General.ArrowUp);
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

    override fun command(place: Place): List<String> =
        GhCommands.pullRequestsPage(place.github, shownStatus.states, null, UpstackSettings.getInstance().pullRequestsPageSize)

    override fun refresh() = refresh(clear = false)

    private fun refresh(clear: Boolean) {
        stop()
        val first = shownOf?.root == null
        if (move() || clear) {
            allPrs = emptyList()
            assigneesByPr = emptyMap()
            nextCursor = null
            loadedPages = 0
            model.removeAll()
            updateFilters(reset = true)
            // The first list keeps the one chosen the last time.
            if (clear || !first) reviewFilter.selectedIndex = 0
        }
        more.isVisible = nextCursor != null
        // As many pages as it had: what Load more brought does not go away.
        place()?.let { fetch(it, after = null, pages = loadedPages.coerceAtLeast(1)) }
    }

    private fun open(pr: OpenPullRequest): Boolean {
        PullRequestEditors.show(project, pr, PrTarget.fromPullRequest(pr) ?: return false)
        return true
    }

    /** The next page of the same list, appended to the rows already shown. */
    override fun loadMore() {
        val after = nextCursor ?: return
        if (!isCurrent()) return refresh()
        place()?.let { fetch(it, after, pages = 1) }
    }

    private fun fetch(place: Place, after: String?, pages: Int) = load {
        val filter = shownStatus
        val size = UpstackSettings.getInstance().pullRequestsPageSize
        if (after == null && allPrs.isEmpty()) showKept(place.github, filter, size)
        val answers = mutableListOf<GhResult>()
        val (read, count) = withContext(Dispatchers.IO) {
            OpenPullRequestReader.pages(place.github, filter.states, after, size, pages) { page, args ->
                GhReads.getInstance(project).read(place.root, args).also { if (after == null && page == 0) answers += it }
            }.also { if (after == null && it.count > 0) answersOnDisk?.keep(answers) }
        }
        when (read) {
            is OpenPullRequestRead.Failure -> failed(if (read.invalid) message("prs.invalid") else message("prs.failed", read.message))
            is OpenPullRequestRead.Success -> {
                // One that is opened meanwhile moves the pages: what is already listed is skipped.
                val before = if (after == null) emptyList() else allPrs
                val known = before.mapTo(HashSet()) { it.number }
                allPrs = before + read.pullRequests.filter { it.number !in known }
                assigneesByPr = if (after == null) read.assignees else assigneesByPr + read.assignees
                loadedPages = if (after == null) count else loadedPages + count
                nextCursor = read.nextCursor
                // What they are called and how they are is also what a text that names them says.
                IssueMemory.getInstance(project).keep(read.pullRequests.mapNotNull { one -> References.parse(one.url)?.let { it to Named.APullRequest(one.title, one.url, one.state, one.draft) } }.toMap())
                updateFilters()
                filterRows()
                more.isVisible = nextCursor != null
                status.text = when {
                    allPrs.isEmpty() -> message(filter.emptyKey)
                    nextCursor != null -> message("prs.count.partial", allPrs.size)
                    else -> message(filter.countKey, allPrs.size)
                }
            }
        }
    }

    /** What the first page said the last time, while it is read again: the first list of a project takes seconds. */
    private suspend fun showKept(github: GitHubRepo, filter: StatusFilter, size: Int) {
        val disk = answersOnDisk ?: return
        val last = withContext(Dispatchers.IO) {
            OpenPullRequestReader.read(github, filter.states, PullRequestPage(size = size)) { args -> disk.last(args) ?: GhResult(args, -1, "", "") }
        } as? OpenPullRequestRead.Success ?: return
        if (last.pullRequests.isEmpty()) return
        allPrs = last.pullRequests
        assigneesByPr = last.assignees
        updateFilters()
        filterRows()
        status.text = message("prs.loading.kept")
    }

    private companion object {
        const val KEPT = "upstack.prs."
    }
}
