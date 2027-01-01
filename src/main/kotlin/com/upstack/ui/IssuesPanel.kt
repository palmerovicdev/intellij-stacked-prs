package com.upstack.ui

import javax.swing.ListSelectionModel
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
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
import com.upstack.actions.IssueFlows
import com.upstack.actions.IssueNewsWatcher
import com.upstack.actions.StackFlows
import com.upstack.actions.Subject
import com.upstack.gh.Environment
import com.upstack.gh.GhAnswers
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.settings.UpstackSettings
import com.upstack.stack.Completion
import com.upstack.stack.FilterValue
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueGroup
import com.upstack.stack.IssueList
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueReader
import com.upstack.stack.IssueRow
import com.upstack.stack.IssueSearch
import com.upstack.stack.IssueView
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.References
import com.upstack.stack.SavedView
import com.upstack.stack.StackService
import git4idea.repo.GitRepository
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.HierarchyEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Path
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The issues of the repository the window shows. GitHub searches them, so a view or a word finds all of them and not
 * only the ones that were read. Nothing is asked until the tab is opened.
 */
internal class IssuesPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable, IssueFiltersHost {
    /** What the list is of: another one starts over. */
    private data class Asked(val root: String, val github: GitHubRepo, val view: IssueView, val text: String)

    private val service = StackService.getInstance(project)
    private val memory = IssueMemory.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private val model = CollectionListModel<IssueRow>()
    private val cards = IssueCards(model).apply { border = JBUI.Borders.empty(0, 6) }
    private val input = SearchTextField(false)
    private val repositories = FilterChip<GitRepository>({ AllIcons.Nodes.Folder to it.root.name }, { it.root.name })
    private val status = textLabel("")
    private val marks = JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(4, 12); isVisible = false }
    private val more = JButton(message("prs.load.more"), AllIcons.General.ArrowDown).apply {
        isVisible = false
        addActionListener { loadMore() }
    }

    private val newIssue: JButton = iconButton(AllIcons.General.Add, message("issue.new")) { startNew() }.apply { showHelp(NewIssue.help()) }

    private var asked: Asked? = null
    private var shown: IssueList? = null
    private var load: Job? = null
    private var typing: Job? = null
    private var asking: Job? = null
    /** The filter whose values are being read, and the ones that could not be: not again with each letter. */
    private var askingFor: String? = null
    private val refused = HashSet<Pair<GitHubRepo, String>>()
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

    override val text: String get() = input.text
    override var view: IssueView = IssueView.of(kept(VIEW)) ?: IssueView.OPEN
        private set
    override var group: IssueGroup = IssueGroup.of(kept(GROUP))
        private set
    override val groups: List<IssueGroup> get() = IssueGroup.all(shown?.all.orEmpty())
    override val hasStatuses: Boolean get() = github()?.let { memory.hasStatuses(it.host) } != false
    override val search: String get() = github()?.let { IssueView.search(it, view, text.trim()) }.orEmpty()
    override var saved: List<SavedView> = emptyList()
        private set
    internal val filters = IssueFilters(this)
    internal val suggestions = SearchSuggestions(input, ::complete)
    internal val headings: List<String> get() = cards.headings.values.toList()

    init {
        // A pull request that changes may close one, but only GitHub knows which.
        PullRequestChanges.listen(project, this) { if (isShowing && "/issues/" in it) read() else outOfDate = true }
        repositories.addActionListener { if (!filling) repositories.selectedItem?.let { service.selectRepository(it); read() } }
        input.textEditor.emptyText.text = message("issues.search")
        input.textEditor.toolTipText = Help(message("help.issues.search")).html
        input.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                typing?.cancel(null)
                filters.show()
                suggestions.changed()
                // A number is where to go, not what to look for, until Enter says so; and a filter still has no value.
                if (NUMBER.matches(text.trim()) || IssueSearch.isHalf(text)) return
                typing = scope.launch { delay(typingMs); read() }
            }
        })
        input.addKeyboardListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (!suggestions.key(e) && e.keyCode == KeyEvent.VK_ENTER) { e.consume(); suggestions.hide(); enter() }
            }
        })
        val searchRow = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(6, 6, 2, 6)
            add(input, BorderLayout.CENTER)
            add(row(newIssue, iconButton(AllIcons.Actions.Refresh, message("prs.refresh")) { refused.clear(); read() }, gap = 2), BorderLayout.EAST)
        }
        cards.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        cards.addListSelectionListener { showMarks() }
        cards.registerKeyboardAction({ cards.selectedValue?.let(::open) }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean = cardAt(event.point)?.let(::open) != null
        }.installOn(cards)
        cards.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val issue = cardAt(Point(x, y)) ?: return
                // Over one of the marked ones, it is for all of them.
                if (marked.size > 1 && issue in marked) return showMenu(cards, several(cards), Point(x, y))
                cards.setSelectedValue(issue, false)
                showMenu(cards, menu(issue), Point(x, y))
            }
        })
        setContent(JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout(0, JBUI.scale(4))).apply {
                add(searchRow, BorderLayout.NORTH)
                add(filters.bar, BorderLayout.CENTER)
            }, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                add(marks, BorderLayout.NORTH)
                add(ScrollPaneFactory.createScrollPane(cards, true), BorderLayout.CENTER)
            }, BorderLayout.CENTER)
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
        IssueNewsWatcher.getInstance(project).start()
    }

    override fun dispose() = scope.cancel()

    private fun kept(key: String): String? = PropertiesComponent.getInstance(project).getValue(key)
    private fun github(): GitHubRepo? = service.repository()?.let(service::githubOf)?.takeUnless { it.isSshAlias }

    // ---------------------------------------------------------------- what is looked for

    override fun look(text: String, view: IssueView, group: IssueGroup) {
        val regroup = text.trim() == this.text.trim() && view == this.view
        this.view = view
        this.group = group
        PropertiesComponent.getInstance(project).apply { setValue(VIEW, view.name); setValue(GROUP, group.name) }
        if (this.text != text) input.text = text
        filters.show()
        // The groups are made with what is loaded: nothing is asked.
        if (regroup) shown?.let { list -> asked?.let { show(it, list) } } else read()
    }

    override fun write(text: String) {
        input.text = text
        input.textEditor.requestFocusInWindow()
        input.textEditor.caretPosition = text.length
    }

    override fun values(name: String, then: (List<FilterValue>) -> Unit) {
        val repo = github() ?: return
        val known = memory.choices(repo, name)
        if (known != null) then(offered(name, known))
        asking?.cancel(null)
        askingFor = null
        asking = scope.launch {
            when (val read = choices(repo, name)) {
                is IssueRead.Success -> if (known == null) then(offered(name, read.value))
                is IssueRead.Failure -> say(read.message)
            }
        }
    }

    private suspend fun choices(repo: GitHubRepo, name: String): IssueRead<List<FilterValue>> {
        val read = try { IssueProperties.reader(project, repo).choices(name) }
            catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }
        if (read is IssueRead.Success) memory.keepChoices(repo, name, read.value)
        return read
    }

    /** The ones of the repository, with who is looking and whoever wrote the ones in sight. */
    private fun offered(name: String, known: List<FilterValue>): List<FilterValue> = if (name !in IssueSearch.PEOPLE) known else
        (listOf(FilterValue("@me", message("issues.filter.me"))) + known + (if (name == "author") shown?.all.orEmpty().mapNotNull { it.author } else emptyList()).map { FilterValue(it) }).distinctBy { it.value.lowercase() }

    private fun complete(text: String, all: Boolean): List<Completion> = IssueSearch.completions(text, all, ::known).map { one ->
        if (one.shown.endsWith(":") && one.about.isEmpty()) one.copy(about = message(if (one.shown.startsWith(IssueSearch.FIELD)) "issues.filter.about.field" else "issues.filter.about.${one.shown.dropLast(1)}"))
        else one
    }

    /** What is known of a filter to complete it. The first time it is asked for, and the list shows it once it is read. */
    private fun known(name: String): List<FilterValue> {
        val repo = github() ?: return emptyList()
        if (name in IssueSearch.DATES) return IssueSearch.dates(LocalDate.now()).map { it.copy(about = message("issues.date.${it.about}")) }
        if (name in IssueSearch.ISSUES) return issuesFor(repo)
        val isOfRepository = name in IssueSearch.PEOPLE || name in OF_REPOSITORY || name.startsWith(IssueSearch.FIELD)
        if (!isOfRepository) return emptyList()
        memory.choices(repo, name)?.let { return offered(name, it) }
        if (repo to name !in refused && (askingFor != name || asking?.isActive != true)) {
            asking?.cancel(null)
            askingFor = name
            asking = scope.launch {
                when (val read = choices(repo, name)) {
                    is IssueRead.Success -> if (read.value.isNotEmpty()) suggestions.update()
                    is IssueRead.Failure -> { refused += repo to name; say(read.message) }
                }
            }
        }
        return offered(name, emptyList())
    }

    /** The ones in the list, and the number that is being written. */
    private fun issuesFor(repo: GitHubRepo): List<FilterValue> {
        val own = "${repo.owner}/${repo.name}#"
        val written = text.substringAfterLast(':').removePrefix("#").takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val listed = shown?.all.orEmpty().map { FilterValue("$own${it.number}", it.title) }
        return if (written == null || listed.any { it.value == own + written }) listed else listOf(FilterValue(own + written)) + listed
    }

    // ---------------------------------------------------------------- the views with a name

    private fun savedKey(): String? = github()?.let { "upstack.issues.saved.${it.host}/${it.owner}/${it.name}" }

    private fun readSaved() {
        saved = SavedView.read(savedKey()?.let(::kept))
        filters.show()
    }

    private fun keepSaved(all: List<SavedView>) {
        PropertiesComponent.getInstance(project).setValue(savedKey() ?: return, SavedView.write(all))
        readSaved()
    }

    override fun save() {
        val name = Messages.showInputDialog(project, message("issues.view.save.name"), message("issues.view.save.title"), null, "", object : InputValidator {
            override fun checkInput(input: String?): Boolean = !input.isNullOrBlank()
            override fun canClose(input: String?): Boolean = checkInput(input)
        })
        if (!name.isNullOrBlank()) saveAs(name.trim())
    }

    /** With a name that there was, it takes its place. */
    internal fun saveAs(name: String) = keepSaved(saved.filter { it.name != name } + SavedView(name, view, text.trim(), group))

    override fun forget(view: SavedView) = keepSaved(saved - view)
    override fun copySearch() = copy(search)
    override fun manage(labels: Boolean) {
        val repo = github() ?: return
        fun see(filter: String, name: String) = look(IssueSearch.word(filter, name))
        if (labels) LabelsDialog(project, repo) { see("label", it.name) }.show() else MilestonesDialog(project, repo) { see("milestone", it.title) }.show()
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
        readSaved()
    }

    // ---------------------------------------------------------------- what is done with one

    private fun cardAt(point: Point): IssueRow? {
        val index = cards.locationToIndex(point)
        return if (index >= 0 && cards.getCellBounds(index, index)?.contains(point) == true) model.getElementAt(index) else null
    }

    private fun open(issue: IssueRow) {
        IssueEditors.show(project, subject(issue) ?: return)
    }

    // ---------------------------------------------------------------- several at once

    /** The ones that are selected. */
    private val marked: List<IssueRow> get() = cards.selectedValuesList

    /** What is said over the list while several are selected, and what can be done with them. */
    private fun showMarks() {
        val many = marked.size
        marks.isVisible = many > 1
        if (many < 2) return
        marks.removeAll()
        marks.add(row(textLabel(message("issues.marked", many)),
            iconLink(AllIcons.General.ArrowDown, message("issues.marked.change"), Help(message("help.issues.marked.change"))) { showMenu(it, several(it)) }.apply { text = message("issues.marked.change") },
            textLink(message("issues.marked.all"), Help(message("help.issues.marked.all"))) { cards.setSelectionInterval(0, model.size - 1) },
            textLink(message("issues.marked.none"), Help(message("help.issues.marked.none"))) { cards.clearSelection() }), BorderLayout.CENTER)
        marks.revalidate()
        marks.repaint()
    }

    internal fun several(anchor: JComponent): List<MenuItem> = github()?.let { repo -> SeveralIssues(project, repo, marked, scope, ::keepMarked).menu(anchor) }.orEmpty()

    /** Only the ones that GitHub refused stay selected. */
    private fun keepMarked(left: Set<String>) {
        cards.selectedIndices = model.items.withIndex().filter { it.value.url in left }.map { it.index }.toIntArray()
    }

    private val flows = IssueFlows(project)
    private fun subject(issue: IssueRow): Subject? = References.parse(issue.url)?.let { Subject(issue.url, issue.number, it.repo) }

    private fun startNew() { github()?.let { NewIssue.start(project, it, newIssue) } }

    private fun menu(issue: IssueRow): List<MenuItem> = listOfNotNull(
        MenuItem(message("issues.menu.open"), Help(message("help.issues.open")), AllIcons.Actions.Edit) { open(issue) },
        if (!issue.state.open) null else MenuItem(message("issue.start"), flows.startHelp(issue.url), AllIcons.General.Add) { subject(issue)?.let { flows.startWork(it, issue) } },
        MenuItem(message("page.open.github"), Help(message("help.page.open", issue.url)), AllIcons.Ide.External_link_arrow) { BrowserUtil.browse(issue.url) },
        MenuItem(message("page.menu.link"), Help(message("help.page.menu.link", issue.url)), AllIcons.Actions.Copy) { copy(issue.url) },
        MenuItem(message("issues.menu.copy"), Help(message("help.issues.menu.copy")), AllIcons.Actions.Copy) { copy("#${issue.number} ${issue.title}") },
    )

    private fun copy(text: String) = CopyPasteManager.getInstance().setContents(StringSelection(text))

    /** Enter in the search: `#12` goes there, and words are looked for without waiting. */
    internal fun enter() {
        typing?.cancel(null)
        if (IssueSearch.isHalf(text)) return suggestions.showAll()
        val number = NUMBER.matchEntire(text.trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val github = service.repository()?.let(service::githubOf)
        // It may be the number of a pull request: that one opens too.
        if (number != null && github != null) GitHubLinks.open(project, with(github) { "https://$host/$owner/$name/issues/$number" }) else read()
    }

    // ---------------------------------------------------------------- reading

    private fun wanted(): Asked? {
        val repository = service.repository() ?: return null
        val github = service.githubOf(repository)?.takeUnless { it.isSshAlias } ?: return null
        return Asked(repository.root.path, github, view, text.trim().takeUnless(NUMBER::matches).orEmpty())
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
            // With other words, what has them stays in sight until GitHub answers.
            val stays = if (now != null && asked?.copy(text = "") == now.copy(text = "") && IssueSearch.narrows(asked?.text.orEmpty(), now.text)) model.items.filter { IssueSearch.keeps(now.text, it.number, it.title) } else emptyList()
            asked = now
            shown = null
            cards.headings = emptyMap()
            model.replaceAll(stays)
            more.isVisible = false
        }
        outOfDate = false
        if (now == null) {
            val repository = service.repository()
            return say(message(if (repository == null) "prs.no.repository" else if (service.githubOf(repository) == null) "prs.no.remote" else "prs.ssh.alias"))
        }
        val unknown = IssueSearch.unknown(now.text)
        if (unknown.isNotEmpty()) {
            // GitHub would take it for a word, and say that there is none.
            model.removeAll()
            val text = message("issues.unknown", unknown.joinToString { "$it:" })
            say(text)
            return showEmpty(text, message("issues.unknown.quote")) { look(IssueSearch.quoted(now.text)) }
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
        val selected = marked.mapTo(HashSet()) { it.url }
        // As on GitHub, the pinned ones are over the rest.
        val all = if (now.view == IssueView.OPEN && now.text.isEmpty()) list.all.sortedByDescending { it.pinned } else list.all
        val groups = if (group == IssueGroup.OFF) listOf("" to all) else group.group(all)
        val rows = groups.flatMap { it.second }
        val headings = if (group == IssueGroup.OFF) emptyMap() else groups.associate { (name, some) -> some.first().id to "$name  ${some.size}" }
        val regrouped = headings != cards.headings
        cards.headings = headings
        if (rows != model.items || regrouped) {
            model.replaceAll(rows)
            keepMarked(selected)
        }
        filters.count(list.open, list.closed)
        filters.show()
        more.isVisible = list.next != null
        status.text = if (rows.size < list.found) message("issues.count.partial", rows.size, list.found) else message("issues.count", list.found)
        when {
            now.view.needsStatuses && !memory.hasStatuses(now.github.host) -> showEmpty(message("issues.no.statuses"), IssueFilters.nameOf(IssueView.OPEN)) { look(text, IssueView.OPEN) }
            now.text.isNotEmpty() -> showEmpty(message("issues.empty.search"), message("issues.clear")) { look("") }
            else -> showEmpty(message("issues.empty"), message("issue.new")) { startNew() }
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
        const val GROUP = "upstack.issues.group"
        val OF_REPOSITORY = setOf("label", "milestone", "type", "status", "project", "team")
        val NUMBER = Regex("#?(\\d{1,9})")
    }
}
