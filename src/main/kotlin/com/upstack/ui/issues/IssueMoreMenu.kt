package com.upstack.ui.issues

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.icons.AllIcons
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.IssueCommands
import com.upstack.gh.RepositoryCommands
import com.upstack.stack.Issue
import com.upstack.stack.IssueArtifact
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueStarts
import com.upstack.stack.ReviewReport
import com.upstack.stack.Subject
import com.upstack.stack.TextVersion
import com.upstack.stack.siblingsOf
import com.upstack.ui.kit.Column
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.PageTextArea
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLabel
import com.upstack.ui.page.GitHubLinks
import com.upstack.ui.page.MarkdownView
import java.awt.BorderLayout
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.ButtonGroup
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/** What is done with a whole issue now and then: its files, its history, another one like it, and locking, pinning, moving and deleting it. */
internal class IssueMoreMenu(private val project: Project, private val page: IssueDetailPanel) {
    private val url: String get() = page.target.url
    private val number: String get() = page.target.number.toString()

    fun items(read: Issue): List<MenuItem> = buildList {
        fun item(key: String, icon: Icon?, args: List<String>?, allowed: Boolean = true, section: String? = null, children: List<MenuItem> = emptyList(), run: () -> Unit = {}) =
            add(MenuItem(message("issue.do.$key"), Help(message("help.issue.do.$key"), listOfNotNull(args?.let(Help::gh)), if (allowed) null else message("issue.not.allowed")), icon, section, children, run))
        item("attach", AllIcons.FileTypes.Image, IssueCommands.attach(url, listOf("FILE"), null)) { attach(read) }
        item("artifacts", AllIcons.FileTypes.Text, IssueCommands.artifacts(url)) { artifacts() }
        item("history", AllIcons.Vcs.History, IssueCommands.versions(page.target.github, read.row.id)) { history(read.row.id, read.can.edit) }
        item("duplicate", AllIcons.Actions.Copy, IssueCommands.create(page.target.github, IssueDraft("TITLE", "BODY")), section = "") { NewIssue.open(project, page.target.github, IssueStarts.copyOf(read), keeps = false) }
        val pin = !read.row.pinned
        item(if (pin) "pin" else "unpin", AllIcons.General.Pin_tab, IssueCommands.pin(url, pin), read.can.edit) {
            page.change(if (pin) "pin.issue" else "unpin.issue", IssueCommands.pin(url, pin)) { it.copy(row = it.row.copy(pinned = pin)) }
        }
        if (read.locked) item("unlock", AllIcons.Nodes.Padlock, IssueCommands.unlock(url), read.can.edit) { page.change("unlock", IssueCommands.unlock(url)) { it.copy(locked = false) } }
        else item("lock", AllIcons.Nodes.Padlock, IssueCommands.lock(url, null), read.can.edit, children = if (read.can.edit) (listOf(null) + IssueCommands.LOCKS).map(::lock) else emptyList())
        item("transfer", AllIcons.Actions.MoveTo2, IssueCommands.transfer(url, "OWNER/REPOSITORY"), read.can.edit, section = "") { transfer() }
        item("delete", AllIcons.General.Delete, IssueCommands.delete(url), read.can.delete) { delete(read) }
    }

    private fun lock(reason: String?): MenuItem {
        val args = IssueCommands.lock(url, reason)
        return MenuItem(message("issue.lock.${reason ?: "none"}"), Help(message("help.issue.do.lock"), listOf(Help.gh(args)))) { page.change("lock", args) { it.copy(locked = true) } }
    }

    // ---------------------------------------------------------------- how a text was

    /** The versions of the text [id], the newest first. [canPutBack]: it is the description, and it can be written. */
    fun history(id: String, canPutBack: Boolean) = page.ask("versions", IssueCommands.versions(page.target.github, id), TextVersion::parse) { all ->
        if (all.isEmpty()) return@ask page.say(message("issue.history.none"))
        showMenu(project, message("issue.history"), versions(all, canPutBack))
    }

    internal fun versions(all: List<TextVersion>, canPutBack: Boolean): List<MenuItem> = all.mapIndexed { at, one ->
        val name = listOfNotNull(ReviewReport.ago(one.at, page.now()), one.who, if (at == all.lastIndex) message("issue.history.first") else null).joinToString(" · ")
        // One that was deleted says nothing of the one after it.
        val before = all.drop(at + 1).firstNotNullOfOrNull { it.text }.orEmpty()
        val seen = Help(message("help.issue.history.see"), off = if (one.text == null) message("issue.history.deleted") else null)
        fun see() = compare(before, one.text.orEmpty(), name)
        // The first one of the list is what it says now.
        if (!canPutBack || at == 0 || one.text == null) MenuItem(name, seen, AllIcons.Vcs.History) { see() }
        else MenuItem(name, seen, AllIcons.Vcs.History, children = listOf(
            MenuItem(message("issue.history.see"), seen, AllIcons.Actions.Diff) { see() },
            MenuItem(message("issue.history.back"), Help(message("help.issue.history.back"), listOf(Help.gh(IssueCommands.editBody(url, "BODY")))), AllIcons.Actions.Undo) { page.rewrite("description") { one.text } },
        )) {}
    }

    private fun compare(before: String, now: String, name: String) {
        val content = DiffContentFactory.getInstance()
        DiffManager.getInstance().showDiff(project, SimpleDiffRequest(message("issue.history.title", number), content.create(project, before), content.create(project, now), message("issue.history.before"), name))
    }

    // ---------------------------------------------------------------- its files and its artifacts

    private fun attach(read: Issue) {
        val files = FileChooser.chooseFiles(FileChooserDescriptorFactory.createMultipleFilesNoJarsDescriptor().withTitle(message("issue.attach.title")), project, null).map { it.toNioPath() }
        if (files.isNotEmpty()) attach(files, read.can.edit)
    }

    internal fun attach(files: List<Path>, canEdit: Boolean) {
        val dialog = AttachDialog(project, url, files, canEdit)
        dialog.show()
        if (dialog.isOK) page.change("attach", dialog.args) { it }
    }

    fun artifacts() = page.ask("artifacts", IssueCommands.artifacts(url), IssueArtifact::parse) { all -> showMenu(project, message("issue.artifacts", number), artifactItems(all)) }

    internal fun artifactItems(all: List<IssueArtifact>): List<MenuItem> = all.map { one ->
        MenuItem(one.name, Help(listOfNotNull(one.who, ReviewReport.ago(one.at, page.now())).joinToString(" · ")), if (one.isText) AllIcons.FileTypes.Text else AllIcons.Ide.External_link_arrow, children = listOfNotNull(
            if (one.isText) MenuItem(message("issue.artifact.see"), Help(message("help.issue.artifact.see"), listOf(Help.gh(IssueCommands.artifact(one.url)))), AllIcons.Actions.Show) {
                page.ask("artifact", IssueCommands.artifact(one.url), IssueArtifact::body) { ReadingDialog(project, one.name, it, page.web).show() }
            } else null,
            MenuItem(message("page.open.github"), Help(message("help.page.open", one.url)), AllIcons.Ide.External_link_arrow) { com.intellij.ide.BrowserUtil.browse(one.url) },
            MenuItem(message("issue.artifact.delete"), Help(message("help.issue.artifact.delete"), listOf(Help.gh(IssueCommands.deleteArtifact(one.url)))), AllIcons.General.Delete, section = "") {
                if (MessageDialogBuilder.okCancel(message("issue.artifact.delete.title", one.name), message("help.issue.artifact.delete")).yesText(message("issue.artifact.delete.ok")).ask(project))
                    page.change("artifact", IssueCommands.deleteArtifact(one.url)) { it }
            },
        )) {}
    } + MenuItem(message("issue.artifact.new"), Help(message("help.issue.artifact.new"), listOf(Help.gh(IssueCommands.addArtifact(url, "FILE", null)))), AllIcons.General.Add, section = if (all.isEmpty()) null else "") {
        val dialog = ArtifactDialog(project, url)
        dialog.show()
        if (dialog.isOK) page.change("artifact", dialog.args) { it }
    }

    // ---------------------------------------------------------------- what takes it away

    private fun transfer() = page.ask("repositories", RepositoryCommands.siblings(page.target.github), { siblingsOf(page.target.github, it) }) { all ->
        if (all.isEmpty()) return@ask page.say(message("issue.transfer.nowhere"))
        showMenu(project, message("issue.transfer.title", number), all.map { to ->
            MenuItem(to, Help(message("help.issue.do.transfer"), listOf(Help.gh(IssueCommands.transfer(url, to)))), AllIcons.Nodes.Folder) { transfer(to) }
        })
    }

    internal fun transfer(to: String) {
        if (!MessageDialogBuilder.okCancel(message("issue.transfer.title", number), message("issue.transfer.text", to)).yesText(message("issue.transfer.ok")).ask(project)) return
        page.leave("transfer", IssueCommands.transfer(url, to)) { said ->
            // It prints where it is now.
            said.split(Regex("\\s+")).lastOrNull { it.startsWith("https://") }?.let { GitHubLinks.open(project, it) }
        }
    }

    private fun delete(read: Issue) {
        val dialog = DeleteIssueDialog(project, page.target, read.row.title)
        dialog.show()
        if (dialog.isOK) page.leave("delete.issue", IssueCommands.delete(url)) { Notifier.info(project, message("issue.delete.done", number)) }
    }
}

/** Images and videos that go up to an issue: what each one shows, and where they go. */
internal class AttachDialog(project: Project, private val url: String, private val files: List<Path>, canEdit: Boolean) : DialogWrapper(project) {
    internal val shows = files.map { JBTextField(36).apply { emptyText.text = message("issue.attach.shows"); accessibleContext.accessibleName = message("issue.attach.shows.of", it.fileName.toString()); onChange(::update) } }
    internal val inDescription = JBRadioButton(message("issue.attach.description"), canEdit).apply { isEnabled = canEdit; showHelp(Help(message("help.issue.attach.description"), off = if (canEdit) null else message("issue.not.allowed"))) }
    internal val inComment = JBRadioButton(message("issue.attach.comment"), !canEdit).apply { showHelp(Help(message("help.issue.attach.comment"))) }
    private val comment = PageTextArea(rows = 3, columns = 40).apply { emptyText.text = message("issue.attach.said"); lineWrap = true; wrapStyleWord = true; onChange(::update) }
    private val said = JBScrollPane(comment)
    private val preview = CommandPreview()

    /** gh takes what is after `#` as what the image shows. */
    val args: List<String> get() = IssueCommands.attach(url, files.mapIndexed { at, file -> file.toString() + shows[at].text.trim().let { if (it.isEmpty()) "" else "#$it" } }, if (inComment.isSelected) comment.text.trim() else null)

    init {
        title = message("issue.attach.title")
        setOKButtonText(message("issue.attach.ok"))
        ButtonGroup().apply { add(inDescription); add(inComment) }
        listOf(inDescription, inComment).forEach { it.addActionListener { update() } }
        init()
        update()
    }

    private fun update() {
        said.isVisible = inComment.isSelected
        preview.show(listOf(args))
    }

    public override fun doValidate(): ValidationInfo? = when {
        files.size > MOST -> ValidationInfo(message("issue.attach.most", MOST))
        else -> files.firstOrNull { !Files.isRegularFile(it) }?.let { ValidationInfo(message("issue.attach.missing", it.toString())) }
            ?: files.firstOrNull { '#' in it.toString() }?.let { ValidationInfo(message("issue.attach.hash", it.fileName.toString())) }
    }

    override fun getPreferredFocusedComponent(): JComponent = shows.first()
    override fun createCenterPanel(): JComponent = column(*files.mapIndexed { at, file -> column(textLabel(file.fileName.toString(), AllIcons.FileTypes.Image), shows[at], gap = 2) }.toTypedArray(),
        row(inDescription, inComment), said, preview, gap = 10)

    private companion object {
        /** GitHub takes no more at once. */
        const val MOST = 50
    }
}

/** A document or a link for an issue. */
internal class ArtifactDialog(project: Project, private val url: String) : DialogWrapper(project) {
    internal val what = com.intellij.openapi.ui.TextFieldWithBrowseButton()
    internal val name = JBTextField(36).apply { emptyText.text = message("issue.artifact.name"); accessibleContext.accessibleName = message("issue.artifact.name") }
    private val preview = CommandPreview()
    val args: List<String> get() = IssueCommands.addArtifact(url, what.text.trim(), name.text.trim().ifEmpty { null })

    init {
        title = message("issue.artifact.title")
        setOKButtonText(message("issue.artifact.ok"))
        what.addBrowseFolderListener(project, FileChooserDescriptorFactory.singleFile().withTitle(message("issue.artifact.title")))
        (what.textField as? JBTextField)?.emptyText?.text = message("issue.artifact.what")
        what.textField.accessibleContext.accessibleName = message("issue.artifact.what")
        listOf(what.textField, name).forEach { it.onChange(::update) }
        init()
        update()
    }

    private fun update() = preview.show(listOf(if (what.text.isBlank()) IssueCommands.addArtifact(url, "FILE", null) else args))
    public override fun doValidate(): ValidationInfo? = what.text.trim().let { text ->
        if (text.startsWith("https://") || text.startsWith("http://") || (text.isNotEmpty() && Files.isRegularFile(Path.of(text)))) null else ValidationInfo(message("issue.artifact.bad"), what.textField)
    }
    override fun getPreferredFocusedComponent(): JComponent = what.textField
    override fun createCenterPanel(): JComponent = column(what, name, preview, gap = 8)
}

/** A text only to be read. */
internal class ReadingDialog(project: Project, title: String, private val text: String, private val web: String) : DialogWrapper(project) {
    init {
        this.title = title
        isModal = false
        init()
    }

    override fun createActions() = arrayOf(okAction)
    override fun createCenterPanel(): JComponent = JBScrollPane(Column().apply { border = JBUI.Borders.empty(8); add(MarkdownView(text, web)) },
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply { preferredSize = JBUI.size(680, 480) }
}

/** Deletes an issue, once its number is written. */
internal class DeleteIssueDialog(project: Project, private val target: Subject, private val about: String) : DialogWrapper(project) {
    internal val number = JBTextField(12).apply { accessibleContext.accessibleName = message("issue.delete.number") }

    init {
        title = message("issue.delete.title", target.number.toString())
        setOKButtonText(message("issue.delete.ok"))
        init()
    }

    public override fun doValidate(): ValidationInfo? =
        if (number.text.trim().removePrefix("#") == target.number.toString()) null else ValidationInfo(message("issue.delete.write", target.number.toString()), number)
    override fun getPreferredFocusedComponent(): JComponent = number
    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(10))).apply {
        add(WrappingText(message("issue.delete.text", about)), BorderLayout.NORTH)
        add(row(textLabel(message("issue.delete.number")), number), BorderLayout.CENTER)
        add(CommandPreview().also { it.show(listOf(IssueCommands.delete(target.url))) }, BorderLayout.SOUTH)
        preferredSize = JBUI.size(440, 130)
    }
}
