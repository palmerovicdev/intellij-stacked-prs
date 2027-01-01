package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.RepositoryCommands
import com.upstack.stack.FieldKind
import com.upstack.stack.FilterValue
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueField
import com.upstack.stack.IssueLink
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueProject
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueReader
import com.upstack.stack.IssueSetup
import com.upstack.stack.IssueState
import com.upstack.stack.IssueStatus
import com.upstack.stack.IssueView
import com.upstack.stack.Named
import com.upstack.stack.PrLabel
import com.upstack.stack.Reference
import com.upstack.stack.References
import com.upstack.stack.StackService
import com.upstack.stack.Subject
import com.upstack.ui.kit.Choice
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.PickDialog
import com.upstack.ui.kit.color
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.showMenu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Choosing each property of an issue of [repo]: the same for one that is on GitHub, for one being written and for several at
 * once. What is chosen is given back; who asks writes it. [failed]: why it could not be read.
 */
internal class IssueProperties(private val project: Project, private val repo: GitHubRepo, private val failed: (String) -> Unit) {
    private val memory = IssueMemory.getInstance(project)
    private val reader: IssueReader = reader(project, repo)
    private val fresh: IssueReader = reader(project, repo, kept = false)

    /** What the repository offers, as it was known. */
    val known: IssueSetup? get() = memory.setup(repo)

    /** Reads what the repository offers, or what was read a moment ago (GhReads.readKept). null: it could not be, which was said. */
    suspend fun setup(quiet: Boolean = false): IssueSetup? {
        val read = if (quiet) ask { reader.setup() } else withBackgroundProgress(project, message("issue.setup.reading")) { ask { reader.setup() } }
        return when (read) {
            is IssueRead.Success -> read.value.also { memory.keep(repo, it) }
            is IssueRead.Failure -> { if (!quiet) failed(read.message); known }
        }
    }

    private suspend fun <T> ask(read: suspend () -> IssueRead<T>): IssueRead<T> =
        try { read() } catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }

    /**
     * Asks which [what] (`label`, `milestone`, `assignee`), as a filter calls them. [commandOf]: what accepting runs; null for
     * nothing. null when nothing changes.
     */
    suspend fun pick(what: String, title: String, before: Set<String>, commandOf: ((Set<String>) -> List<String>)?): Set<String>? {
        val read = withBackgroundProgress(project, title) { ask { reader.choices(what) } }
        if (read is IssueRead.Failure) { failed(read.message); return null }
        memory.keepChoices(repo, what, (read as IssueRead.Success).value)
        val agents = if (what == "assignee") setup(quiet = true)?.agents.orEmpty().map { FilterValue(it, message("page.role.bot")) } else emptyList()
        val all = read.value + agents
        return show(title, all.map { Choice(it.value, it.color, it.about) }, before, single = what == "milestone", commandOf)
    }

    /** Asks which of [all]. null when nothing changes. */
    suspend fun among(title: String, all: List<Choice>, before: Set<String> = emptySet(), commandOf: (Set<String>) -> List<String>): Set<String>? =
        show(title, all, before, single = false, commandOf)

    /** The open projects an issue can be in. null: they could not be read, which was said with what fixes it. */
    suspend fun projects(): List<IssueProject>? = when (val read = withBackgroundProgress(project, message("issue.projects.reading")) { ask { reader.one(RepositoryCommands.projects(repo), IssueProject::all) } }) {
        is IssueRead.Success -> read.value
        is IssueRead.Failure -> { failed(if (IssueProject.needsScope(read.message)) message("issue.projects.scope") else read.message); null }
    }

    /** The label [name] with its colour, if it was read. */
    fun label(name: String): PrLabel = PrLabel(name, memory.choices(repo, "label")?.firstOrNull { it.value == name }?.color.orEmpty())

    private suspend fun show(title: String, all: List<Choice>, before: Set<String>, single: Boolean, commandOf: ((Set<String>) -> List<String>)?,
        find: (suspend (String) -> List<Choice>)? = null): Set<String>? = PickDialog.ask(project, title, all, before, single, commandOf, find)

    /**
     * Asks for issues by their words, their number or their address. [except]: the addresses that cannot be. null when none was
     * chosen. [commandOf]: what accepting runs, with the address of each one.
     */
    suspend fun issues(title: String, single: Boolean, except: Set<String>, commandOf: ((List<String>) -> List<String>)?): List<IssueLink>? {
        val seen = HashMap<String, IssueLink>()
        fun choice(link: IssueLink): Choice {
            val name = (link.repository?.takeIf { !it.equals("${repo.owner}/${repo.name}", ignoreCase = true) }.orEmpty()) + "#${link.number}"
            seen[name] = link
            return Choice(name, "", "${link.title} · ${link.state.text}")
        }
        val chosen = show(title, emptyList(), emptySet(), single, commandOf?.let { command -> { names -> command(names.map { seen[it]?.url ?: it }) } }) { text ->
            val read = withContext(Dispatchers.IO) { ask { look(text) } }
            if (read is IssueRead.Failure) failed(read.message)
            (read as? IssueRead.Success)?.value.orEmpty().filter { it.url !in except }.map(::choice)
        }
        return chosen?.mapNotNull { seen[it] }?.takeIf { it.isNotEmpty() }
    }

    private suspend fun look(text: String): IssueRead<List<IssueLink>> {
        val one = References.parse(text) ?: NUMBER.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { Reference(repo, it) }
        if (one != null) {
            val named = fresh.names(listOf(one))?.get(one) as? Named.AnIssue ?: return IssueRead.Success(emptyList())
            return IssueRead.Success(listOf(IssueLink(one.number, named.title, named.url, "${one.repo.owner}/${one.repo.name}", named.state, named.id)))
        }
        return when (val read = fresh.list(IssueView.RECENT, text, FOUND)) {
            is IssueRead.Failure -> read
            is IssueRead.Success -> IssueRead.Success(read.value.all.map { IssueLink(it.number, it.title, it.url, null, it.state, it.id) })
        }
    }

    /** The statuses there are. [commandOf]: what choosing one runs. */
    fun statuses(setup: IssueSetup, now: String?, commandOf: (IssueStatus) -> List<String>, then: (IssueStatus) -> Unit): List<MenuItem> = setup.statuses.map { one ->
        MenuItem(one.name, Help(message(when (one.category) {
            IssueCategory.COMPLETED, IssueCategory.NOT_PLANNED -> "help.issue.status.closes"
            IssueCategory.DUPLICATE -> "help.issue.status.duplicate"
            else -> "help.issue.status"
        }, one.name), listOf(Help.gh(commandOf(one)))), if (one.name == now) AllIcons.Actions.Checked else DotsIcon(colorOf(one.category))) { if (one.name != now) then(one) }
    }

    /** The types there are, and none. */
    fun types(setup: IssueSetup, now: String?, commandOf: (String) -> List<String>, then: (String) -> Unit): List<MenuItem> =
        one(setup.types.map { it.name }, now, "help.issue.type", commandOf, then)

    /** [all], with the one of [now] marked, and how to take it out. What is chosen is empty for that one. */
    private fun one(all: List<String>, now: String?, help: String, commandOf: (String) -> List<String>, then: (String) -> Unit): List<MenuItem> =
        all.map { name -> MenuItem(name, Help(message(help, name), listOf(Help.gh(commandOf(name)))), mark(name == now)) { if (name != now) then(name) } } +
            listOfNotNull(if (now == null) null else MenuItem(message("issue.property.none"), Help(message("help.issue.property.none"), listOf(Help.gh(commandOf("")))), section = "") { then("") })

    private fun mark(on: Boolean): Icon? = if (on) AllIcons.Actions.Checked else null

    /**
     * Asks what [field] says. [now]: what it says. [then] gets what GitHub is given, the ids of the options or what was written,
     * and how it is shown. [commandOf]: what it runs.
     */
    suspend fun field(anchor: JComponent, field: IssueField, now: String?, commandOf: (List<String>) -> List<String>, then: (List<String>, String) -> Unit) {
        fun id(name: String) = field.options.firstOrNull { it.name == name }?.id
        when (field.kind) {
            FieldKind.ONE -> showMenu(anchor, one(field.options.map { it.name }, now, "help.issue.field.option",
                { commandOf(listOfNotNull(if (it.isEmpty()) null else id(it))) }, { then(listOfNotNull(id(it)), it) }))
            FieldKind.SEVERAL -> {
                val before = now?.split(", ").orEmpty().filter { it.isNotEmpty() }.toSet()
                show(field.name, field.options.map { Choice(it.name) }, before, false, { commandOf(it.mapNotNull(::id)) })?.let { then(it.mapNotNull(::id), it.joinToString()) }
            }
            else -> {
                val dialog = FieldDialog(project, field, now.orEmpty(), commandOf)
                dialog.show()
                if (dialog.isOK && dialog.text != now.orEmpty()) then(listOf(dialog.text).filter { it.isNotEmpty() }, dialog.text)
            }
        }
    }

    companion object {
        private const val FOUND = 30
        private val NUMBER = Regex("#?(\\d{1,9})")

        /** Reads the issues of [repo]. [kept]: an answer serves for a while, for what hardly changes. */
        fun reader(project: Project, repo: GitHubRepo, kept: Boolean = true): IssueReader {
            val directory = PrFlows.workDirFor(StackService.getInstance(project), Subject("", 1, repo))
            return IssueMemory.getInstance(project).reader(repo) { with(GhReads.getInstance(project)) { if (kept) readKept(directory, it) else read(directory, it) } }
        }

        fun colorOf(category: IssueCategory) = IssueState(category !in CLOSED, null, null, category).color
        /** The categories of an issue that is closed. */
        val CLOSED: Set<IssueCategory> = setOf(IssueCategory.COMPLETED, IssueCategory.NOT_PLANNED, IssueCategory.DUPLICATE)
    }
}

/** What a field with a text, a number or a date says; nothing takes it out. */
internal class FieldDialog(project: Project, private val field: IssueField, before: String, private val commandOf: (List<String>) -> List<String>) : DialogWrapper(project) {
    internal val input = JBTextField(before, 30)
    private val preview = CommandPreview()
    val text: String get() = input.text.trim()

    init {
        title = field.name
        setOKButtonText(message("page.pick.ok"))
        input.emptyText.text = message("issue.field.${field.kind.name.lowercase()}")
        input.accessibleContext.accessibleName = field.name
        init()
        input.onChange(::update)
        update()
    }

    private fun update() = preview.show(listOf(if (isGood) commandOf(listOf(text).filter { it.isNotEmpty() }) else commandOf(emptyList())))
    private val isGood: Boolean get() = text.isEmpty() || this.field.takes(text)

    public override fun doValidate(): ValidationInfo? = if (isGood) null else ValidationInfo(message("issue.field.${field.kind.name.lowercase()}.bad"), input)
    override fun getPreferredFocusedComponent(): JComponent = input
    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(input, BorderLayout.NORTH)
        add(hint(message("issue.field.empty")), BorderLayout.CENTER)
        add(preview, BorderLayout.SOUTH)
        preferredSize = JBUI.size(420, 110)
    }
}
