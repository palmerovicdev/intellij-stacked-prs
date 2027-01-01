package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.StackFlows
import com.upstack.actions.Subject
import com.upstack.gh.Environment
import com.upstack.gh.GhAnswers
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueList
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueReader
import com.upstack.stack.IssueRow
import com.upstack.stack.IssueView
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.References
import com.upstack.stack.StackService
import git4idea.repo.GitRepository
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
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.HierarchyEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent

/**
 * The issues of the repository the window shows. GitHub searches them, so a view or a word finds all of them and not
 * only the ones that were read. Nothing is asked until the tab is opened.
 */
internal class IssuesPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    /** What the list is of: another one starts over. */
    private data class Asked(val root: String, val github: GitHubRepo, val view: IssueView, val text: String)

    private val service = StackService.getInstance(project)
    private val memory = IssueMemory.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val model = CollectionListModel<IssueRow>()
    private val cards = IssueCards(model).apply { border = JBUI.Borders.empty(0, 6) }
    private val search = SearchTextField(false)
    private val repositories = FilterChip<GitRepository>({ AllIcons.Nodes.Folder to it.root.name }, { it.root.name })
    private val views = FilterChip<IssueView>({ AllIcons.General.Filter to nameOf(it) }, ::nameOf)
    private val open = ChoiceButton(message("issues.open"), true)
    private val closed = ChoiceButton(message("issues.closed"))
    private val choices = ButtonGroup()
    private val status = textLabel("")
    private val more = JButton(message("prs.load.more"), AllIcons.General.ArrowDown).apply {
        isVisible = false
        addActionListener { loadMore() }
    }

    private var asked: Asked? = null
    private var shown: IssueList? = null
    private var load: Job? = null
    private var typing: Job? = null
    private var filling = false
    private var outOfDate = false
    private var lastRead = 0L
    internal var typingMs = 500L
    internal var recentMs = 30_000L
    internal var periodicVisible: () -> Boolean = { isShowing && ApplicationManager.getApplication().isActive }
    /** Not in the tests, which would see the lists of one another. */
    internal var answersOnDisk: GhAnswers? = if (ApplicationManager.getApplication().isUnitTestMode) null else GhAnswers.getInstance()
    internal val statusText: String get() = status.text
    internal val shownIssues: List<Int> get() = model.items.map { it.number }

    internal var view: IssueView
        get() = views.selectedItem ?: IssueView.OPEN
        set(value) { views.selectedItem = value }

    init {
        // A pull request that changes may close one, but only GitHub knows which.
        PullRequestChanges.listen(project, this) { if (isShowing && "/issues/" in it) read() else outOfDate = true }
        repositories.addActionListener { if (!filling) repositories.selectedItem?.let { service.selectRepository(it); read() } }
        IssueView.entries.forEach(views::addItem)
        PropertiesComponent.getInstance(project).getValue(VIEW)?.let { name -> IssueView.entries.firstOrNull { it.name == name } }?.let { view = it }
        views.addActionListener {
            PropertiesComponent.getInstance(project).setValue(VIEW, view.name)
            markChoice()
            read()
        }
        choices.add(open)
        choices.add(closed)
        open.addActionListener { view = IssueView.OPEN }
        closed.addActionListener { view = IssueView.CLOSED }
        open.showHelp(Help(message("help.issues.open.all")))
        closed.showHelp(Help(message("help.issues.closed.all")))
        markChoice()
        search.textEditor.emptyText.text = message("issues.search")
        search.textEditor.toolTipText = Help(message("help.issues.search")).html
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                typing?.cancel(null)
                // A number is where to go, not what to look for, until Enter says so.
                if (NUMBER.matches(search.text.trim())) return
                typing = scope.launch { delay(typingMs); read() }
            }
        })
        search.addKeyboardListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) { if (e.keyCode == KeyEvent.VK_ENTER) { e.consume(); enter() } }
        })
        val searchRow = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(6, 6, 2, 6)
            add(search, BorderLayout.CENTER)
            add(iconButton(AllIcons.Actions.Refresh, message("prs.refresh")) { read() }, BorderLayout.EAST)
        }
        cards.registerKeyboardAction({ cards.selectedValue?.let(::open) }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean = cardAt(event.point)?.let(::open) != null
        }.installOn(cards)
        cards.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val issue = cardAt(Point(x, y)) ?: return
                cards.setSelectedValue(issue, false)
                showMenu(cards, menu(issue), Point(x, y))
            }
        })
        setContent(JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout(0, JBUI.scale(4))).apply {
                add(searchRow, BorderLayout.NORTH)
                add(filterBar(open, closed, views), BorderLayout.CENTER)
            }, BorderLayout.NORTH)
            add(ScrollPaneFactory.createScrollPane(cards, true), BorderLayout.CENTER)
            add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                border = JBUI.Borders.empty(2, 2)
                add(repositories, BorderLayout.WEST)
                add(status.apply { border = JBUI.Borders.empty(0, 4) }, BorderLayout.CENTER)
                add(more, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        })
        addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && isShowing) { updateRepositories(); comeBack() }
        }
        scope.launch { service.state.collect { updateRepositories(); if (isShowing && asked != wanted()) read() } }
        scope.launch { refreshPeriodically() }
    }

    override fun dispose() = scope.cancel()

    private fun nameOf(view: IssueView): String = message("issues.view.${view.name.lowercase()}")

    /** *Open* and *Closed* are also two of the views. */
    private fun markChoice() {
        when (view) {
            IssueView.OPEN -> open.isSelected = true
            IssueView.CLOSED -> closed.isSelected = true
            else -> choices.clearSelection()
        }
    }

    private fun updateRepositories() {
        filling = true
        try {
            repositories.removeAllItems()
            service.repositories().forEach(repositories::addItem)
            repositories.selectedItem = service.repository()
        } finally {
            filling = false
        }
    }

    // ---------------------------------------------------------------- what is done with one

    private fun cardAt(point: Point): IssueRow? {
        val index = cards.locationToIndex(point)
        return if (index >= 0 && cards.getCellBounds(index, index)?.contains(point) == true) model.getElementAt(index) else null
    }

    private fun open(issue: IssueRow) {
        IssueEditors.show(project, Subject(issue.url, issue.number, References.parse(issue.url)?.repo ?: return))
    }

    private fun menu(issue: IssueRow): List<MenuItem> = listOf(
        MenuItem(message("issues.menu.open"), Help(message("help.issues.open")), AllIcons.Actions.Edit) { open(issue) },
        MenuItem(message("page.open.github"), Help(message("help.page.open", issue.url)), AllIcons.Ide.External_link_arrow) { BrowserUtil.browse(issue.url) },
        MenuItem(message("page.menu.link"), Help(message("help.page.menu.link", issue.url)), AllIcons.Actions.Copy) { copy(issue.url) },
        MenuItem(message("issues.menu.copy"), Help(message("help.issues.menu.copy")), AllIcons.Actions.Copy) { copy("#${issue.number} ${issue.title}") },
    )

    private fun copy(text: String) = CopyPasteManager.getInstance().setContents(StringSelection(text))

    /** Enter in the search: `#12` goes there, and words are looked for without waiting. */
    internal fun enter() {
        typing?.cancel(null)
        val number = NUMBER.matchEntire(search.text.trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val github = service.repository()?.let(service::githubOf)
        // It may be the number of a pull request: that one opens too.
        if (number != null && github != null) GitHubLinks.open(project, with(github) { "https://$host/$owner/$name/issues/$number" }) else read()
    }

    // ---------------------------------------------------------------- reading

    private fun wanted(): Asked? {
        val repository = service.repository() ?: return null
        val github = service.githubOf(repository)?.takeUnless { it.isSshAlias } ?: return null
        return Asked(repository.root.path, github, view, search.text.trim().takeUnless(NUMBER::matches).orEmpty())
    }

    /** The tab is shown again: a list that is recent stays as it was. */
    private fun comeBack() {
        if (!outOfDate && asked != null && asked == wanted() && (load?.isActive == true || System.nanoTime() - lastRead < TimeUnit.MILLISECONDS.toNanos(recentMs))) return
        read()
    }

    private suspend fun refreshPeriodically() {
        while (true) {
            delay(1_000L)
            val seconds = UpstackSettings.getInstance().refreshIntervalSeconds
            if (seconds <= 0 || shown == null || load?.isActive == true || service.running.value != null || !periodicVisible()) continue
            if (System.nanoTime() - lastRead >= TimeUnit.SECONDS.toNanos(seconds.toLong()) && asked == wanted()) read()
        }
    }

    /** Reads the list again, with as many pages as it had; another view or other words start over. */
    internal fun read() {
        typing?.cancel(null)
        load?.cancel(null)
        val now = wanted()
        if (now != asked) {
            asked = now
            shown = null
            model.removeAll()
            more.isVisible = false
        }
        outOfDate = false
        if (now == null) {
            val repository = service.repository()
            return say(message(if (repository == null) "prs.no.repository" else if (service.githubOf(repository) == null) "prs.no.remote" else "prs.ssh.alias"))
        }
        fetch(now) { reader, size -> reader.list(now.view, now.text, size, shown?.pages ?: 1) }
    }

    private fun loadMore() {
        val now = asked ?: return
        val before = shown ?: return
        load?.cancel(null)
        fetch(now) { reader, size -> reader.list(now.view, now.text, size, before = before) }
    }

    private fun fetch(now: Asked, ask: suspend (IssueReader, Int) -> IssueRead<IssueList>) {
        status.text = message("issues.loading")
        status.toolTipText = null
        more.isEnabled = false
        lastRead = System.nanoTime()
        val size = UpstackSettings.getInstance().pullRequestsPageSize
        load = scope.launch {
            val answers = mutableListOf<GhResult>()
            val reader = memory.reader(now.github) { args -> GhReads.getInstance(project).read(Path.of(now.root), args).also { answers += it } }
            if (shown == null) showKept(reader, now, size)
            val read = try {
                withContext(Dispatchers.IO) { ask(reader, size).also { if (shown == null && it is IssueRead.Success) answersOnDisk?.keep(answers) } }
            } catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }
            lastRead = System.nanoTime()
            more.isEnabled = true
            when (read) {
                is IssueRead.Success -> { shown = read.value; show(now, read.value) }
                is IssueRead.Failure -> failed(now, read.message)
            }
        }
    }

    /** What the first page said the last time, while it is read again. */
    private suspend fun showKept(reader: IssueReader, now: Asked, size: Int) {
        val disk = answersOnDisk ?: return
        val last = withContext(Dispatchers.IO) { disk.last(reader.pageArgs(now.view, now.text, null, size))?.stdout?.let(IssueList::parse) } ?: return
        show(now, last)
        status.text = message("prs.loading.kept")
        more.isVisible = false
    }

    private fun show(now: Asked, list: IssueList) {
        val selected = cards.selectedValue?.url
        // As on GitHub, the pinned ones are over the rest.
        val rows = if (now.view == IssueView.OPEN && now.text.isEmpty()) list.all.sortedByDescending { it.pinned } else list.all
        if (rows != model.items) {
            model.replaceAll(rows)
            rows.firstOrNull { it.url == selected }?.let { cards.setSelectedValue(it, false) }
        }
        open.text = message("issues.open") + list.open?.let { " $it" }.orEmpty()
        closed.text = message("issues.closed") + list.closed?.let { " $it" }.orEmpty()
        more.isVisible = list.next != null
        status.text = if (rows.size < list.found) message("issues.count.partial", rows.size, list.found) else message("issues.count", list.found)
        when {
            now.view.needsStatuses && !memory.hasStatuses(now.github.host) -> showEmpty(message("issues.no.statuses"), nameOf(IssueView.OPEN)) { view = IssueView.OPEN }
            now.text.isNotEmpty() -> showEmpty(message("issues.empty.search"), message("issues.clear")) { search.text = ""; read() }
            else -> showEmpty(message("issues.empty"))
        }
    }

    private fun failed(now: Asked, text: String) {
        say(text)
        if ("gh auth login" !in text) return showEmpty(text.lineSequence().first(), message("prs.again")) { read() }
        val name = Environment.loginHost(now.github)
        say(message("error.signed.out", name))
        showEmpty(message("error.signed.out", name), message("action.log.in")) { if (StackFlows.logIn(project, name)) read() }
    }

    private fun say(text: String) {
        status.text = text.lineSequence().first()
        status.toolTipText = Help(text).html
    }

    /** What the list says when it is empty, and what can be done about it. */
    private fun showEmpty(text: String, link: String? = null, run: () -> Unit = {}) {
        cards.emptyText.clear()
        cards.emptyText.text = text
        if (link != null) cards.emptyText.appendSecondaryText(link, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { run() }
    }

    private companion object {
        const val VIEW = "upstack.issues.view"
        val NUMBER = Regex("#?(\\d{1,9})")
    }
}
