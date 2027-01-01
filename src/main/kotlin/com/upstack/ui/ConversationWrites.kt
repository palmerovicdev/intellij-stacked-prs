package com.upstack.ui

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
import com.upstack.actions.PrTarget
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCommands
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewThread
import com.upstack.stack.WriteOutcome
import java.awt.BorderLayout
import java.awt.Dimension
import java.time.Instant
import javax.swing.Icon
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/**
 * What is answered, resolved or changed in the conversations of [target] out of its page: in its changes and in the list
 * of its conversations. What is being written is kept while the view is open.
 */
internal class ConversationWrites(
    private val project: Project,
    override val target: PrTarget,
    /** Something runs, or ended: what shows it is drawn again. */
    private val redraw: () -> Unit,
    /** GitHub took a change: reads the conversations again and then runs what it is given. */
    private val written: (() -> Unit) -> Unit,
) : ConversationHost {
    private val avatars = AvatarCache(PageConversation.AVATAR) { redraw() }
    private val busy = HashSet<String>()
    private val replies = HashMap<String, PageConversation.Reply>()
    override val edits = CommentEdits(this, redraw) { id, args, done -> write(id, message("op.page.edit", target.number.toString()), args, done) }
    val conversation = PageConversation(this)

    override val web: String = with(target.github) { "https://$host/$owner/$name" }
    override fun now(): Instant = Instant.now()
    override fun avatar(login: String): Icon = avatars.of(login, target.github.host)

    fun isBusy(threadId: String): Boolean = threadId in busy

    /** The box to answer [threadId], with what was being written in it. */
    fun replyOf(threadId: String): PageConversation.Reply =
        replies.getOrPut(threadId) { conversation.Reply(threadId) }.apply { setBusy(isBusy(threadId)) }

    override fun reply(threadId: String, area: JBTextArea) {
        val sent = area.text
        write(threadId, message("op.page.reply", target.number.toString()), GhCommands.replyToThread(target.github, threadId, sent.trim())) {
            area.text = afterSending(area.text, sent)
        }
    }

    override fun resolve(thread: ReviewThread, resolved: Boolean) {
        val place = listOfNotNull(thread.path, ReviewReport.lines(thread)).joinToString(":")
        write(thread.id, message(if (resolved) "op.resolve.thread" else "op.unresolve.thread", place), GhCommands.setThreadResolved(target.github, thread.id, resolved))
    }

    override fun react(id: String, content: String, add: Boolean) =
        write("$id/$content", message("op.page.react", target.number.toString()), GhCommands.react(target.github, id, content, add))

    /** [key]: what cannot be asked again until it ends, which is when what GitHub has now was read. */
    private fun write(key: String, title: String, args: List<String>, done: () -> Unit = {}) {
        if (!busy.add(key)) return
        edits[key]?.setBusy(true)
        redraw()
        StackFlows.writeOnGitHub(project, target, title, args) { outcome ->
            ApplicationManager.getApplication().invokeLater({
                fun free() { busy -= key; edits[key]?.setBusy(false); redraw() }
                when (outcome) {
                    WriteOutcome.Done -> {
                        done()
                        target.onListChanged?.invoke()
                        written(::free)
                    }
                    is WriteOutcome.Refused -> { Notifier.error(project, title, Notifier.html(outcome.error)); free() }
                    WriteOutcome.NotRun -> free()
                }
            }, ModalityState.any())
        }
    }
}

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
        val now = Triple(thread, writes.isBusy(thread.id), writes.edits.among(thread.comments.map { it.id }))
        if (shown == now) return
        shown = now
        val reply = writes.replyOf(thread.id)
        keepingFocus(content) {
            content.removeAll()
            content.add(writes.conversation.thread(thread, null, expanded = true, now.second, reply, showDiff = null) { popup?.cancel() })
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
