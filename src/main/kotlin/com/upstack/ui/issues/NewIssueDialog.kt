package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.gh.IssueCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueForm
import com.upstack.stack.IssueMemory
import com.upstack.stack.IssueSetup
import com.upstack.stack.IssueState
import com.upstack.stack.Named
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.Reference
import com.upstack.stack.References
import com.upstack.stack.Subject
import com.upstack.stack.WriteOutcome
import com.upstack.ui.kit.BannerSlot
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.column
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLink
import com.upstack.ui.page.GitHubLinks
import com.upstack.ui.page.MarkdownComposer
import com.upstack.ui.page.PageConversation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Window
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke

/** Starts an issue: with a template, where there are some, and with what was being written the last time. */
internal object NewIssue {
    /** [anchor]: where the templates are offered; null: in the middle. */
    fun start(project: Project, repo: GitHubRepo, anchor: JComponent? = null) {
        if (NewIssueDialog.toFront(project, repo)) return
        IssueMemory.getInstance(project).scope.launch {
            val properties = IssueProperties(project, repo) { Notifier.error(project, message("issue.new"), Notifier.html(it)) }
            val setup = properties.setup() ?: return@launch
            withContext(Dispatchers.EDT) {
                if (!setup.canCreate) return@withContext Notifier.warning(project, message("issue.new"), message("issue.new.off", repo.cliName))
                val kept = IssueDrafts.of(project, repo)
                if (kept != null || !setup.hasStarts) return@withContext open(project, repo, kept ?: IssueDraft())
                val items = starts(project, repo, setup)
                if (anchor != null && anchor.isShowing) showMenu(anchor, items) else showMenu(project, message("issue.new.start"), items)
            }
        }
    }

    fun help(): Help = Help(message("help.issue.new"), listOf("gh issue create --title TITLE --body BODY"))

    fun open(project: Project, repo: GitHubRepo, draft: IssueDraft, keeps: Boolean = true, created: ((Reference, String) -> Unit)? = null) =
        NewIssueDialog(project, repo, draft, keeps, created).show()

    /** What the form asks for becomes the text of the issue. */
    private fun fill(project: Project, repo: GitHubRepo, form: IssueForm) {
        val dialog = IssueFormDialog(project, repo, form)
        dialog.show()
        if (dialog.isOK) open(project, repo, dialog.draft)
    }

    internal fun starts(project: Project, repo: GitHubRepo, setup: IssueSetup): List<MenuItem> {
        val help = Help(message("help.issue.new.template"), listOf(Help.gh(IssueCommands.create(repo, IssueDraft("TITLE", "BODY")))))
        val web = "https://${repo.host}/${repo.owner}/${repo.name}/issues/new/choose"
        return setup.templates.map { one -> MenuItem(one.name, Help(listOf(one.about, help.text).filter { it.isNotEmpty() }.joinToString(" "), help.commands), AllIcons.FileTypes.Text) { open(project, repo, IssueDraft.from(one)) } } +
            setup.forms.map { one -> MenuItem(one.name, Help(listOf(one.about, message("help.issue.new.form")).filter { it.isNotEmpty() }.joinToString(" "), help.commands), AllIcons.Nodes.DataTables) { fill(project, repo, one) } } +
            listOfNotNull(
                if (setup.blank) MenuItem(message("issue.new.blank"), Help(message("help.issue.new.blank"), help.commands), AllIcons.General.Add) { open(project, repo, IssueDraft()) } else null,
            ) + setup.contacts.mapIndexed { at, one ->
                MenuItem(one.name, Help(listOf(one.about, message("help.page.open", one.url)).filter { it.isNotEmpty() }.joinToString(" ")), AllIcons.Ide.External_link_arrow,
                    section = if (at == 0) message("issue.new.elsewhere") else null) { BrowserUtil.browse(one.url) }
            } + MenuItem(message("issue.new.web"), Help(message("help.page.open", web)), AllIcons.Ide.External_link_arrow, section = if (setup.contacts.isEmpty()) "" else null) { BrowserUtil.browse(web) }
    }
}

/** What is being written of a new issue, one for each repository: closing the window or the IDE does not lose it. */
internal object IssueDrafts {
    private fun key(repo: GitHubRepo) = "upstack.issue.draft.${repo.host}/${repo.owner}/${repo.name}"

    fun of(project: Project, repo: GitHubRepo): IssueDraft? = IssueDraft.read(PropertiesComponent.getInstance(project).getValue(key(repo)))?.takeIf { it.isWritten }

    fun keep(project: Project, repo: GitHubRepo, draft: IssueDraft?) =
        PropertiesComponent.getInstance(project).setValue(key(repo), draft?.takeIf { it.isWritten }?.write())
}

/**
 * *New Issue*: its title, its text and its properties. It stays open until GitHub has it, and the code can be read meanwhile.
 * [keeps]: what is written is there the next time. [created]: what is done with it; null: its page opens.
 */
internal class NewIssueDialog(
    private val project: Project, private val repo: GitHubRepo, private var draft: IssueDraft, private val keeps: Boolean = true,
    private val created: ((Reference, String) -> Unit)? = null,
) : DialogWrapper(project) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())
    internal val titleField = JBTextField(draft.title)
    internal val composer = MarkdownComposer(message("issue.new.body"), with(repo) { "https://$host/$owner/$name" }, draft.body, rows = 14)
    internal val more = JBCheckBox(message("issue.new.more"))
    private val preview = CommandPreview()
    private val banner = BannerSlot()
    private val parts = WrapRow()
    private val properties = IssueProperties(project, repo) { banner.show(it, EditorNotificationPanel.Status.Error) }
    private var sending = false
    private val discard = object : DialogWrapperAction(message("issue.new.discard")) {
        override fun doAction(e: ActionEvent) { titleField.text = ""; composer.text = ""; close(CANCEL_EXIT_CODE) }
    }
    internal val problem: String? get() = banner.text

    init {
        val parent = draft.parent?.let(References::parse)
        title = if (parent == null) message("issue.new.title", repo.cliName) else message("issue.new.child", parent.number.toString())
        isModal = false
        setOKButtonText(message("issue.new.ok"))
        cancelAction.putValue(Action.SHORT_DESCRIPTION, Help(message(if (keeps) "help.issue.new.cancel" else "help.issue.new.cancel.lost")).html)
        discard.putValue(Action.SHORT_DESCRIPTION, Help(message("help.issue.new.discard")).html)
        more.showHelp(Help(message("help.issue.new.more")))
        more.isVisible = created == null
        titleField.emptyText.text = message("page.edit.title.field")
        titleField.accessibleContext.accessibleName = message("page.edit.title.field")
        // Enter goes on to the text: an issue is not created by accident.
        titleField.registerKeyboardAction({ composer.area.requestFocusInWindow() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
        init()
        Disposer.register(disposable) { scope.cancel(null) }
        listOf(titleField, composer.area).forEach { field ->
            field.onChange(::update)
            field.registerKeyboardAction({ if (isOKActionEnabled) send() }, PageConversation.SUBMIT, JComponent.WHEN_FOCUSED)
        }
        update()
        showParts()
        scope.launch { if (properties.setup(quiet = true) != null) showParts() }
    }

    private fun now(): IssueDraft = draft.copy(title = titleField.text, body = composer.text)

    private fun update() {
        draft = now()
        if (keeps) IssueDrafts.keep(project, repo, draft)
        isOKActionEnabled = !sending && draft.title.isNotBlank()
        discard.isEnabled = !sending && draft.isWritten
        preview.show(listOf(IssueCommands.create(repo, draft.copy(title = draft.title.ifBlank { "TITLE" }, body = if (draft.body.isBlank()) "" else "…"))))
    }

    /** Each property with what was chosen, to choose it. */
    private fun showParts() {
        fun part(key: String, name: String, chosen: List<String>, choose: suspend (JComponent) -> IssueDraft?) {
            lateinit var link: JComponent
            link = textLink(if (chosen.isEmpty()) "$name…" else "$name: ${chosen.joinToString()}", Help(message("help.issue.new.property"), listOf(Help.gh(IssueCommands.create(repo, when (key) {
                "assignees" -> IssueDraft("TITLE", "BODY", people = listOf("USER"))
                "labels" -> IssueDraft("TITLE", "BODY", labels = listOf("LABEL"))
                "type" -> IssueDraft("TITLE", "BODY", type = "TYPE")
                else -> IssueDraft("TITLE", "BODY", milestone = "MILESTONE")
            }))))) { scope.launch { choose(link)?.let(::take) } }
            parts.add(link)
        }
        parts.removeAll()
        suspend fun pick(what: String, name: String, before: List<String>) = properties.pick(what, name, before.toSet(), null)?.toList()
        val (people, labels, milestone) = listOf("assignees", "labels", "milestone").map { message("page.side.$it") }
        part("assignees", people, draft.people) { pick("assignee", people, draft.people)?.let { now().copy(people = it) } }
        part("labels", labels, draft.labels) { pick("label", labels, draft.labels)?.let { now().copy(labels = it) } }
        if (properties.known?.types?.isNotEmpty() == true) part("type", message("issue.side.type"), listOfNotNull(draft.type)) { link ->
            properties.setup()?.let { setup -> showMenu(link, properties.types(setup, draft.type, { IssueCommands.create(repo, IssueDraft("TITLE", "BODY", type = it.ifEmpty { null })) }) { take(now().copy(type = it.ifEmpty { null })) }) }
            null
        }
        part("milestone", milestone, listOfNotNull(draft.milestone)) { pick("milestone", milestone, listOfNotNull(draft.milestone))?.let { now().copy(milestone = it.firstOrNull()) } }
        parts.revalidate()
        parts.repaint()
    }

    internal fun take(changed: IssueDraft) {
        draft = changed
        update()
        showParts()
    }

    /** It closes once GitHub has it. Refused, it stays with what was written. */
    override fun doOKAction() = send()

    internal fun send() {
        if (sending) return
        update()
        setSending(true)
        banner.clear()
        var url: String? = null
        PrFlows.writeOnGitHub(project, Subject("", 1, repo), message("op.issue.new"), IssueCommands.create(repo, draft), changes = false, waits = true,
            then = { result -> url = result.stdout.lines().lastOrNull { "/issues/" in it }?.trim(); emptyList() }) { outcome ->
            ApplicationManager.getApplication().invokeLater({
                setSending(false)
                when (outcome) {
                    WriteOutcome.Done -> done(url)
                    is WriteOutcome.Refused -> if (!isDisposed) banner.show(message("page.write.failed", message("op.issue.new"), outcome.error), EditorNotificationPanel.Status.Error)
                    WriteOutcome.NotRun -> Unit
                }
            }, ModalityState.any())
        }
    }

    private fun setSending(value: Boolean) {
        sending = value
        titleField.isEditable = !value
        composer.area.isEditable = !value
        if (!isDisposed) update()
    }

    private fun done(url: String?) {
        if (keeps) IssueDrafts.keep(project, repo, null)
        url?.let { PullRequestChanges.tell(project, it) }
        val one = url?.let(References::parse)
        // Its page opens without asking what it is.
        if (url != null && one != null) IssueMemory.getInstance(project).keep(mapOf(one to Named.AnIssue(draft.title.trim(), url, IssueState(true, null, null, null))))
        if (!isDisposed && more.isSelected) {
            // The next one is usually of the same kind.
            titleField.text = ""
            composer.text = ""
            if (url != null && one != null) banner.show(message("issue.new.done", one.number.toString()), EditorNotificationPanel.Status.Success, BannerSlot.Option(message("issues.menu.open")) { GitHubLinks.open(project, url) })
            titleField.requestFocusInWindow()
            return
        }
        // What is in its fields is on GitHub: closing does not keep it.
        if (!isDisposed) { titleField.text = ""; composer.text = ""; close(OK_EXIT_CODE) }
        if (url != null && one != null) created?.invoke(one, url) ?: GitHubLinks.open(project, url)
    }

    override fun createLeftSideActions(): Array<Action> = arrayOf(discard)
    override fun getPreferredFocusedComponent(): JComponent = if (draft.title.isBlank()) titleField else composer.area
    override fun getDimensionServiceKey(): String = "upstack.new.issue"

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        preferredSize = JBUI.size(720, 480)
        add(column(banner, titleField), BorderLayout.NORTH)
        add(composer, BorderLayout.CENTER)
        add(column(parts, more, preview), BorderLayout.SOUTH)
    }

    internal companion object {
        /** The window of a new issue of [repo], if it is open: there is only one. */
        fun toFront(project: Project, repo: GitHubRepo): Boolean {
            val open = Window.getWindows().firstNotNullOfOrNull { window ->
                (findInstance(window) as? NewIssueDialog)?.takeIf { it.isShowing && it.project == project && it.repo == repo }
            } ?: return false
            open.toFront()
            return true
        }
    }
}
