package com.upstack.ui.page

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrFlows
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import com.upstack.stack.GhCall
import com.upstack.stack.IssueMemory
import com.upstack.stack.Named
import com.upstack.stack.Reaction
import com.upstack.stack.References
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewThread
import com.upstack.stack.Subject
import com.upstack.stack.Task
import com.upstack.stack.Tasks
import com.upstack.stack.Ticked
import com.upstack.stack.WriteOutcome
import com.upstack.stack.obj
import com.upstack.stack.parseJson
import com.upstack.stack.string
import com.upstack.ui.kit.AvatarCache
import com.upstack.ui.kit.Column
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.keepingFocus
import com.upstack.ui.kit.textLink
import kotlinx.serialization.json.JsonObject
import java.awt.BorderLayout
import java.awt.Dimension
import java.time.Instant
import javax.swing.Icon
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/** What is being done with a conversation now. */
internal enum class ThreadWork { REPLYING, RESOLVING }

/**
 * What is written from a view of a pull request: its page, its changes or its conversations. Replies with what is in them,
 * comments being written over and what is running. One at a time for each thing, until what GitHub has now was read.
 */
internal class ConversationWrites(
    override val project: Project,
    override val target: Subject,
    /** Something runs, or ended: what shows it is drawn again. */
    private val redraw: () -> Unit,
    /** GitHub took a change: what it is given runs once the conversations were read again. */
    private val written: (() -> Unit) -> Unit,
    /** Something is about to run. */
    private val started: (args: List<String>) -> Unit = {},
    /** GitHub refused it: says why. */
    private val refused: (title: String, error: String) -> Unit = { title, error -> Notifier.error(project, title, Notifier.html(error)) },
    /** A conversation was resolved, or opened again. */
    private val resolved: (ReviewThread, Boolean) -> Unit = { _, _ -> },
    /** false: [resolved] already shows it, and nothing is read again for it. */
    private val readsResolved: Boolean = true,
    /** What is being written over that is not a comment. */
    private val otherEditor: (key: String) -> InlineEditor? = { null },
) : ConversationHost {
    private val avatars = AvatarCache(PageConversation.AVATAR) { redraw() }
    private val busy = HashSet<String>()
    private val resolving = HashSet<String>()
    private val replies = HashMap<String, PageConversation.Reply>()
    override val edits = CommentEdits(this, redraw) { id, editor, done -> save(id, message("op.page.edit", target.number.toString()), id, editor, done) }
    override val guesses = CommentGuesses()
    val conversation = PageConversation(this)

    override val web: String = with(target.github) { "https://$host/$owner/$name" }
    override fun now(): Instant = Instant.now()
    override fun avatar(login: String): Icon = avatars.of(login, target.github.host)

    /** What runs now, or waits to be read again. */
    val running: Set<String> get() = busy.toSet()

    fun isBusy(key: String): Boolean = key in busy

    fun workOn(threadId: String): ThreadWork? = when (threadId) {
        in resolving -> ThreadWork.RESOLVING
        in busy -> ThreadWork.REPLYING
        else -> null
    }

    /** The box to answer [threadId], with what was being written in it. */
    fun replyOf(threadId: String): PageConversation.Reply =
        replies.getOrPut(threadId) { conversation.Reply(threadId) }.apply { setBusy(isBusy(threadId)) }

    /** Something is written to answer [threadId] and not sent. */
    fun hasDraft(threadId: String): Boolean = !replies[threadId]?.area?.text.isNullOrBlank()

    override fun reply(threadId: String, area: JBTextArea) {
        val sent = area.text
        write(threadId, message("op.page.reply", target.number.toString()), GhCommands.replyToThread(target.github, threadId, sent.trim())) {
            area.text = afterSending(area.text, sent)
        }
    }

    override fun resolve(thread: ReviewThread, resolved: Boolean) {
        if (isBusy(thread.id)) return
        val place = listOfNotNull(thread.path, ReviewReport.lines(thread)).joinToString(":")
        resolving += thread.id
        write(thread.id, message(if (resolved) "op.resolve.thread" else "op.unresolve.thread", place),
            GhCommands.setThreadResolved(target.github, thread.id, resolved), reads = readsResolved) { resolved(thread, resolved) }
    }

    override fun react(id: String, content: String, add: Boolean) =
        guessed("$id/$content", "react", GhCommands.react(target.github, id, content, add), guesses.reacted, id to content, add)

    override fun delete(kind: CommentKind, id: String) = guessed("$id/delete", "delete", GhCommands.deleteComment(target.github, kind, id), guesses.gone, id, true)

    override fun hide(id: String, reason: String?) =
        guessed("$id/hide", if (reason == null) "show" else "hide", GhCommands.hideComment(target.github, id, reason), guesses.hidden, id, reason?.lowercase()?.replace('_', ' '))

    /** What it does is seen at once, and goes back if GitHub refuses it. */
    private fun <K, V> guessed(key: String, operation: String, args: List<String>, all: MutableMap<K, V>, about: K, now: V) {
        if (isBusy(key)) return
        all[about] = now
        write(key, message("op.page.$operation", target.number.toString()), args, ended = { all -= about })
    }

    /** Everything that changes how the texts [all], by their id, are shown: what shows them is made again when it is another. */
    fun stamp(all: List<Pair<String, String>>): Any {
        val ids = all.map { it.first }
        return listOf(all.map { (id, body) -> shown(id, body) }, edits.among(ids), names, guesses.of(ids))
    }

    /**
     * Writes over the text [id] with what [editor] has, unless somebody changed it since it was read: then the editor says so,
     * and saving again does it. Nobody's text is lost without being seen.
     */
    fun save(key: String, title: String, id: String, editor: InlineEditor, done: () -> Unit) {
        val args = editor.args
        var other: InlineEditor.Text? = null
        write(key, title, GhCommands.textOf(target.github, id), then = { read ->
            val now = textIn(read.stdout)
            other = now?.takeUnless(editor::expects)
            if (other == null) listOf(GhCall(args)) else emptyList()
        }) { other?.let(editor::onGitHub) ?: done() }
    }

    /** Changes the text [id] with [change], which is given the one there is now. null from it: [lost]. [argsOf]: what writes it. */
    fun rewrite(id: String, title: String, argsOf: (String) -> List<String>, change: (String) -> String?, lost: () -> Unit) {
        var isLost = false
        write("$id/rewrite", title, GhCommands.textOf(target.github, id), then = { read ->
            val now = textIn(read.stdout)?.body
            val text = now?.let(change)
            isLost = text == null
            if (text == null || text == now) emptyList() else listOf(GhCall(argsOf(text)))
        }) { if (isLost) lost() }
    }

    override fun compare(theirs: String, mine: String) {
        val content = DiffContentFactory.getInstance()
        DiffManager.getInstance().showDiff(project, SimpleDiffRequest(message("page.compare.title", target.number.toString()),
            content.create(project, theirs), content.create(project, mine), message("page.compare.theirs"), message("page.compare.mine")))
    }

    // ---------------------------------------------------------------- checks

    /** The ones of a text that were ticked and GitHub does not say yet. The first [sent] are in the write that runs. */
    private class Ticks {
        val wanted = ArrayList<Pair<Task, Boolean>>()
        var sent = 0
        var lost = 0
    }
    private val ticks = HashMap<String, Ticks>()
    private val memory = IssueMemory.getInstance(project)
    /** Another number when what is known of the names in the texts changed. */
    val names: Int get() = memory.version

    override fun nameOf(address: String): Named? = References.parse(address)?.let(memory::named)

    override fun shown(id: String, body: String): String = ticks[id]?.let { change(body, synchronized(it) { it.wanted.toList() }).first } ?: body

    /** [body] with those checks changed, and how many of them are not in it any more. */
    private fun change(body: String, checks: List<Pair<Task, Boolean>>): Pair<String, Int> {
        var text = body
        val lost = checks.count { (task, checked) ->
            val ticked = Tasks.tick(text, task, checked)
            if (ticked is Ticked.Text) text = ticked.text
            ticked == Ticked.Lost
        }
        return text to lost
    }

    override fun tick(kind: CommentKind, id: String, task: Task, checked: Boolean) {
        val all = ticks.getOrPut(id, ::Ticks)
        synchronized(all) { all.wanted += task to checked }
        // Seen at once. The ones ticked while another write runs go together in one.
        if (isBusy("$id/$TICKS")) redraw() else send(kind, id, all)
    }

    /** The text is read right before changing it: what others wrote meanwhile stays. */
    private fun send(kind: CommentKind, id: String, all: Ticks) {
        var done = false
        write("$id/$TICKS", message("op.page.tick", target.number.toString()), GhCommands.textOf(target.github, id), then = { read ->
            val now = textIn(read.stdout)?.body
            // Without a text, it was deleted meanwhile: its checks are not there any more.
            val (text, lost) = synchronized(all) { all.sent = all.wanted.size; if (now == null) null to all.sent else change(now, all.wanted) }
            all.lost = lost
            if (text == null || text == now) emptyList() else listOf(GhCall(GhCommands.editComment(target.github, kind, id, text)))
        }, ended = {
            synchronized(all) { if (done && all.sent > 0) repeat(all.sent) { all.wanted.removeFirst() } else all.wanted.clear(); all.sent = 0 }
            if (all.wanted.isEmpty()) ticks -= id else ApplicationManager.getApplication().invokeLater({ send(kind, id, all) }, ModalityState.any())
        }) {
            done = true
            if (all.lost > 0) refused(message("op.page.tick", target.number.toString()), message("page.tick.lost", all.lost))
        }
    }

    private fun textIn(answer: String): InlineEditor.Text? =
        (parseJson(answer) as? JsonObject)?.obj("data")?.obj("node")?.let { node -> node.string("body")?.let { InlineEditor.Text(node.string("title"), it) } }

    /**
     * Runs [args] on GitHub. [key]: what cannot be asked again until it ends. With [holds], that is when what GitHub has
     * now was read: until then a card still shows what there was. What was written over always stays until it was read.
     * [waits]: for another write that runs; false for what closes or merges, which is refused instead.
     * [then]: what runs after it, made from what it answered. [reads] false: nothing is read again.
     * [done]: only when GitHub accepted it. [ended]: however it ended, once the same can be asked again.
     */
    fun write(key: String, title: String, args: List<String>, reads: Boolean = true, holds: Boolean = true, waits: Boolean = true,
        then: ((GhResult) -> List<GhCall>)? = null, ended: () -> Unit = {}, done: () -> Unit = {}) {
        if (!busy.add(key)) return
        val editor = edits[key] ?: otherEditor(key)
        editor?.setBusy(true)
        started(args)
        redraw()
        PrFlows.writeOnGitHub(project, target, title, args, waits = waits, then = then) { outcome ->
            ApplicationManager.getApplication().invokeLater({
                fun free() { busy -= key; resolving -= key; editor?.setBusy(false); ended(); redraw() }
                when (outcome) {
                    WriteOutcome.Done -> {
                        val waits = reads && (holds || editor != null)
                        if (editor == null) done()
                        if (!waits) free()
                        if (reads) written { if (editor != null) done(); if (waits) free() }
                    }
                    is WriteOutcome.Refused -> { refused(title, outcome.error); free() }
                    WriteOutcome.NotRun -> free()
                }
            }, ModalityState.any())
        }
    }
}

/** What was asked about comments and GitHub does not say yet: it is shown as if it did. */
internal class CommentGuesses {
    val gone = HashMap<String, Boolean>()
    /** Why each one is hidden now; null: it is not any more. */
    val hidden = HashMap<String, String?>()
    val reacted = HashMap<Pair<String, String>, Boolean>()

    fun hidden(id: String, now: String?): String? = if (id in hidden) hidden[id] else now

    fun reactions(id: String, now: List<Reaction>): List<Reaction> = Reaction.EMOJIS.keys.mapNotNull { content ->
        val one = now.firstOrNull { it.content == content }
        val add = reacted[id to content] ?: return@mapNotNull one
        if (add == (one?.mine == true)) return@mapNotNull one
        Reaction(content, (one?.count ?: 0) + if (add) 1 else -1, add).takeIf { it.count > 0 }
    }

    fun of(ids: Collection<String>): Any = listOf(gone.keys.filter { it in ids }, hidden.filterKeys { it in ids }, reacted.filterKeys { it.first in ids })
}

/** What the checks of a text are kept under, next to its identifier. */
private const val TICKS = "checks"

/** A conversation under its line, whole, to answer and resolve it there: as its box in the page of the pull request. */
internal class ConversationPopup(private val writes: ConversationWrites, threadId: String, private val showInThreads: (ReviewThread) -> Unit) : JPanel(BorderLayout()) {
    val id: String = threadId
    private val content = Column()
    private var shown: Any? = null
    private var popup: JBPopup? = null

    init {
        add(JBScrollPane(content, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
            border = JBUI.Borders.empty()
        }, BorderLayout.CENTER)
    }

    /** Shows [thread] as it is now, if it is other than before. null: it is not there any more. */
    fun show(thread: ReviewThread?) {
        if (thread == null) { popup?.cancel(); return }
        val work = writes.workOn(thread.id)
        val now = listOf(thread, work, writes.stamp(thread.comments.map { it.id to it.body }))
        if (shown == now) return
        shown = now
        val reply = writes.replyOf(thread.id)
        keepingFocus(content) {
            content.removeAll()
            content.add(writes.conversation.thread(thread, null, expanded = true, work, reply, showDiff = null) { popup?.cancel() })
            content.add(textLink(message("changes.conversation.threads"), Help(message("help.changes.conversation.threads"))) {
                popup?.cancel()
                showInThreads(thread)
            })
        }
    }

    override fun getPreferredSize(): Dimension {
        val width = JBUI.scale(WIDTH)
        // As tall as it is with that width: the text wraps.
        content.setSize(width, Short.MAX_VALUE.toInt())
        content.validate()
        return Dimension(width, content.preferredSize.height.coerceAtMost(JBUI.scale(HEIGHT)) + JBUI.scale(2))
    }

    fun popup(closed: () -> Unit): JBPopup = JBPopupFactory.getInstance().createComponentPopupBuilder(this, writes.replyOf(id).area)
        .setRequestFocus(true).setResizable(true).setMovable(true)
        .setCancelCallback { closed(); true }
        .createPopup().also { popup = it }

    private companion object {
        const val WIDTH = 620
        const val HEIGHT = 440
    }
}
