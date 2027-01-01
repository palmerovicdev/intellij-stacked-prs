package com.upstack.ui.kit

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.upstack.UpstackBundle.message
import com.upstack.actions.StackFlows
import com.upstack.gh.Environment
import com.upstack.gh.GhAnswers
import com.upstack.gh.GhNotFoundException
import com.upstack.settings.UpstackConfigurable
import com.upstack.settings.UpstackSettings
import com.upstack.stack.GitHubRepo
import com.upstack.stack.StackService
import git4idea.repo.GitRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.event.HierarchyEvent
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * What the lists of pull requests and of issues share. They are of the repository that the window shows, which is chosen
 * under them. One that is recent is not read again when its tab comes back, one in sight is read every so often, and one
 * with nothing to list says why where the rows go, with what can be done about it.
 *
 * [reading]: what it says while it is read.
 */
internal abstract class RepositoryListPanel<T : Any>(protected val project: Project, private val reading: String) :
    SimpleToolWindowPanel(true, true), Disposable {

    /** The repository of the window and where it is on GitHub: with another one the list starts over. */
    protected data class Where(val root: Path?, val github: GitHubRepo?)

    /** Where a list can be read from. */
    protected class Place(val root: Path, val github: GitHubRepo)

    protected val service = StackService.getInstance(project)
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    protected abstract val list: PaintedList<T>
    protected val status: JBLabel = textLabel("").apply { border = JBUI.Borders.empty(0, 4) }
    protected val more = JButton(message("prs.load.more"), AllIcons.General.ArrowDown).apply {
        isVisible = false
        addActionListener { loadMore() }
    }
    private val refresh = iconButton(AllIcons.Actions.Refresh, message("prs.refresh")) { onRefresh() }
    private val repositories = FilterChip<GitRepository>({ AllIcons.Nodes.Folder to it.root.name }, { it.root.name })
    private var filling = false

    protected var shownOf: Where? = null
        private set
    private var load: Job? = null
    private var lastRead = 0L
    /** Why there is nothing to read, or the last read failed; null while it reads and when it did not. */
    protected var problem: String? = null
        private set
    /** Something changed while the list was not on screen: however recent, it is read again. */
    protected var outOfDate = false

    internal var periodicSecondMs = 1_000L
    internal var periodicVisible: () -> Boolean = { isShowing && ApplicationManager.getApplication().isActive }
    /** How long a list is recent: coming back to it in that time asks nothing. */
    internal var recentMs = 30_000L
    /** Not in the tests, which would see the lists of one another. */
    internal var answersOnDisk: GhAnswers? = if (ApplicationManager.getApplication().isUnitTestMode) null else GhAnswers.getInstance()
    internal val statusText: String get() = status.text

    /** There is a list, even if it has nothing: it is what is read every so often. */
    protected abstract val hasList: Boolean

    /** Reads it again, with as many pages as it had; of another repository it starts over. */
    internal abstract fun refresh()

    protected abstract fun loadMore()

    /** What is asked to GitHub for the first page, for the help of Refresh. */
    protected abstract fun command(place: Place): List<String>

    /** It is of the repository, and of what was asked for, that are chosen now. */
    protected open fun isCurrent(): Boolean = shownOf == where()

    /** The repositories, or the one that is chosen, may be others. */
    protected open fun onRepositories() = Unit

    protected open fun onRefresh() = refresh()

    // ---------------------------------------------------------------- how it is made

    /** The search with its buttons and Refresh beside it, as the lists of IntelliJ have their toolbar; [filters] under it, and [body]. */
    protected fun build(search: SearchTextField, filters: JComponent, body: JComponent, vararg buttons: JComponent) {
        refresh.showHelp(Help(message("help.prs.refresh")))
        setContent(JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout(0, JBUI.scale(4))).apply {
                add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                    border = JBUI.Borders.empty(6, 6, 2, 6)
                    add(search, BorderLayout.CENTER)
                    add(row(*buttons, refresh, gap = 2), BorderLayout.EAST)
                }, BorderLayout.NORTH)
                add(filters, BorderLayout.CENTER)
            }, BorderLayout.NORTH)
            add(body, BorderLayout.CENTER)
            // Under everything: the repository, the count and Load more.
            add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                border = JBUI.Borders.empty(2, 2)
                add(repositories, BorderLayout.WEST)
                add(status, BorderLayout.CENTER)
                add(more, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        })
    }

    /** At the end of the constructor of each list: from here on it follows the window. */
    protected fun start() {
        repositories.addActionListener {
            if (!filling) repositories.selectedItem?.let { service.selectRepository(it); refresh() }
        }
        addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && isShowing) { showRepositories(); comeBack() }
        }
        scope.launch { service.state.collect { showRepositories(); if (isShowing && !isCurrent()) refresh() } }
        scope.launch { refreshPeriodically() }
    }

    private fun showRepositories() {
        val all = service.repositories()
        filling = true
        try {
            repositories.removeAllItems()
            all.forEach(repositories::addItem)
            repositories.selectedItem = service.repository()
        } finally {
            filling = false
        }
        // With one there is nothing to choose, as in the Stack tab.
        repositories.isVisible = all.size > 1
        onRepositories()
    }

    override fun dispose() = scope.cancel()

    // ---------------------------------------------------------------- when it is read

    protected fun where(): Where {
        val repository = service.repository()
        return Where(repository?.root?.toNioPath(), repository?.let(service::githubOf))
    }

    /** From now on it is of the repository that is chosen; true when it was of another one. */
    protected fun move(): Boolean {
        val now = where()
        return (now != shownOf).also { shownOf = now }
    }

    /** Where it is read from; null when it cannot be read, and then it says why. */
    protected fun place(): Place? {
        val (root, github) = where()
        val why = when {
            root == null -> "prs.no.repository"
            github == null -> "prs.no.remote"
            github.isSshAlias -> "prs.ssh.alias"
            else -> return Place(root, github).also { refresh.showHelp(Help(message("help.prs.refresh"), listOf(Help.gh(command(it))))) }
        }
        problem = message(why)
        say(message(why))
        showEmpty(message(why))
        return null
    }

    /** The tab is shown again: a list that is recent stays as it was. */
    internal fun comeBack() {
        val recent = load?.isActive == true || System.nanoTime() - lastRead < TimeUnit.MILLISECONDS.toNanos(recentMs)
        if (isCurrent() && !outOfDate && problem == null && recent) return
        refresh()
    }

    /** What it lists was changed from here. */
    protected fun changed() {
        if (isShowing) refresh() else outOfDate = true
    }

    private suspend fun refreshPeriodically() {
        while (true) {
            delay(periodicSecondMs)
            val seconds = UpstackSettings.getInstance().refreshIntervalSeconds
            if (seconds <= 0 || !hasList || load?.isActive == true || service.running.value != null || !periodicVisible()) continue
            if (System.nanoTime() - lastRead >= TimeUnit.MILLISECONDS.toNanos(seconds * periodicSecondMs) && isCurrent()) refresh()
        }
    }

    protected fun stop() { load?.cancel(null) }

    /** Runs [read], which shows what it reads, instead of what was being read. */
    protected fun load(read: suspend () -> Unit) {
        stop()
        outOfDate = false
        problem = null
        status.text = reading
        status.toolTipText = null
        if (list.model.size == 0) showEmpty(reading)
        more.isEnabled = false
        lastRead = System.nanoTime()
        load = scope.launch {
            try {
                read()
            } catch (_: GhNotFoundException) {
                problem = message("state.gh.missing")
                say(message("state.gh.missing"))
                list.emptyText.showGhMissing(project)
            }
            lastRead = System.nanoTime()
            more.isEnabled = true
        }
    }

    // ---------------------------------------------------------------- what it says

    protected fun say(text: String) {
        status.text = text.lineSequence().first()
        status.toolTipText = Help(text).html
    }

    /** It could not be read: says so, where the rows go too if there are none, with what can fix it. */
    protected fun failed(text: String) {
        problem = text
        say(text)
        val github = shownOf?.github
        if ("gh auth login" !in text || github == null) return showEmpty(text.lineSequence().first(), message("action.retry")) { refresh() }
        val host = Environment.loginHost(github)
        say(message("error.signed.out", host))
        showEmpty(message("error.signed.out", host), message("action.log.in")) { if (StackFlows.logIn(project, host)) refresh() }
    }

    /** What the list says when it is empty, and what can be done about it. */
    protected fun showEmpty(text: String, link: String? = null, run: () -> Unit = {}) {
        list.emptyText.clear()
        list.emptyText.text = text
        if (link != null) list.emptyText.appendSecondaryText(link, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { run() }
    }
}

/** gh is not there: where to get it, and where to say where it is. */
internal fun StatusText.showGhMissing(project: Project) {
    clear()
    appendLine(message("state.gh.missing"))
    appendLine(message("link.install.gh"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { BrowserUtil.browse(Helps.GH_INSTALL_URL) }
    appendLine(message("link.configure.gh"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, UpstackConfigurable::class.java)
    }
}
