package com.upstack.ui.page

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFrame
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.actions.StackFlows
import com.upstack.gh.CommentKind
import com.upstack.gh.Environment
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.stack.IssueMemory
import com.upstack.stack.Named
import com.upstack.stack.PullRequestChanges
import com.upstack.stack.Reaction
import com.upstack.stack.References
import com.upstack.stack.ReviewThread
import com.upstack.stack.StackService
import com.upstack.stack.Subject
import com.upstack.stack.Task
import com.upstack.stack.WholeRead
import com.upstack.ui.kit.AgeLabel
import com.upstack.ui.kit.BannerSlot
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.PagePanel
import com.upstack.ui.kit.Slot
import com.upstack.ui.kit.box
import com.upstack.ui.kit.column
import com.upstack.ui.kit.componentsOf
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.keepingFocus
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.BorderLayout
import java.awt.Rectangle
import java.awt.event.HierarchyEvent
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/**
 * What the pages of a pull request and of an issue have in common, each in its editor tab: they read GitHub again every
 * [refreshMillis] while somebody looks at them, change only what is different, and say in one banner what went wrong.
 * Both have a title, a description, comments and a side, and both are written from here ([ConversationWrites]).
 */
internal abstract class GitHubPage(
    override val project: Project,
    private val subject: Subject,
    private val refreshMillis: Long,
    private val timeoutMillis: Long,
    private val loading: String,
) : JPanel(BorderLayout()), Disposable, ConversationHost {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    protected val runGh: suspend (List<String>) -> GhResult = { args ->
        GhReads.getInstance(project).read(PrFlows.workDirFor(StackService.getInstance(project), subject), args)
    }

    protected val writes: ConversationWrites = ConversationWrites(
        project, subject, redraw = { render(); repaint() },
        // Once it is done the page reads again, as whatever shows the same (PullRequestChanges).
        written = { afterRead += it },
        started = { showProblem(null) },
        refused = { title, error -> showProblem(message("page.write.failed", title, error)) },
        resolved = { thread, resolved -> resolved(thread, resolved) },
        otherEditor = { if (it == DESCRIPTION) descriptionEditor else null },
    )
    protected val conversation: PageConversation get() = writes.conversation

    /** What was accepted and is still shown as it was: what runs once the page says what GitHub has. */
    private val afterRead = ArrayList<() -> Unit>()

    /** When GitHub last said everything that is shown. */
    protected var readAt: Instant? = null
    /** When everything was last read; null after an error, or if it never was. What was remembered of a page that opens again has it. */
    protected var whole: WholeRead? = null
    /** Only some parts of the first read are there: the others say that they are being read. */
    protected var partial = false
        private set
    private var triedAt = System.nanoTime()
    private var failures = 0
    private var loadJob: Job? = null
    private var generation = 0
    protected var disposed = false
        private set

    /** While the title and the description are written over. */
    internal var descriptionEditor: InlineEditor? = null
        private set

    protected val headerSlot = Slot()
    protected val sideSlot = Slot()
    private val descriptionSlot = Slot()
    /** What is at the left over and under the side. */
    protected val top: JPanel = column(gap = 14)
    protected val bottom: JPanel = column(gap = 10)
    protected val page = PagePanel(top, sideSlot, bottom).apply { isVisible = false }
    protected val comments: CommentBox = CommentBox(writes.web, send = ::comment, toggle = ::toggleState) { if (!disposed) updateComments() }
    protected val banner = BannerSlot().apply { border = JBUI.Borders.empty(0, 12) }
    private val status = textLabel(loading).apply { font = JBFont.small() }

    internal var now: () -> Instant = Instant::now
    /** Somebody may be looking at it: its tab is shown and the IDE has the focus. Otherwise it is not read on its own. */
    internal var watched: () -> Boolean = { isShowing && ApplicationManager.getApplication().isActive }
    internal val statusText: String get() = status.text
    internal val isLoaded: Boolean get() = page.isVisible && !partial
    /** There is something to see, even if not everything was read. */
    internal val isShown: Boolean get() = page.isVisible
    /** What the banner says. */
    internal val problem: String? get() = banner.text
    internal val composerArea: JBTextArea get() = comments.composer.area

    // ---------------------------------------------------------------- what each page is

    /** A short question whose answer changes with almost anything of the page; null when there is no answer. */
    protected abstract suspend fun askPulse(): String?

    /**
     * Asks for everything, and says in [problems] what could not be read. What it returns takes the answers, if they are
     * still wanted. [all]: also what hardly changes. [part]: while there is nothing on screen, takes each answer as it comes,
     * without waiting for the slowest one.
     */
    protected abstract suspend fun read(all: Boolean, problems: MutableList<String>, part: (() -> Unit) -> Unit): () -> Unit

    /** What was read has to be there the next time it is opened. */
    protected abstract fun remember(at: Instant)

    /** Shows what there is. Nothing until something was read. */
    protected abstract fun render()

    /** Everything was read: the other tabs of the page can use it. */
    protected open fun afterRender() = Unit

    /** The title, the text and who wrote them, as GitHub has them now. */
    protected abstract val written: Written?
    /** What changes them. [body] null: it stays as it is, also when somebody else changed it meanwhile. */
    protected abstract fun textArgs(title: String, body: String?): List<String>
    /** Other ways to write the title and the description. */
    protected open fun otherWays(): JComponent? = null
    protected abstract fun commentArgs(body: String): List<String>
    /** What the other button of the comment box does. */
    protected abstract fun toggleState()
    protected abstract fun updateComments()
    /** The comments are seen, if they are in one of its tabs. */
    protected open fun showComments() = Unit
    protected open fun resolved(thread: ReviewThread, resolved: Boolean) = Unit
    /** The texts that may name others. */
    protected abstract fun texts(): List<String>

    // ---------------------------------------------------------------- the host of its conversations

    override val web: String get() = writes.web
    override val edits: CommentEdits get() = writes.edits
    override fun now(): Instant = now.invoke()
    override fun avatar(login: String): Icon = writes.avatar(login)
    override fun reply(threadId: String, area: JBTextArea) = writes.reply(threadId, area)
    override fun resolve(thread: ReviewThread, resolved: Boolean) = writes.resolve(thread, resolved)
    override fun react(id: String, content: String, add: Boolean) = writes.react(id, content, add)
    override fun nameOf(address: String): Named? = writes.nameOf(address)
    override fun shown(id: String, body: String): String = writes.shown(id, body)
    override fun tick(kind: CommentKind, id: String, task: Task, checked: Boolean) = writes.tick(kind, id, task, checked)
    override fun delete(kind: CommentKind, id: String) = writes.delete(kind, id)
    override fun hide(id: String, reason: String?) = writes.hide(id, reason)
    override val guesses: CommentGuesses get() = writes.guesses
    override fun compare(theirs: String, mine: String) = writes.compare(theirs, mine)

    // ---------------------------------------------------------------- its frame

    /** Puts [center] under the header and the banner, and *Refresh*, which reads everything and then runs [more], at the bottom. */
    protected fun lay(center: JComponent, reads: List<String>, more: () -> Unit = {}) {
        val refresh = JButton(message("checks.refresh")).apply {
            showHelp(Help(message("help.page.refresh", (REFRESH_MILLIS / 1000).toString()), reads))
            addActionListener { reload(all = true); more() }
        }
        add(JPanel(BorderLayout()).apply { add(headerSlot, BorderLayout.CENTER); add(banner, BorderLayout.SOUTH) }, BorderLayout.NORTH)
        add(center, BorderLayout.CENTER)
        add(ends(status, refresh).apply { border = JBUI.Borders.empty(2, 12) }, BorderLayout.SOUTH)
    }

    /** The page itself. Its scroll bar always there: coming and going it would change the width, and with it one column or two. */
    protected fun scrolled(): JComponent = JPanel(BorderLayout()).apply { add(scroll(page), BorderLayout.CENTER) }

    protected fun scroll(content: JComponent): JBScrollPane =
        JBScrollPane(content, ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply { border = JBUI.Borders.empty() }

    /** The last thing a page does when it is made: reads, and goes on reading while it is watched. */
    protected fun start() {
        val known = whole
        val at = readAt
        when {
            // It was closed a moment ago, and nothing was written since: it is as it was.
            known != null && at != null && known.writes == GhReads.getInstance(project).writes && isRecent(at) -> status.text = message("page.updated", clock(at))
            known?.pulse != null -> reload(short = true)
            else -> reload(all = true)
        }
        scope.launch {
            while (true) {
                delay(wait())
                // One that is still going is not started over: a slow answer would never arrive.
                if (watched() && loadJob?.isActive != true) reload(quiet = true)
            }
        }
        // Nobody looked at it meanwhile, so it was not read: now it is.
        addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) comeBack()
        }
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {
            override fun applicationActivated(ideFrame: IdeFrame) = comeBack()
        })
        PullRequestChanges.listen(project, this) { if (it == subject.url) reload() }
    }

    override fun dispose() {
        disposed = true
        generation++
        scope.cancel()
    }

    // ---------------------------------------------------------------- reading

    /** After an error, twice as long each time, up to five minutes. */
    private fun wait(): Long = (refreshMillis shl failures.coerceAtMost(5)).coerceAtMost(maxOf(refreshMillis, MOST_WAIT_MILLIS))

    private fun comeBack() {
        if (!disposed && watched() && loadJob?.isActive != true && System.nanoTime() - triedAt > TimeUnit.MILLISECONDS.toNanos(wait())) reload(quiet = true)
    }

    private fun isRecent(time: Instant): Boolean = Duration.between(time, now()).toMillis() in 0 until REFRESH_MILLIS

    private fun clock(time: Instant): String = TIME.format(time.atZone(ZoneId.systemDefault()))

    /** [quiet]: the one of every 30 seconds, which says nothing while it reads. [short]: only if the short question says that something changed. */
    protected fun reload(quiet: Boolean = false, all: Boolean = false, short: Boolean = quiet) {
        val version = ++generation
        loadJob?.cancel(null)
        if (!quiet) status.text = readAt?.let { message("page.again", clock(it)) } ?: loading
        triedAt = System.nanoTime()
        loadJob = scope.launch {
            var asked: String? = null
            val writes = GhReads.getInstance(project).writes
            if (short) {
                // Before the rest: what changes while it is read is seen the next time.
                asked = try { withTimeoutOrNull(timeoutMillis) { askPulse() } } catch (_: GhNotFoundException) { null }
                if (version != generation) return@launch
                // It does not see everything (a comment written again): every few minutes, whole anyway.
                val last = whole
                if (asked != null && last != null && asked == last.pulse && System.nanoTime() - last.at < TimeUnit.MILLISECONDS.toNanos(WHOLE_MILLIS)) {
                    failures = 0
                    whole = last.copy(writes = writes)
                    readAt = now()
                    remember(now())
                    status.text = message("page.updated", clock(now()))
                    refreshAges()
                    return@launch
                }
            }
            // Ahead of the rest, so the next time there is something to compare with; what it misses, the whole read of every few minutes sees.
            val question = if (short) null else async(start = CoroutineStart.UNDISPATCHED) {
                try { withTimeoutOrNull(timeoutMillis) { askPulse() } } catch (_: GhNotFoundException) { null }
            }
            val problems = mutableListOf<String>()
            val take = try {
                // One that never answers would stop the ones after it.
                withTimeout(timeoutMillis) { read(all, problems) { part -> if (version == generation && !disposed) { partial = true; part(); render() } } }
            } catch (_: GhNotFoundException) {
                problems += message("state.gh.missing")
                null
            } catch (_: TimeoutCancellationException) {
                problems += message("page.failed.timeout")
                null
            }
            if (version != generation) return@launch
            take?.invoke()
            val time = now()
            failures = if (problems.isEmpty()) 0 else failures + 1
            partial = false
            whole = if (problems.isEmpty()) WholeRead(asked, System.nanoTime(), writes) else null
            if (problems.isEmpty()) readAt = time
            remember(readAt ?: time)
            status.text = if (problems.isEmpty()) message("page.updated", clock(time))
            else message("page.failed", problems.first().lineSequence().first())
            status.toolTipText = if (problems.isEmpty()) null else Help(problems.joinToString("\n")).html
            status.icon = if (problems.isEmpty()) null else AllIcons.General.Warning
            if (problems.any { "gh auth login" in it }) offerLogIn()
            afterRead.toList().also { afterRead.clear() }.forEach { it() }
            render()
            afterRender()
            askNames()
            if (question != null) {
                val said = question.await()
                if (version != generation) return@launch
                whole = whole?.copy(pulse = said)
                remember(readAt ?: time)
            }
        }
    }

    protected fun refreshAges() {
        val time = now()
        componentsOf(this).filterIsInstance<AgeLabel>().forEach { it.refresh(time) }
    }

    /** What its texts name and is not known yet: the title and the state of each, to say them next to its number. */
    private suspend fun askNames() {
        val memory = IssueMemory.getInstance(project)
        val asked = texts().flatMap { References.of(it, web) }.distinct().filter { it.repo.host == subject.github.host && !memory.knows(it) }
        if (asked.isEmpty()) return
        val read = try { memory.reader(subject.github, runGh).names(asked) } catch (_: GhNotFoundException) { null } ?: return
        if (memory.keep(read) && !disposed) render()
    }

    // ---------------------------------------------------------------- the title and the description

    /** The card with the description, in its place of [top]. */
    protected fun descriptionCard(): JComponent = descriptionSlot

    /** What is shown of the title and the description: see [Written]. */
    protected fun showDescription() {
        val text = written ?: return
        val body = shown(text.id, text.body)
        descriptionSlot.show(listOf(text, descriptionEditor, writes.stamp(listOf(text.id to text.body)))) { description(text, body) }
    }

    private fun description(text: Written, body: String): JComponent {
        descriptionEditor?.let { editor ->
            editor.onGitHub(InlineEditor.Text(text.title, text.body))
            return box(editor)
        }
        val writer = text.author ?: message("review.thread.deleted.author")
        val who = if (text.editedAt != null) AgeLabel(text.editedAt, now()) { message("page.description.edited", text.editor ?: writer, it) }
        else AgeLabel(text.createdAt, now()) { message("page.description.written", writer, it) }
        return box(column(
            ends(who, if (text.canEdit) row(*listOfNotNull(descriptionMenu(), editLink()).toTypedArray()) else null),
            if (body.isBlank()) hint(message("page.description.none"))
            else conversation.markdown(body, text.kind, text.id, text.canEdit),
            conversation.reactions(text.id, text.reactions),
        ))
    }

    /** What else can be done with the description. */
    protected open fun descriptionMenu(): JComponent? = null

    protected fun editLink(): JComponent = iconLink(AllIcons.Actions.Edit, message("page.edit.pr"),
        Help(message("help.page.edit.pr"), listOf(Help.gh(textArgs("TITLE", "BODY"))))) { editDescription() }

    /** Writes over the title and the description in their place. */
    internal fun editDescription() {
        val text = written ?: return
        showComments()
        val editor = descriptionEditor ?: InlineEditor(web, text.title, text.body, { title, body -> textArgs(title, body.takeIf { it != text.body.trim() }) },
            onSave = { editor -> writes.save(DESCRIPTION, operation("description"), text.id, editor) { descriptionEditor = null } },
            onCancel = { descriptionEditor = null; render() }, compare = ::compare, other = otherWays(),
        ).also { descriptionEditor = it }
        render()
        editor.scrollRectToVisible(Rectangle(0, 0, editor.width, editor.height))
        editor.start()
    }

    // ---------------------------------------------------------------- writing

    /** What is not in a card can be asked again as soon as GitHub answers. */
    protected fun write(key: String, title: String, args: List<String>, done: () -> Unit = {}) =
        writes.write(key, title, args, holds = false, waits = key != STATE, done = done)

    /** Nothing that stops writing a comment is running. */
    protected val canComment: Boolean get() = !writes.isBusy(COMMENT) && !writes.isBusy(STATE)

    protected fun operation(key: String): String = message("op.page.$key", subject.number.toString())

    internal fun showProblem(text: String?) = if (text == null) banner.clear() else banner.show(text, EditorNotificationPanel.Status.Error)

    /** Without a session nothing can be read: what fixes it is to log in, not the error of gh. */
    private fun offerLogIn() {
        val host = Environment.loginHost(subject.github)
        banner.show(message("error.signed.out", host), EditorNotificationPanel.Status.Warning,
            BannerSlot.Option(message("action.log.in")) { if (StackFlows.logIn(project, host)) reload(all = true) })
    }

    private fun comment() {
        val sent = comments.composer.text
        write(COMMENT, operation("comment"), commentArgs(sent.trim())) { comments.composer.text = afterSending(comments.composer.text, sent) }
    }

    internal fun quote(body: String) {
        comments.composer.quote(body)
        comments.composer.scrollRectToVisible(Rectangle(0, 0, comments.composer.width, comments.composer.height))
    }

    internal companion object {
        const val REFRESH_MILLIS = 30_000L
        const val TIMEOUT_MILLIS = 60_000L
        private const val MOST_WAIT_MILLIS = 300_000L
        private const val WHOLE_MILLIS = 300_000L
        /** Closing, reopening, archiving and locking: one at a time, and never behind another write. */
        const val STATE = "state"
        const val COMMENT = "comment"
        const val DESCRIPTION = "description"
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}

/** The title of a pull request or an issue and the text under it, with who wrote them. [kind]: how that text is changed. */
internal data class Written(
    val kind: CommentKind, val id: String, val title: String, val body: String, val author: String?, val createdAt: Instant?,
    val editor: String?, val editedAt: Instant?, val canEdit: Boolean, val reactions: List<Reaction>,
)

/** Where a comment is written, with *Comment* and the button that closes what it is about, or opens it again. */
internal class CommentBox(repository: String, send: () -> Unit, toggle: () -> Unit, changed: () -> Unit) : JPanel(VerticalLayout(JBUI.scale(10))) {
    /** What the second button says and does. */
    class Toggle(val text: String, val help: Help)

    val composer = MarkdownComposer(message("page.compose.placeholder"), repository)
    private val sendButton = JButton(message("page.comment"))
    private val toggleButton = JButton()
    val isWritten: Boolean get() = composer.text.isNotBlank()

    init {
        isOpaque = false
        sendButton.addActionListener { send() }
        toggleButton.addActionListener { toggle() }
        // Later: Swing's text area breaks if it is measured before it has taken in the change it announces.
        composer.area.onChange { SwingUtilities.invokeLater(changed) }
        composer.area.registerKeyboardAction({ if (sendButton.isEnabled) sendButton.doClick() }, PageConversation.SUBMIT, WHEN_FOCUSED)
        add(composer)
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(row(toggleButton, sendButton), BorderLayout.EAST)
        })
    }

    /** [free]: nothing of it is running. [command]: what sending a comment runs. [toggle] null: there is no second button. */
    fun show(free: Boolean, command: List<String>, toggle: Toggle?) {
        sendButton.isEnabled = isWritten && free
        sendButton.showHelp(Help(message("help.page.comment"), listOf(Help.gh(command)), if (free && !isWritten) message("off.nothing.written") else null))
        composer.area.isEditable = free
        toggleButton.isVisible = toggle != null
        toggleButton.isEnabled = free
        if (toggle == null) return
        toggleButton.text = toggle.text
        toggleButton.showHelp(toggle.help)
    }
}

/** Cards one under another, each made again only when what it says changes. */
internal class CardList : JPanel(VerticalLayout(JBUI.scale(12))) {
    class Card(val id: String, val at: Instant?, val data: Any, val build: () -> JComponent)

    private val slots = LinkedHashMap<String, Slot>()
    /** The ids, in the order they are shown. */
    val shown: List<String> get() = slots.keys.toList()

    init { isOpaque = false }

    operator fun get(id: String): Slot? = slots[id]

    fun show(cards: List<Card>) {
        val before = slots.toMap()
        slots.clear()
        cards.forEach { slots[it.id] = before[it.id] ?: Slot() }
        val now = slots.values.toList()
        if (components.toList() != now) keepingFocus(this) {
            removeAll()
            now.forEach(::add)
        }
        cards.forEach { slots.getValue(it.id).show(it.data, it.build) }
    }
}
