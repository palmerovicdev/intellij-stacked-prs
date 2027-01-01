package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Disposer
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColorPanel
import com.intellij.ui.ColorUtil
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTextField
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.RepositoryCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueRead
import com.upstack.stack.Managed
import com.upstack.stack.ManagedLabel
import com.upstack.stack.ManagedMilestone
import com.upstack.stack.Subject
import com.upstack.stack.WriteOutcome
import com.upstack.ui.kit.BannerSlot
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.column
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.event.MouseEvent
import java.time.DateTimeException
import java.time.LocalDate
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel

/** The labels or the milestones of [repo]: making, changing and deleting them, with how much each one is used. [see]: looks for the issues of one. */
internal abstract class ManageDialog<T>(protected val project: Project, protected val repo: GitHubRepo, kind: String, private val see: (T) -> Unit) : DialogWrapper(project) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())
    protected val model = CollectionListModel<T>()
    internal val list = JBList(model)
    private val banner = BannerSlot()
    private val buttons = WrapRow()
    private var canChange = false
    private var busy = false
    internal val all: List<T> get() = model.items
    internal val problem: String? get() = banner.text

    init {
        title = message("manage.$kind", repo.cliName)
        isModal = false
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.emptyText.text = message("manage.reading")
        list.cellRenderer = ListCellRenderer<T> { list, one, _, selected, _ ->
            val (name, about) = show(one)
            JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
                background = RenderingUtil.getBackground(list, selected)
                border = JBUI.Borders.empty(4, 6)
                add(name, BorderLayout.WEST)
                add(hint(about).apply { if (selected) foreground = RenderingUtil.getForeground(list, true) }, BorderLayout.CENTER)
                add(hint(used(one)).apply { if (selected) foreground = RenderingUtil.getForeground(list, true) }, BorderLayout.EAST)
            }
        }
        list.addListSelectionListener { showButtons() }
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean = list.selectedValue?.takeIf { canChange }?.let { edit(it); true } == true
        }.installOn(list)
        init()
        Disposer.register(disposable) { scope.cancel(null) }
        showButtons()
        read()
    }

    protected abstract val reads: List<String>
    protected abstract fun parse(text: String): Managed<T>?
    /** How it is shown, and what it says of itself. */
    protected abstract fun show(one: T): Pair<JComponent, String>
    /** How much it is used. */
    protected abstract fun used(one: T): String
    protected abstract fun nameOf(one: T): String
    /** Asks for what one says. [before]: the one that changes; null: a new one. null: nothing was written. */
    protected abstract fun ask(before: T?): List<String>?
    protected abstract fun saving(before: T?): List<String>
    protected abstract fun deleting(one: T): List<String>
    /** What is lost with it. */
    protected abstract fun lost(one: T): String
    /** What else can be done with it: its text, its help and its command. */
    protected open fun more(one: T): List<Triple<String, String, List<String>>> = emptyList()

    private fun read() {
        scope.launch {
            val read = try { IssueProperties.reader(project, repo, kept = false).one(reads, ::parse) } catch (_: GhNotFoundException) { IssueRead.Failure(message("state.gh.missing")) }
            when (read) {
                is IssueRead.Failure -> { list.emptyText.text = message("manage.unread"); banner.show(read.message, EditorNotificationPanel.Status.Error) }
                is IssueRead.Success -> {
                    val selected = list.selectedValue?.let(::nameOf)
                    canChange = read.value.canChange
                    if (read.value.isCut) banner.show(message("manage.cut", read.value.all.size))
                    list.emptyText.text = message("manage.none")
                    model.replaceAll(read.value.all)
                    list.selectedIndex = model.items.indexOfFirst { nameOf(it) == selected }.coerceAtLeast(if (model.isEmpty) -1 else 0)
                }
            }
            showButtons()
        }
    }

    private fun showButtons() {
        buttons.removeAll()
        val one = list.selectedValue
        fun button(text: String, icon: Icon?, help: String, args: List<String>?, free: Boolean = canChange, run: () -> Unit) {
            val off = when { free -> null; args != null && !canChange -> message("issue.not.allowed"); else -> message("manage.choose") }
            buttons.add(JButton(text, icon).apply { isEnabled = off == null && !busy; showHelp(Help(help, listOfNotNull(args?.let(Help::gh)), off)); addActionListener { run() } })
        }
        button(message("manage.new"), AllIcons.General.Add, message("help.manage.new"), saving(null)) { edit(null) }
        button(message("manage.change"), AllIcons.Actions.Edit, message("help.manage.change"), one?.let(::saving).orEmpty(), canChange && one != null) { one?.let(::edit) }
        if (one != null) for ((text, help, args) in more(one)) button(text, null, help, args) { write(args) }
        button(message("manage.delete"), AllIcons.General.Delete, message("help.manage.delete"), one?.let(::deleting).orEmpty(), canChange && one != null) { one?.let(::delete) }
        button(message("manage.see"), AllIcons.Actions.Search, message("help.manage.see"), null, one != null) { one?.let { see(it); close(OK_EXIT_CODE) } }
        buttons.revalidate()
        buttons.repaint()
    }

    internal fun edit(before: T?) { ask(before)?.let(::write) }

    internal fun delete(one: T) {
        if (MessageDialogBuilder.okCancel(message("manage.delete.title", nameOf(one)), lost(one)).yesText(message("manage.delete.ok")).ask(list)) write(deleting(one))
    }

    private fun write(args: List<String>) {
        busy = true
        banner.clear()
        showButtons()
        PrFlows.writeOnGitHub(project, Subject("", 1, repo), title, args, changes = false, waits = true) { outcome ->
            com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
                busy = false
                if (isDisposed) return@invokeLater
                if (outcome is WriteOutcome.Refused) banner.show(outcome.error, EditorNotificationPanel.Status.Error)
                showButtons()
                if (outcome == WriteOutcome.Done) read()
            }, ModalityState.any())
        }
    }

    override fun createActions() = arrayOf(okAction.apply { putValue(javax.swing.Action.NAME, message("manage.close")) })
    override fun getPreferredFocusedComponent(): JComponent = list
    override fun getDimensionServiceKey(): String = "upstack.manage"
    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(banner, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(list), BorderLayout.CENTER)
        add(buttons, BorderLayout.SOUTH)
        preferredSize = JBUI.size(640, 420)
    }
}

internal class LabelsDialog(project: Project, repo: GitHubRepo, see: (ManagedLabel) -> Unit) : ManageDialog<ManagedLabel>(project, repo, "labels", see) {
    override val reads: List<String> get() = RepositoryCommands.labels(repo)
    override fun parse(text: String) = ManagedLabel.all(text)
    override fun show(one: ManagedLabel): Pair<JComponent, String> = Chip.label(one.name, one.color) to one.about
    override fun used(one: ManagedLabel): String = message("manage.label.used", one.issues, one.pulls)
    override fun nameOf(one: ManagedLabel): String = one.name
    override fun saving(before: ManagedLabel?) = RepositoryCommands.saveLabel(repo, before?.name, before ?: ManagedLabel("NAME", "COLOR", "DESCRIPTION"))
    override fun deleting(one: ManagedLabel) = RepositoryCommands.deleteLabel(repo, one.name)
    override fun lost(one: ManagedLabel): String = message("manage.label.lost", one.allIssues, one.pulls)
    override fun ask(before: ManagedLabel?): List<String>? = LabelDialog(project, repo, before, all.map { it.name }).let { it.show(); if (it.isOK) it.args else null }
}

internal class MilestonesDialog(project: Project, repo: GitHubRepo, see: (ManagedMilestone) -> Unit) : ManageDialog<ManagedMilestone>(project, repo, "milestones", see) {
    override val reads: List<String> get() = RepositoryCommands.milestones(repo)
    override fun parse(text: String) = ManagedMilestone.all(text)
    override fun show(one: ManagedMilestone): Pair<JComponent, String> = textLabel(one.title, DotsIcon(if (one.isOpen) StackColors.READY else StackColors.MERGED)) to
        listOfNotNull(if (one.isOpen) null else message("manage.milestone.closed"), one.due.takeIf { it.isNotEmpty() }?.let { message("manage.milestone.due", it) }, one.about.takeIf { it.isNotBlank() }).joinToString(" · ")
    override fun used(one: ManagedMilestone): String = one.done?.let { message("manage.milestone.done", it, one.closed, one.open + one.closed) } ?: message("manage.milestone.empty")
    override fun nameOf(one: ManagedMilestone): String = one.title
    override fun saving(before: ManagedMilestone?) = RepositoryCommands.saveMilestone(repo, before?.number, before ?: ManagedMilestone(0, "TITLE", "DESCRIPTION", ""))
    override fun deleting(one: ManagedMilestone) = RepositoryCommands.deleteMilestone(repo, one.number)
    override fun lost(one: ManagedMilestone): String = message("manage.milestone.lost", one.open + one.closed)
    override fun more(one: ManagedMilestone) = (if (one.isOpen) "close" else "reopen").let { key ->
        listOf(Triple(message("manage.milestone.$key"), message("help.manage.milestone.$key"), RepositoryCommands.openMilestone(repo, one.number, !one.isOpen)))
    }
    override fun ask(before: ManagedMilestone?): List<String>? = MilestoneDialog(project, repo, before, all.map { it.title }).let { it.show(); if (it.isOK) it.args else null }
}

/** What a label or a milestone says. [taken]: the names there are. */
internal abstract class PropertyDialog(project: Project, private val before: String?, private val taken: List<String>) : DialogWrapper(project) {
    internal val name = JBTextField(before.orEmpty(), 36).apply { emptyText.text = message("manage.name"); accessibleContext.accessibleName = message("manage.name") }
    internal val about = JBTextField(36).apply { emptyText.text = message("manage.about"); accessibleContext.accessibleName = message("manage.about") }
    private val preview = CommandPreview()
    abstract val args: List<String>

    /** The last thing of each one: what it shows is already there. */
    protected fun start(vararg fields: JBTextField) {
        setOKButtonText(message(if (before == null) "manage.create" else "manage.save"))
        (fields.toList() + name + about).forEach { it.onChange(::update) }
        init()
        update()
    }

    protected open fun update() = preview.show(listOf(args))
    /** What is wrong with the rest. */
    protected open fun wrong(): ValidationInfo? = null
    public override fun doValidate(): ValidationInfo? = when {
        name.text.isBlank() -> ValidationInfo(message("manage.name.empty"), name)
        taken.any { it != before && it.equals(name.text.trim(), ignoreCase = true) } -> ValidationInfo(message("manage.name.taken", name.text.trim()), name)
        else -> wrong()
    }
    override fun getPreferredFocusedComponent(): JComponent = name
    protected fun lay(vararg parts: JComponent): JComponent = column(*parts, about, preview, gap = 10)
}

internal class LabelDialog(project: Project, private val repo: GitHubRepo, private val before: ManagedLabel?, taken: List<String>) : PropertyDialog(project, before?.name, taken) {
    internal val color = JBTextField(before?.color ?: "1d76db", 8).apply { accessibleContext.accessibleName = message("manage.label.color") }
    private val picker = ColorPanel().apply { showHelp(Help(message("help.manage.label.color"))); addActionListener { selectedColor?.let { color.text = ColorUtil.toHex(it) } } }
    private val seen = JPanel(BorderLayout()).apply { isOpaque = false }
    override val args: List<String> get() = RepositoryCommands.saveLabel(repo, before?.name, ManagedLabel(name.text.trim().ifEmpty { "NAME" }, ManagedLabel.color(color.text) ?: "COLOR", about.text.trim()))

    init {
        title = before?.let { message("manage.label.title", it.name) } ?: message("manage.label.new")
        about.text = before?.about.orEmpty()
        start(color)
    }

    override fun update() {
        super.update()
        val good = ManagedLabel.color(color.text)
        if (good != null) picker.selectedColor = ColorUtil.fromHex(good)
        seen.removeAll()
        if (good != null) seen.add(row(Chip.label(name.text.ifBlank { message("manage.name") }, good)), BorderLayout.CENTER)
        seen.revalidate()
        seen.repaint()
    }

    override fun wrong(): ValidationInfo? = if (ManagedLabel.color(color.text) == null) ValidationInfo(message("manage.label.color.wrong"), color) else null
    override fun createCenterPanel(): JComponent = lay(name, row(textLabel(message("manage.label.color")), color, picker, seen))
}

internal class MilestoneDialog(project: Project, private val repo: GitHubRepo, private val before: ManagedMilestone?, taken: List<String>) : PropertyDialog(project, before?.title, taken) {
    internal val due = JBTextField(before?.due.orEmpty(), 12).apply { emptyText.text = message("issue.field.date"); accessibleContext.accessibleName = message("manage.milestone.date") }
    override val args: List<String> get() = RepositoryCommands.saveMilestone(repo, before?.number, ManagedMilestone(0, name.text.trim().ifEmpty { "TITLE" }, about.text.trim(), due.text.trim()))

    init {
        title = before?.let { message("manage.milestone.title", it.title) } ?: message("manage.milestone.new")
        about.text = before?.about.orEmpty()
        start(due)
    }

    override fun wrong(): ValidationInfo? = due.text.trim().let { text ->
        if (text.isEmpty() || try { LocalDate.parse(text); true } catch (_: DateTimeException) { false }) null else ValidationInfo(message("issue.field.date.bad"), due)
    }
    override fun createCenterPanel(): JComponent = lay(name, row(textLabel(message("manage.milestone.date")), due))
}
