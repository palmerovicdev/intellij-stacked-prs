package com.upstack.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.InlineBanner
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhResult
import com.upstack.stack.HunkKind
import com.upstack.stack.HunkLine
import com.upstack.stack.ResolveOutcome
import com.upstack.stack.ReviewComment
import com.upstack.stack.ReviewMarkdown
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewSide
import com.upstack.stack.ReviewSubject
import com.upstack.stack.ReviewThread
import com.upstack.stack.ReviewThreadRead
import com.upstack.stack.ReviewThreadReader
import com.upstack.stack.StackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.Instant
import javax.swing.AbstractAction
import javax.swing.AbstractButton
import javax.swing.Action
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.Icon
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

/**
 * *Copy Review Comments…*: the review conversations of a pull request one by one, read with
 * `gh api graphql` (ReviewThreadReader) when the window opens, as the checks window shows its
 * checks: the conversations on the left, by file, and the selected one on the right with the code
 * it is on and every comment. Each can be copied with its context (ReviewReport): one comment, the
 * conversation, every one of its file, or the checked ones. Each comment shows its Markdown as
 * GitHub does (MarkdownView). The only change it makes on GitHub is *Resolve conversation* /
 * *Unresolve conversation*, through the write queue. Every option says on hover what it does and
 * the command it runs, and the line at the bottom shows the last command.
 */
internal class ReviewCommentsDialog(private val project: Project, private val target: PrTarget) : DialogWrapper(project) {

    private val service = StackService.getInstance(project)
    private val readCommand = GhCommands.reviewThreads(target.github, target.number)
    private val runGh: suspend (List<String>) -> GhResult = { args ->
        withContext(Dispatchers.IO) { GhCli.run(StackFlows.workDirFor(service, target), args) }
    }

    // The number as text: MessageFormat would group its digits (#1,459).
    private val number = target.number.toString()
    private val prTitle = (target.details?.title ?: target.listTitle)?.takeIf { it.isNotBlank() }
    private val head: String? = target.listBranch ?: target.selection?.layer?.branch
    // The base on GitHub when known; for a layer, else the one below it.
    private val base: String? = target.details?.baseRef?.takeIf { it.isNotBlank() } ?: target.listBase
        ?: target.selection?.let { it.state.snapshot.parentOf(it.layer) }
    private val subject = ReviewSubject(target.number, prTitle, head, base, target.url)

    private val header = WrappingText(listOfNotNull("#$number", prTitle).joinToString(" · "))
    private val statusIcon = JLabel().apply { verticalAlignment = SwingConstants.TOP }
    private val statusText = WrappingText(textFont = JBFont.small(), textColor = NamedColorUtil.getInactiveTextColor())
    private val model = CollectionListModel<ReviewThread>()
    private val list = object : JBList<ReviewThread>(model) {
        // As wide as the left side: long comments end in "…" instead of widening it.
        override fun getScrollableTracksViewportWidth(): Boolean = true

        override fun getToolTipText(event: MouseEvent): String? =
            if (checkboxAt(event.point) != null) Help(message("help.comments.check")).html else null
    }
    private val detail = Column()
    private var detailScroll: JBScrollPane? = null
    private val preview = CommandPreview()
    private val bannerHolder = JPanel(BorderLayout()).apply { isOpaque = false }
    private val search = SearchTextField(false)
    private val outdatedBox = JBCheckBox(message("comments.outdated"), true)
    private val filterButtons = Filter.entries.associateWith { JToggleButton() }
    private val jobs = mutableListOf<Job>()
    private lateinit var root: JPanel

    /** The conversations last read, by file and line; null until the first read succeeds. */
    private var threads: List<ReviewThread>? = null
    private var filter = Filter.UNRESOLVED
    private var reading = false
    private var reads = 0
    private var resetting = false
    private var previewOpen = false

    /** The checked conversations, by id: what *Copy Selected* copies. At first, the unresolved ones. */
    private val checked = HashSet<String>()

    /** The conversation shown on the right, by id; it stays selected when they are read again or filtered. */
    private var selectedId: String? = null
    private var builtId: String? = null

    /** The conversations being resolved or unresolved now, by id. */
    private val changing = HashSet<String>()

    /** The conversations resolved or unresolved here: listed whatever their state until the filters change. */
    private val kept = HashSet<String>()

    /** When "3 days ago" is counted from. */
    internal var now: () -> Instant = Instant::now

    // For the tests, which see no window without a screen: what it shows and its options.
    internal val isLoaded: Boolean get() = threads != null && !reading
    internal val isReading: Boolean get() = reading
    internal val shownStatus: String get() = statusText.text
    internal val shownCommand: String get() = preview.text
    internal val selected: String? get() = selectedThread()?.let(::locationOf)
    internal val copySelectedText: String get() = copySelectedAction.getValue(Action.NAME) as String
    internal val canCopySelected: Boolean get() = copySelectedAction.isEnabled
    internal val emptyText: String get() = list.emptyText.text
    internal var shownBanner: String? = null
        private set

    internal fun shownConversations(): List<String> = model.items.map(::locationOf)

    internal fun checkedConversations(): List<String> = model.items.filter { it.id in checked }.map(::locationOf)

    /** What each row on the left starts with. */
    internal fun openings(): List<String> = model.items.map(::openingOf)

    /** The first button, link, toggle or box of the window that says [text]. */
    internal fun buttonOf(text: String): AbstractButton = buttons(root).firstOrNull { it.text == text } ?: error("no button “$text” in ${buttonTexts()}")

    /** What the first button or link of the window that says [text] tells on hover. */
    internal fun helpOf(text: String): String = buttonOf(text).toolTipText.orEmpty()

    /** The row of the conversation at [index] on the left, as the list paints it. */
    internal fun rowComponent(index: Int): Component =
        list.cellRenderer.getListCellRendererComponent(list, model.getElementAt(index), index, false, false)

    internal fun detailTexts(): List<String> = texts(detail)

    internal fun detailLinks(): List<String> = buttons(detail).filterIsInstance<ActionLink>().map { it.text }.filter { it.isNotEmpty() }

    /** The texts of every button and box of the window. */
    internal fun buttonTexts(): List<String> = buttons(root).map { it.text }

    /** A click on the first button, link, toggle or box of the window that says [text]. */
    internal fun click(text: String) = buttonOf(text).doClick()

    /** Selects the conversation at [location] (`path:lines`), as a click on it does. */
    internal fun select(location: String) {
        val thread = model.items.firstOrNull { locationOf(it) == location } ?: error("no conversation $location in ${shownConversations()}")
        list.setSelectedValue(thread, true)
    }

    /** Checks or unchecks [location], as Space or a click on its box does. */
    internal fun toggle(location: String) = toggle(model.items.firstOrNull { locationOf(it) == location } ?: error("no conversation $location"))

    internal fun search(text: String) {
        search.text = text
    }

    internal fun copySelected() = copySelectedAction.actionPerformed(ActionEvent(list, ActionEvent.ACTION_PERFORMED, null))

    /** *Refresh*, as its button does. */
    internal fun refresh() = refreshAction.actionPerformed(ActionEvent(list, ActionEvent.ACTION_PERFORMED, null))

    private val refreshAction = object : DialogWrapperAction(message("checks.refresh")) {
        init {
            putValue(Action.SHORT_DESCRIPTION, Help(message("help.comments.refresh", number), listOf(Help.gh(readCommand))).html)
        }

        override fun doAction(e: ActionEvent) = reload()
    }

    private val copySelectedAction = object : DialogWrapperAction(message("comments.copy.selected", "0")) {
        init {
            putValue(DEFAULT_ACTION, true)
            putValue(Action.SHORT_DESCRIPTION, Help(message("help.comments.copy.selected")).html)
            isEnabled = false
        }

        override fun doAction(e: ActionEvent) {
            val chosen = model.items.filter { it.id in checked }
            if (chosen.isNotEmpty()) copy(ReviewReport.conversations(subject, chosen, now()), null, conversations(chosen.size))
        }
    }

    init {
        title = message("comments.title", number)
        // Not modal, like the checks window: the IDE stays usable while it is open.
        isModal = false
        setCancelButtonText(message("checks.close"))
        init()
        reload()
    }

    override fun createActions(): Array<Action> = arrayOf(copySelectedAction, cancelAction)

    override fun createLeftSideActions(): Array<Action> = arrayOf(refreshAction)

    override fun getDimensionServiceKey(): String = "Upstack.ReviewComments"

    override fun getPreferredFocusedComponent(): JComponent = list

    override fun createCenterPanel(): JComponent {
        val status = JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
            isOpaque = false
            add(statusIcon, BorderLayout.WEST)
            add(statusText, BorderLayout.CENTER)
        }
        val top = JPanel(VerticalLayout(JBUI.scale(6))).apply {
            isOpaque = false
            add(header)
            add(status)
            add(toolbar())
            add(bannerHolder)
        }
        list.apply {
            cellRenderer = ThreadRenderer()
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            emptyText.clear()
            addListSelectionListener { event -> if (!event.valueIsAdjusting && !resetting) selectedValue?.let(::show) }
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) checkboxAt(e.point)?.let { toggle(model.getElementAt(it)) }
                }
            })
            getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), TOGGLE)
            actionMap.put(TOGGLE, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) {
                    selectedValue?.let(::toggle)
                }
            })
        }
        // ⌘C / Ctrl+C on the list: the selected conversation, as *Copy conversation*.
        DumbAwareAction.create { _ -> selectedThread()?.let { copy(ReviewReport.conversations(subject, listOf(it), now()), null, conversations(1)) } }
            .registerCustomShortcutSet(CommonShortcuts.getCopy(), list, disposable)
        val left = JPanel(BorderLayout()).apply {
            add(selectRow(), BorderLayout.NORTH)
            add(JBScrollPane(list).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
        }
        val scroll = JBScrollPane(detail).apply {
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            border = JBUI.Borders.empty()
        }.also { detailScroll = it }
        val splitter = OnePixelSplitter(false, "Upstack.ReviewComments.Splitter", LIST_PROPORTION).apply {
            firstComponent = left
            secondComponent = scroll
            preferredSize = JBUI.size(WIDTH, HEIGHT)
            border = IdeBorderFactory.createBorder()
        }
        root = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(top, BorderLayout.NORTH)
            add(splitter, BorderLayout.CENTER)
            add(preview, BorderLayout.SOUTH)
        }
        return root
    }

    /** The state filter, *Show outdated*, the text filter and the pull request on GitHub. */
    private fun toolbar(): JComponent {
        val group = ButtonGroup()
        val segments = JPanel(HorizontalLayout(0)).apply { isOpaque = false }
        filterButtons.forEach { (filter, button) ->
            group.add(button)
            segments.add(button)
            button.isSelected = filter == this.filter
            button.isFocusable = false
            button.showHelp(Help(message("help.comments.${filter.key}")))
            button.addActionListener {
                this.filter = filter
                kept.clear()
                refilter()
            }
        }
        outdatedBox.apply {
            isOpaque = false
            showHelp(Help(message("help.comments.outdated")))
            addActionListener {
                kept.clear()
                refilter()
            }
        }
        search.apply {
            textEditor.emptyText.text = message("comments.search")
            textEditor.showHelp(Help(message("help.comments.search")))
            textEditor.onChange {
                kept.clear()
                refilter()
            }
            preferredSize = Dimension(JBUI.scale(SEARCH_WIDTH), preferredSize.height)
        }
        val files = "${target.url}/files"
        val github = ActionLink(message("comments.open.github")) { BrowserUtil.browse(files) }.apply {
            setExternalLinkIcon()
            showHelp(Help(message("help.comments.open.pr", number, files)))
        }
        return JPanel(HorizontalLayout(JBUI.scale(12))).apply {
            isOpaque = false
            add(segments)
            add(outdatedBox)
            add(search)
            add(github, HorizontalLayout.RIGHT)
        }
    }

    /** *Select: All · None · Unresolved*, over the list. */
    private fun selectRow(): JComponent = JPanel(HorizontalLayout(JBUI.scale(10))).apply {
        border = JBUI.Borders.empty(4, 10)
        add(JBLabel(message("comments.select")).apply { font = JBFont.small(); foreground = NamedColorUtil.getInactiveTextColor() })
        add(selectLink(message("comments.select.all"), "help.comments.select.all") { model.items.forEach { checked += it.id } })
        add(selectLink(message("comments.select.none"), "help.comments.select.none") { checked.clear() })
        add(selectLink(message("comments.select.unresolved"), "help.comments.select.unresolved") {
            checked.clear()
            model.items.filter { !it.resolved }.forEach { checked += it.id }
        })
    }

    private fun selectLink(text: String, help: String, change: () -> Unit): ActionLink = ActionLink(text) {
        change()
        checkedChanged()
    }.apply {
        font = JBFont.small()
        showHelp(Help(message(help)))
    }

    override fun dispose() {
        jobs.forEach { it.cancel() }
        super.dispose()
    }

    // ---------------------------------------------------------------- reading

    private fun reload() {
        val read = ++reads
        reading = true
        refreshAction.isEnabled = false
        showStatus(AnimatedIcon.Default(), message("comments.loading", number))
        preview.show(listOf(readCommand))
        jobs += service.launch {
            val result = try {
                ReviewThreadReader.read(target.github, target.number, runGh)
            } catch (_: GhNotFoundException) {
                ReviewThreadRead.Failure(message("prs.no.gh"))
            }
            onEdt { if (read == reads) loaded(result) }
        }
    }

    private fun loaded(result: ReviewThreadRead) {
        reading = false
        refreshAction.isEnabled = true
        when (result) {
            is ReviewThreadRead.Failure -> {
                showStatus(AllIcons.General.Error, message("comments.read.failed", result.message))
                // What was shown stays: a failed refresh does not empty the window.
                if (threads == null) refilter()
            }
            is ReviewThreadRead.Success -> {
                val first = threads == null
                val sorted = result.threads.sortedWith(compareBy<ReviewThread> { it.path }.thenBy { it.line ?: it.originalLine ?: 0 })
                threads = sorted
                kept.clear()
                if (first) sorted.filter { !it.resolved }.forEach { checked += it.id }
                else checked.retainAll(sorted.map { it.id }.toSet())
                showStatus(null, summary(sorted))
                refilter()
            }
        }
    }

    private fun summary(threads: List<ReviewThread>): String {
        if (threads.isEmpty()) return message("comments.none", number)
        val counts = message("comments.summary", threads.size, threads.count { !it.resolved }, threads.count { it.outdated })
        return listOfNotNull(if (head != null && base != null) "$head → $base" else null, counts).joinToString(" · ")
    }

    private fun showStatus(icon: Icon?, text: String) {
        statusIcon.icon = icon
        statusText.text = text
    }

    // ---------------------------------------------------------------- filtering

    private fun matches(thread: ReviewThread): Boolean {
        if (filter == Filter.UNRESOLVED && thread.resolved && thread.id !in kept) return false
        if (filter == Filter.RESOLVED && !thread.resolved && thread.id !in kept) return false
        if (!outdatedBox.isSelected && thread.outdated) return false
        val query = search.text.trim()
        return query.isEmpty() || thread.path.contains(query, ignoreCase = true) ||
            thread.comments.any { it.body.contains(query, ignoreCase = true) }
    }

    /** Lists what the filters let through, keeps the selected conversation if it is still there, and shows it. */
    private fun refilter() {
        val all = threads.orEmpty()
        val counted = all.filter { outdatedBox.isSelected || !it.outdated }
        filterButtons.forEach { (filter, button) ->
            val count = when (filter) {
                Filter.UNRESOLVED -> counted.count { !it.resolved }
                Filter.RESOLVED -> counted.count { it.resolved }
                Filter.ALL -> counted.size
            }
            button.text = message("comments.filter.${filter.key}", count)
        }
        val visible = all.filter(::matches)
        val keep = visible.firstOrNull { it.id == selectedId } ?: visible.firstOrNull()
        resetting = true
        try {
            model.replaceAll(visible)
            if (keep != null) list.setSelectedValue(keep, true) else list.clearSelection()
        } finally {
            resetting = false
        }
        list.emptyText.text = if (threads != null && all.isNotEmpty()) message("comments.empty.filters") else ""
        selectedId = keep?.id
        checkedChanged()
        rebuild()
    }

    private fun toggle(thread: ReviewThread) {
        if (!checked.remove(thread.id)) checked += thread.id
        checkedChanged()
    }

    /** The boxes on the left and *Copy Selected (N)* say what is checked. */
    private fun checkedChanged() {
        val count = model.items.count { it.id in checked }
        copySelectedAction.putValue(Action.NAME, message("comments.copy.selected", count.toString()))
        copySelectedAction.isEnabled = count > 0
        list.repaint()
    }

    // ---------------------------------------------------------------- the right side

    private fun show(thread: ReviewThread) {
        selectedId = thread.id
        rebuild()
    }

    /** Shows the selected conversation on the right: from the top for another one, where it was for the same one. */
    private fun rebuild() {
        val id = selectedId
        val viewport = detailScroll?.viewport
        val position = viewport?.viewPosition?.takeIf { id != null && id == builtId }
        detail.removeAll()
        selectedThread()?.let { detailOf(it).forEach(detail::add) }
        builtId = id
        detail.revalidate()
        detail.repaint()
        if (viewport != null) {
            val y = position?.y ?: 0
            onEdt {
                val most = (viewport.view?.height ?: 0) - viewport.height
                viewport.viewPosition = Point(0, y.coerceIn(0, maxOf(0, most)))
            }
        }
    }

    private fun detailOf(thread: ReviewThread): List<JComponent> = buildList {
        add(locationRow(thread))
        add(linkRow(listOf(openEditorLink(thread), showDiffLink(thread), openConversationLink(thread))))
        val code = ReviewReport.excerpt(thread)
        val lines = ReviewReport.lines(thread)?.let(::dashed)
        when {
            code.isNotEmpty() -> {
                val caption = when {
                    thread.outdated -> message("comments.code.outdated", lines.orEmpty())
                    thread.side == ReviewSide.LEFT -> message("comments.code.old", lines.orEmpty())
                    else -> message("comments.code.new", lines.orEmpty())
                }
                add(small(caption))
                add(codeBlock(code))
            }
            lines == null -> add(small(message("comments.code.file")))
        }
        add(conversationBox(thread, code))
        add(JPanel(HorizontalLayout(JBUI.scale(8))).apply {
            isOpaque = false
            add(copyButton(message("comments.copy.conversation"), Help(message("help.comments.copy.conversation"))) {
                ReviewReport.conversations(subject, listOf(thread), now()) to conversations(1)
            })
            add(copyButton(message("comments.copy.file"), Help(message("help.comments.copy.file", fileName(thread.path)))) {
                val ofFile = model.items.filter { it.path == thread.path }
                ReviewReport.conversations(subject, ofFile, now()) to message("comments.copied.file", ofFile.size, fileName(thread.path))
            })
        })
        add(ActionLink(message("comments.preview")) {
            previewOpen = !previewOpen
            rebuild()
        }.apply {
            icon = if (previewOpen) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight
            showHelp(Help(message("help.comments.preview")))
        })
        if (previewOpen) {
            add(WrappingText(
                ReviewReport.conversations(subject, listOf(thread), now()),
                textFont = Font(Font.MONOSPACED, Font.PLAIN, JBFont.small().size),
                textColor = NamedColorUtil.getInactiveTextColor(),
            ))
        }
    }

    /** The state, `path:lines` and the badges: unresolved or resolved, and outdated. */
    private fun locationRow(thread: ReviewThread): JComponent = JPanel(HorizontalLayout(JBUI.scale(8))).apply {
        isOpaque = false
        border = JBUI.Borders.emptyTop(4)
        add(JBLabel(shownLocation(thread), iconOf(thread), SwingConstants.LEADING).apply {
            font = JBFont.label().asBold()
        })
        add(if (thread.resolved) badge(message("comments.state.resolved"), StackColors.READY) else badge(message("comments.state.unresolved"), StackColors.WARNING))
        if (thread.outdated) add(badge(message("comments.state.outdated"), StackColors.DRAFT))
    }

    private fun badge(text: String, color: JBColor): JComponent = JBLabel(text).apply {
        font = JBFont.small()
        foreground = color
        border = BorderFactory.createCompoundBorder(RoundedLineBorder(color, JBUI.scale(12)), JBUI.Borders.empty(0, 6))
    }

    /** With the branch checked out, the file at its line; otherwise, the changes of the pull request on it. */
    private fun openEditorLink(thread: ReviewThread): ActionLink {
        val repository = service.repositoryFor(target.github) ?: service.repository()
        val file = repository?.root?.findFileByRelativePath(thread.path)
        val local = repository != null && file != null && head != null && repository.currentBranchName == head
        val line = thread.line ?: thread.originalLine
        return ActionLink(message("comments.open.editor")) {
            if (local && file != null) OpenFileDescriptor(project, file, ((line ?: 1) - 1).coerceAtLeast(0), 0).navigate(true)
            else StackFlows.showReviewChanges(project, target, thread.path)
        }.apply {
            showHelp(
                if (local) Help(message("help.comments.open.editor", thread.path, (line ?: 1).toString(), head.orEmpty()))
                else Help(message("help.comments.open.editor.diff", head ?: message("comments.branch.unknown")), diffCommands()),
            )
        }
    }

    private fun showDiffLink(thread: ReviewThread): ActionLink = ActionLink(message("comments.show.diff")) {
        StackFlows.showReviewChanges(project, target, thread.path)
    }.apply { showHelp(Help(message("help.comments.show.diff", number, thread.path), diffCommands())) }

    private fun diffCommands(): List<String> = listOf(
        Help.gh(GhCommands.prRevisions(target.url)),
        Help.gh(GhCommands.prFiles(target.github, target.number)),
        Help.gh(readCommand),
    )

    private fun openConversationLink(thread: ReviewThread): ActionLink {
        val url = thread.comments.firstOrNull()?.url ?: target.url
        return ActionLink(message("comments.open.github")) { BrowserUtil.browse(url) }.apply {
            setExternalLinkIcon()
            showHelp(Help(message("help.comments.open.conversation", url)))
        }
    }

    /**
     * The conversation as on GitHub: one box with the first comment and, under it, the replies with
     * a line on their left; at its end, *Resolve conversation* or *Unresolve conversation*.
     */
    private fun conversationBox(thread: ReviewThread, code: List<HunkLine>): JComponent = JPanel(VerticalLayout(JBUI.scale(10))).apply {
        isOpaque = false
        border = BorderFactory.createCompoundBorder(RoundedLineBorder(JBColor.border(), JBUI.scale(10)), JBUI.Borders.empty(10, 12))
        thread.comments.forEachIndexed { index, comment ->
            val view = comment(thread, comment, code)
            add(if (index == 0) view else JPanel(BorderLayout()).apply {
                isOpaque = false
                border = BorderFactory.createCompoundBorder(
                    JBUI.Borders.emptyLeft(AVATAR / 2),
                    BorderFactory.createCompoundBorder(JBUI.Borders.customLine(JBColor.border(), 0, 2, 0, 0), JBUI.Borders.emptyLeft(14)),
                )
                add(view, BorderLayout.CENTER)
            })
        }
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(resolveButton(thread), BorderLayout.EAST)
        })
    }

    /** A comment: who and when, *Copy*, and what it says as GitHub shows it, with a suggested change as a diff of the commented lines. */
    private fun comment(thread: ReviewThread, comment: ReviewComment, code: List<HunkLine>): JComponent {
        val author = comment.author ?: message("review.thread.deleted.author")
        val copyLink = ActionLink(message("comments.copy")) { event ->
            copy(ReviewReport.comment(thread, comment, now()), event.source as? AbstractButton, message("comments.copied.comment", author))
        }.apply { showHelp(Help(message("help.comments.copy.comment", author))) }
        val who = JPanel(HorizontalLayout(JBUI.scale(8))).apply {
            isOpaque = false
            add(JBLabel(author, Avatar(author), SwingConstants.LEADING).apply { font = JBFont.label().asBold(); iconTextGap = JBUI.scale(8) })
            ReviewReport.ago(comment.createdAt, now())?.let { add(JBLabel(it).apply { font = JBFont.small(); foreground = NamedColorUtil.getInactiveTextColor() }) }
        }
        val top = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(who, BorderLayout.CENTER)
            add(copyLink, BorderLayout.EAST)
        }
        return JPanel(VerticalLayout(JBUI.scale(6))).apply {
            isOpaque = false
            add(top)
            ReviewReport.parts(comment.body).forEach { part ->
                when (part) {
                    is ReviewReport.BodyPart.Text -> add(MarkdownView(part.text))
                    is ReviewReport.BodyPart.Suggestion -> {
                        val removed = code.filter { it.commented }.map { HunkLine(HunkKind.REMOVED, it.newLine ?: it.oldLine, null, it.text) }
                        val added = part.lines.map { HunkLine(HunkKind.ADDED, null, null, it) }
                        add(small(message("comments.suggestion")))
                        add(codeBlock(removed + added))
                    }
                }
            }
        }
    }

    /** *Resolve conversation* or *Unresolve conversation*, as on GitHub; while it runs, it says so. */
    private fun resolveButton(thread: ReviewThread): JComponent {
        val resolve = !thread.resolved
        val running = thread.id in changing
        val label = when {
            running && resolve -> message("comments.resolving")
            running -> message("comments.unresolving")
            resolve -> message("comments.resolve")
            else -> message("comments.unresolve")
        }
        return javax.swing.JButton(label).apply {
            isEnabled = !running
            showHelp(Help(
                message(if (resolve) "help.comments.resolve" else "help.comments.unresolve"),
                listOf(Help.gh(GhCommands.setThreadResolved(target.github, thread.id, resolve))),
            ))
            addActionListener { setResolved(thread, resolve) }
        }
    }

    /** Resolves [thread] on GitHub ([resolved] false: opens it again); it changes here once GitHub says so. */
    private fun setResolved(thread: ReviewThread, resolved: Boolean) {
        if (!changing.add(thread.id)) return
        val where = shownLocation(thread)
        preview.show(listOf(GhCommands.setThreadResolved(target.github, thread.id, resolved)))
        rebuild()
        StackFlows.setThreadResolved(project, target, thread.id, resolved, where) { outcome ->
            onEdt {
                changing.remove(thread.id)
                when (outcome) {
                    ResolveOutcome.Done -> {
                        val changed = threads?.map { if (it.id == thread.id) it.copy(resolved = resolved) else it }
                        threads = changed
                        kept += thread.id
                        changed?.let { showStatus(null, summary(it)) }
                        showBanner(message(if (resolved) "comments.banner.resolved" else "comments.banner.unresolved", where))
                        refilter()
                    }
                    is ResolveOutcome.Refused -> {
                        showBanner(message("comments.resolve.failed", where, outcome.error), EditorNotificationPanel.Status.Error)
                        rebuild()
                    }
                    ResolveOutcome.NotRun -> rebuild()
                }
            }
        }
    }

    /** A button that copies what [text] gives (the text and how the banner names it) and says "Copied" for a moment. */
    private fun copyButton(label: String, help: Help, text: () -> Pair<String, String>): JComponent =
        javax.swing.JButton(label).apply {
            showHelp(help)
            addActionListener {
                val (copied, what) = text()
                copy(copied, this, what)
            }
        }

    private fun codeBlock(lines: List<HunkLine>): JComponent {
        val view = CodeView(lines)
        return object : JBScrollPane(view, ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED) {
            // As tall as its lines, plus the scroll bar when a line is wider than the window.
            override fun getPreferredSize(): Dimension {
                val inner = view.preferredSize
                val bar = if (width > 0 && inner.width > viewport.width) horizontalScrollBar.preferredSize.height else 0
                return Dimension(JBUI.scale(MIN_CODE_WIDTH), inner.height + insets.top + insets.bottom + bar)
            }
        }.apply { border = IdeBorderFactory.createBorder() }
    }

    private fun linkRow(links: List<ActionLink>): JComponent = JPanel(HorizontalLayout(JBUI.scale(LINK_GAP))).apply {
        isOpaque = false
        links.forEach(::add)
    }

    private fun small(text: String): WrappingText = WrappingText(text, textFont = JBFont.small(), textColor = NamedColorUtil.getInactiveTextColor())

    // ---------------------------------------------------------------- copying

    /** Puts [text] on the clipboard, says what in the banner and, on [button], "Copied" for a moment. */
    private fun copy(text: String, button: AbstractButton?, what: String) {
        CopyPasteManager.getInstance().setContents(StringSelection(text))
        showBanner(message("comments.banner.copied", what))
        if (button == null) return
        // What it said before the first copy: a second click while it says "Copied" keeps it.
        val before = (button.getClientProperty(BEFORE_COPY) as? String) ?: button.text.also { button.putClientProperty(BEFORE_COPY, it) }
        button.text = message("checks.copied")
        val copies = ((button.getClientProperty(COPIES) as? Int) ?: 0) + 1
        button.putClientProperty(COPIES, copies)
        javax.swing.Timer(COPIED_MILLIS) {
            onEdt {
                if (button.getClientProperty(COPIES) != copies) return@onEdt
                button.text = before
                button.putClientProperty(BEFORE_COPY, null)
            }
        }.apply { isRepeats = false; start() }
    }

    private fun showBanner(text: String, status: EditorNotificationPanel.Status = EditorNotificationPanel.Status.Info) {
        shownBanner = text
        bannerHolder.removeAll()
        bannerHolder.add(InlineBanner(text, status).showCloseButton(false).apply {
            addAction(message("comments.banner.dismiss"), null) {
                shownBanner = null
                bannerHolder.removeAll()
                bannerHolder.revalidate()
                bannerHolder.repaint()
            }
        })
        bannerHolder.revalidate()
        bannerHolder.repaint()
    }

    private fun conversations(count: Int): String = message("comments.copied.conversations", count)

    // ---------------------------------------------------------------- helpers

    private fun selectedThread(): ReviewThread? = model.items.firstOrNull { it.id == selectedId }

    private fun locationOf(thread: ReviewThread): String = thread.path + (ReviewReport.lines(thread)?.let { ":$it" } ?: "")

    /** `path:3–4`, as the window shows it. */
    private fun shownLocation(thread: ReviewThread): String = thread.path + (ReviewReport.lines(thread)?.let { ":" + dashed(it) } ?: "")

    /** The first words of [thread] without their Markdown, or "Suggested change" when it only suggests one. */
    private fun openingOf(thread: ReviewThread): String = thread.comments.firstOrNull()?.let { comment ->
        ReviewReport.parts(comment.body).filterIsInstance<ReviewReport.BodyPart.Text>().firstOrNull()
            ?.text?.lineSequence()?.map(ReviewMarkdown::plain)?.firstOrNull { it.isNotBlank() }
    } ?: message("comments.suggestion")

    private fun dashed(lines: String): String = lines.replace('-', '–')

    private fun fileName(path: String): String = path.substringAfterLast('/')

    private fun iconOf(thread: ReviewThread): Icon = when {
        thread.resolved -> AllIcons.General.InspectionsOK
        thread.outdated -> AllIcons.Vcs.History
        else -> AllIcons.General.Balloon
    }

    /** The index of the row whose box is under [point], or null: the box is painted, so the click is found here. */
    private fun checkboxAt(point: Point): Int? {
        val index = list.locationToIndex(point).takeIf { it >= 0 } ?: return null
        val cell = list.getCellBounds(index, index)?.takeIf { it.contains(point) } ?: return null
        val component = list.cellRenderer.getListCellRendererComponent(list, model.getElementAt(index), index, false, false) as? JComponent ?: return null
        component.setBounds(0, 0, cell.width, cell.height)
        layOut(component)
        val box = UIUtil.findComponentOfType(component, JCheckBox::class.java) ?: return null
        val area = SwingUtilities.convertRectangle(box.parent, box.bounds, component).apply { grow(JBUI.scale(2), JBUI.scale(2)) }
        return index.takeIf { area.contains(point.x - cell.x, point.y - cell.y) }
    }

    private fun layOut(component: Component) {
        if (component !is Container) return
        component.doLayout()
        component.components.forEach(::layOut)
    }

    private fun texts(component: Component): List<String> = when (component) {
        is AbstractButton -> emptyList()
        is WrappingText -> listOf(component.text)
        is MarkdownView -> listOf(component.shownText)
        is CodeView -> listOf(component.text)
        is JLabel -> listOfNotNull(component.text?.takeIf { it.isNotBlank() })
        is Container -> component.components.flatMap(::texts)
        else -> emptyList()
    }

    private fun buttons(component: Component): List<AbstractButton> = when (component) {
        is AbstractButton -> listOf(component)
        is Container -> component.components.flatMap(::buttons)
        else -> emptyList()
    }

    // Only to touch its components, whatever dialog is open, and not after it closed.
    private fun onEdt(block: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({ if (!isDisposed) block() }, ModalityState.any())
    }

    /** The conversations on the left: each with its box, state, lines, first words and who wrote it, under a title per file. */
    private inner class ThreadRenderer : ListCellRenderer<ReviewThread> {
        override fun getListCellRendererComponent(list: JList<out ReviewThread>, value: ReviewThread, index: Int, selected: Boolean, focused: Boolean): Component {
            val foreground = UIUtil.getListForeground(selected, focused)
            val secondary = if (selected) foreground else NamedColorUtil.getInactiveTextColor()
            val first = value.comments.firstOrNull()
            val lines = ReviewReport.lines(value)?.let { "L" + dashed(it) } ?: message("comments.file.level")
            val opening = openingOf(value)
            val firstLine = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                isOpaque = false
                add(JBLabel(lines).apply { font = JBFont.small(); this.foreground = secondary }, BorderLayout.WEST)
                // What someone wrote: shown as text even when it starts with <html>.
                add(JBLabel(opening).apply { this.foreground = foreground; putClientProperty(HTML_DISABLE, true) }, BorderLayout.CENTER)
            }
            val replies = value.comments.size - 1
            val about = listOfNotNull(
                first?.author ?: message("review.thread.deleted.author"),
                message("comments.replies", replies),
                first?.createdAt?.let { ReviewReport.ago(it, now()) },
                message("comments.state.outdated").lowercase().takeIf { value.outdated },
            ).joinToString(" · ")
            val text = JPanel(VerticalLayout(JBUI.scale(1))).apply {
                isOpaque = false
                add(firstLine)
                add(JBLabel(about).apply { font = JBFont.small(); this.foreground = secondary })
            }
            val marks = JPanel(HorizontalLayout(JBUI.scale(4))).apply {
                isOpaque = false
                add(JBCheckBox().apply { isOpaque = false; isFocusable = false; isSelected = value.id in checked })
                add(JBLabel(iconOf(value)))
            }
            val row = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                isOpaque = true
                background = UIUtil.getListBackground(selected, focused)
                border = JBUI.Borders.empty(4, 8, 4, 10)
                add(marks, BorderLayout.WEST)
                add(text, BorderLayout.CENTER)
            }
            val firstOfFile = index == 0 || list.model.getElementAt(index - 1).path != value.path
            if (!firstOfFile) return row
            val count = (0 until list.model.size).count { list.model.getElementAt(it).path == value.path }
            val name = fileName(value.path)
            val title = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                isOpaque = false
                border = JBUI.Borders.empty(if (index == 0) 6 else 12, 10, 3, 10)
                add(JBLabel(name, FileTypeManager.getInstance().getFileTypeByFileName(name).icon, SwingConstants.LEADING).apply { font = JBFont.small().asBold() }, BorderLayout.WEST)
                add(JBLabel(value.path.substringBeforeLast('/', "")).apply { font = JBFont.small(); this.foreground = NamedColorUtil.getInactiveTextColor() }, BorderLayout.CENTER)
                add(JBLabel(count.toString()).apply { font = JBFont.small(); this.foreground = NamedColorUtil.getInactiveTextColor() }, BorderLayout.EAST)
            }
            return JPanel(BorderLayout()).apply {
                isOpaque = true
                background = UIUtil.getListBackground()
                add(title, BorderLayout.NORTH)
                add(row, BorderLayout.CENTER)
            }
        }
    }

    /** Who wrote a comment, as a round badge with the first letter of their name, in a colour of their own. */
    private class Avatar(private val name: String) : Icon {
        private val color = AVATAR_COLORS[Math.floorMod(name.hashCode(), AVATAR_COLORS.size)]

        override fun getIconWidth(): Int = JBUI.scale(AVATAR)
        override fun getIconHeight(): Int = JBUI.scale(AVATAR)

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as java.awt.Graphics2D
            try {
                g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                val size = iconWidth
                g2.color = color
                g2.fillOval(x, y, size, size)
                val letter = name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
                g2.font = JBFont.label().asBold().deriveFont(size * 0.5f)
                val metrics = g2.fontMetrics
                g2.color = Color.WHITE
                g2.drawString(letter, x + (size - metrics.stringWidth(letter)) / 2, y + (size - metrics.height) / 2 + metrics.ascent)
            } finally {
                g2.dispose()
            }
        }
    }

    /**
     * Code with the colours of the IDE's diff: each line with its number and `+`/`-`, the added and
     * removed ones on their background and the commented ones marked on the left. Selectable.
     */
    private class CodeView(private val lines: List<HunkLine>) : JBTextArea() {
        private val scheme = EditorColorsManager.getInstance().globalScheme
        private val added: Color? = scheme.getAttributes(DiffColors.DIFF_INSERTED)?.backgroundColor
        private val removed: Color? = scheme.getAttributes(DiffColors.DIFF_DELETED)?.backgroundColor

        init {
            isEditable = false
            lineWrap = false
            isOpaque = false
            font = Font(scheme.editorFontName, Font.PLAIN, JBFont.small().size)
            foreground = scheme.defaultForeground
            border = JBUI.Borders.empty(4, 0)
            val width = lines.maxOfOrNull { (it.newLine ?: it.oldLine)?.toString()?.length ?: 0 } ?: 0
            text = lines.joinToString("\n") { line ->
                val number = (line.newLine ?: line.oldLine)?.toString().orEmpty()
                " ${number.padStart(width)} ${line.prefix} ${line.text}"
            }
        }

        override fun paintComponent(g: Graphics) {
            g.color = scheme.defaultBackground
            g.fillRect(0, 0, width, height)
            lines.forEachIndexed { index, line ->
                val y = insets.top + index * rowHeight
                val color = when (line.kind) {
                    HunkKind.ADDED -> added
                    HunkKind.REMOVED -> removed
                    HunkKind.CONTEXT -> null
                }
                if (color != null) {
                    g.color = color
                    g.fillRect(0, y, width, rowHeight)
                }
                if (line.commented) {
                    g.color = StackColors.WARNING
                    g.fillRect(0, y, JBUI.scale(3), rowHeight)
                }
            }
            super.paintComponent(g)
        }
    }

    /** The right side, as wide as it is: comments wrap instead of widening the window. */
    private class Column : JPanel(VerticalLayout(JBUI.scale(8))), Scrollable {
        init {
            border = JBUI.Borders.empty(8, 12)
        }

        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
            if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width
        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }

    private enum class Filter(val key: String) { UNRESOLVED("unresolved"), RESOLVED("resolved"), ALL("all") }

    companion object {
        /** The windows open in a project, by pull request URL: one per pull request. */
        private val OPEN = Key.create<MutableMap<String, ReviewCommentsDialog>>("upstack.review.comments.open")

        /** The window of [target]'s pull request: the one already open, brought to the front, or a new one. On the EDT. */
        fun show(project: Project, target: PrTarget) {
            val open = project.getUserData(OPEN) ?: HashMap<String, ReviewCommentsDialog>().also { project.putUserData(OPEN, it) }
            open[target.url]?.takeUnless { it.isDisposed }?.let {
                it.toFront()
                return
            }
            val dialog = ReviewCommentsDialog(project, target)
            open[target.url] = dialog
            Disposer.register(dialog.disposable) { open.remove(target.url, dialog) }
            dialog.show()
        }

        private const val WIDTH = 1040
        private const val HEIGHT = 600
        private const val LIST_PROPORTION = 0.36f
        private const val SEARCH_WIDTH = 230
        private const val MIN_CODE_WIDTH = 80
        private const val LINK_GAP = 12
        private const val AVATAR = 22
        /** Swing's switch that makes a label show `<html>…` as text. */
        private const val HTML_DISABLE = "html.disable"
        private val AVATAR_COLORS = listOf(
            Color(0x4C8DF6), Color(0x3FA66B), Color(0xC4733B), Color(0xA45BC4), Color(0xD0546B), Color(0x2E9AA6), Color(0x7A7F8C),
        )
        private const val COPIED_MILLIS = 1500
        private const val TOGGLE = "upstack.comments.toggle"
        private const val BEFORE_COPY = "upstack.comments.beforeCopy"
        private const val COPIES = "upstack.comments.copies"
    }
}
