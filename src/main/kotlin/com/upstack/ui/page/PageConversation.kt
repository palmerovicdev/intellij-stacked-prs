package com.upstack.ui.page

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.stack.HunkKind
import com.upstack.stack.HunkLine
import com.upstack.stack.Named
import com.upstack.stack.PrComment
import com.upstack.stack.Reaction
import com.upstack.stack.ReviewComment
import com.upstack.stack.ReviewReport
import com.upstack.stack.ReviewState
import com.upstack.stack.ReviewThread
import com.upstack.stack.Subject
import com.upstack.stack.Task
import com.upstack.ui.kit.AgeLabel
import com.upstack.ui.kit.Chip
import com.upstack.ui.kit.Copying
import com.upstack.ui.kit.GrowingArea
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.WrapRow
import com.upstack.ui.kit.box
import com.upstack.ui.kit.codeBlock
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.onChange
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import java.awt.BorderLayout
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.time.Instant
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

/** What a conversation asks of where it is: the page of the pull request, or its changes ([ConversationWrites]). */
internal interface ConversationHost {
    val project: Project
    val target: Subject
    /** The address of the repository on GitHub. */
    val web: String

    fun now(): Instant
    fun avatar(login: String): Icon
    fun reply(threadId: String, area: JBTextArea)
    fun resolve(thread: ReviewThread, resolved: Boolean)
    /** The comments being written over, in their place. */
    val edits: CommentEdits
    fun react(id: String, content: String, add: Boolean)
    /** Takes the comment [id] away. */
    fun delete(kind: CommentKind, id: String)
    /** Hides the comment [id] for [reason]; null shows it again. */
    fun hide(id: String, reason: String?)
    /** What was asked of them and GitHub does not say yet. */
    val guesses: CommentGuesses
    /** Two texts, one next to the other. */
    fun compare(theirs: String, mine: String)

    /** What the issue or the pull request at [address] is, if it was read. */
    fun nameOf(address: String): Named?
    /** [body], the text of [id], with the checks that were ticked here and GitHub does not say yet. */
    fun shown(id: String, body: String): String
    /** Ticks [task] in the text of [id], or unticks it. */
    fun tick(kind: CommentKind, id: String, task: Task, checked: Boolean)
}

/** The comments, reviews and code conversations of a pull request, as its page on GitHub shows them. */
internal class PageConversation(private val page: ConversationHost) {

    /** *Write a reply*: kept while the page is open, so a refresh does not lose what is in it. */
    inner class Reply(threadId: String) : JPanel(BorderLayout(JBUI.scale(8), 0)) {
        val area = GrowingArea(message("page.reply.placeholder"))
        private val send = JButton(message("page.reply")).apply {
            isVisible = false
            showHelp(Help(message("help.page.reply"), listOf(Help.gh(GhCommands.replyToThread(page.target.github, threadId, "BODY")))))
            addActionListener { page.reply(threadId, area) }
        }

        init {
            isOpaque = false
            add(area, BorderLayout.CENTER)
            add(send, BorderLayout.EAST)
            // Later: Swing's text area breaks if it is measured before it has taken in the change it announces.
            area.onChange {
                SwingUtilities.invokeLater {
                    val some = area.text.isNotBlank()
                    if (send.isVisible != some) { send.isVisible = some; revalidate() }
                }
            }
            area.registerKeyboardAction({ if (send.isVisible && send.isEnabled) send.doClick() }, SUBMIT, WHEN_FOCUSED)
        }

        fun setBusy(busy: Boolean) {
            send.isEnabled = !busy
            area.isEditable = !busy
        }
    }

    /** The hidden ones that were opened here. */
    private val opened = HashSet<String>()

    /** [quote]: answers it with what it says. [more]: what else its menu has. */
    fun comment(comment: PrComment, author: String?, more: List<MenuItem> = emptyList(), pinned: Boolean = false, quote: () -> Unit): JComponent {
        val badges = listOfNotNull(
            if (pinned) Chip.status(message("issue.comment.pinned"), StackColors.CURRENT) else null,
            comment.review?.takeIf { it != ReviewState.COMMENTED }?.let { state ->
                Chip.status(message("page.review.state.${state.name.lowercase()}"), when (state) {
                    ReviewState.APPROVED -> StackColors.READY
                    ReviewState.CHANGES_REQUESTED -> StackColors.CLOSED
                    else -> StackColors.DRAFT
                })
            },
        )
        return box(entry(
            Entry(comment.id, comment.kind, comment.body, comment.url, comment.author, comment.bot, comment.association, comment.createdAt,
                comment.editedAt, comment.canEdit, comment.reactions, comment.hidden, comment.canDelete, comment.canHide),
            author, badges, emptyList(), quote, more = more,
        ))
    }

    /** [showDiff]: goes to its lines in the changes; null when it is there. */
    fun thread(
        thread: ReviewThread, author: String?, expanded: Boolean, work: ThreadWork?, reply: Reply, showDiff: (() -> Unit)?, toggle: () -> Unit,
    ): JComponent {
        val lines = ReviewReport.lines(thread)
        val head = ends(
            WrapRow(*listOfNotNull(
                textLink(thread.path, Help(message(if (expanded) "help.page.thread.collapse" else "help.page.thread.expand")),
                    if (expanded) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight, toggle),
                lines?.let { hint(message("page.thread.lines", it.replace('-', '–'))) },
                if (thread.resolved) Chip.status(message("comments.state.resolved"), StackColors.READY) else null,
                if (thread.outdated) Chip.status(message("comments.state.outdated"), StackColors.DRAFT) else null,
            ).toTypedArray<JComponent>()),
            showDiff?.let { show ->
                iconLink(AllIcons.Actions.Diff, message("comments.show.diff"), Help(message("help.page.thread.diff", thread.path),
                    listOf(Help.gh(GhCommands.prFiles(page.target.github, page.target.number))))) { show() }
            },
        )
        if (!expanded) return box(head)
        val content = column(head, gap = 10)
        val code = ReviewReport.excerpt(thread)
        if (code.isNotEmpty()) content.add(codeBlock(code))
        content.add(comments(thread, author, code, reply, resolveButton(thread, work)))
        return box(content)
    }

    /** *Resolve* or *Unresolve*, as on GitHub; while it runs, it says so. */
    fun resolveButton(thread: ReviewThread, work: ThreadWork?): JButton {
        val key = if (thread.resolved) "unresolve" else "resolve"
        return JButton(message(if (work == ThreadWork.RESOLVING) "page.$key.running" else "page.$key")).apply {
            isEnabled = work == null
            showHelp(Help(message("help.comments.$key"), listOf(Help.gh(GhCommands.setThreadResolved(page.target.github, thread.id, !thread.resolved)))))
            addActionListener { page.resolve(thread, !thread.resolved) }
        }
    }

    /**
     * What is said in a conversation, the box to answer it and, at its right, [resolve]: the same wherever it is shown.
     * [copy]: the link that copies one of its comments, where there is one.
     */
    fun comments(
        thread: ReviewThread, author: String?, code: List<HunkLine>, reply: Reply, resolve: JComponent, copy: (ReviewComment) -> JComponent? = { null },
    ): JComponent {
        val content = column(gap = 10)
        thread.comments.filter { it.id !in page.guesses.gone }.forEachIndexed { index, comment ->
            val view = entry(
                Entry(comment.id, CommentKind.CODE, comment.body, comment.url, comment.author, comment.author?.endsWith("[bot]") == true, comment.association,
                    comment.createdAt, comment.editedAt, comment.canEdit, comment.reactions, comment.hidden, comment.canDelete, comment.canHide),
                author, emptyList(), code, { appendQuote(reply.area, comment.body) }, copy(comment),
            )
            content.add(if (index == 0) view else JPanel(BorderLayout()).apply {
                isOpaque = false
                border = BorderFactory.createCompoundBorder(JBUI.Borders.emptyLeft(AVATAR / 2),
                    BorderFactory.createCompoundBorder(JBUI.Borders.customLine(JBColor.border(), 0, 2, 0, 0), JBUI.Borders.emptyLeft(14)))
                add(view, BorderLayout.CENTER)
            })
        }
        content.add(ends(reply, JPanel(BorderLayout()).apply { isOpaque = false; add(resolve, BorderLayout.NORTH) }))
        return content
    }

    /** What a comment on the pull request, a review and a comment on the code have in common. */
    private class Entry(
        val id: String, val kind: CommentKind, val body: String, val url: String, val author: String?, val bot: Boolean,
        val association: String?, val at: Instant?, val editedAt: Instant?, val canEdit: Boolean, val reactions: List<Reaction>,
        val hidden: String?, val canDelete: Boolean, val canHide: Boolean,
    )

    private fun entry(entry: Entry, prAuthor: String?, badges: List<JComponent>, code: List<HunkLine>, quote: () -> Unit, copy: JComponent? = null, more: List<MenuItem> = emptyList()): JComponent {
        val name = entry.author ?: message("review.thread.deleted.author")
        val who = WrapRow(textLabel(name, page.avatar(name)).apply { font = JBFont.label().asBold() }, AgeLabel(entry.at, page.now()))
        if (entry.editedAt != null) who.add(AgeLabel(entry.editedAt, page.now()) { message("page.comment.edited", it) })
        badges.forEach(who::add)
        val hidden = page.guesses.hidden(entry.id, entry.hidden)
        if (hidden != null) who.add(Chip.status(if (hidden.isEmpty()) message("page.comment.hidden.only") else message("page.comment.hidden", hidden), StackColors.DRAFT))
        val role = when {
            entry.bot -> message("page.role.bot")
            entry.author != null && entry.author == prAuthor -> message("page.role.author")
            entry.association in ROLES -> message("page.role.${entry.association!!.lowercase()}")
            else -> null
        }
        val end = row(*listOfNotNull(
            role?.let { Chip.status(it, StackColors.DRAFT) },
            copy,
            iconLink(AllIcons.Actions.More, message("page.more"), Help(message("help.page.more", name))) { showMenu(it, menu(entry, hidden != null, quote) + more) },
        ).toTypedArray<JComponent>())
        val content = column(ends(who, end))
        page.edits[entry.id]?.let { editor ->
            editor.onGitHub(InlineEditor.Text(null, entry.body))
            content.add(editor)
            return content
        }
        fun said() { body(entry, code).forEach(content::add); content.add(reactions(entry.id, entry.reactions)) }
        // What was hidden is read only by who asks for it.
        if (hidden == null || entry.id in opened) said()
        else content.add(textLink(message("page.comment.hidden.show"), Help(message("help.page.comment.hidden.show"))) {
            opened += entry.id
            content.remove(content.componentCount - 1)
            said()
            content.revalidate()
            content.repaint()
        })
        return content
    }

    /** The Markdown of a comment, and each change it suggests as a diff of the lines it is on. */
    private fun body(entry: Entry, code: List<HunkLine>): List<JComponent> = ReviewReport.parts(page.shown(entry.id, entry.body)).let { parts ->
        // In pieces, a check is not where it is in the whole text.
        val whole = parts.size == 1
        parts.flatMap { part -> when (part) {
            is ReviewReport.BodyPart.Text -> listOf(markdown(part.text, entry.kind, entry.id, entry.canEdit && whole))
            is ReviewReport.BodyPart.Suggestion -> {
                val removed = code.filter { it.commented }.map { HunkLine(HunkKind.REMOVED, it.newLine ?: it.oldLine, null, it.text) }
                listOf(hint(message("comments.suggestion")), codeBlock(removed + part.lines.map { HunkLine(HunkKind.ADDED, null, null, it) }))
            }
        } }
    }

    /** [text], all of what [id] says. [canTick]: its checks can be ticked where they are read. */
    fun markdown(text: String, kind: CommentKind, id: String, canTick: Boolean): MarkdownView =
        MarkdownView(text, page.web, page::nameOf, if (canTick) { task, checked -> page.tick(kind, id, task, checked) } else null)

    /** The reactions there are, each a click to add or take back one's own, and a face to pick another. */
    fun reactions(id: String, now: List<Reaction>): JComponent {
        val reactions = page.guesses.reactions(id, now)
        fun help(content: String, add: Boolean) = Help(message(if (add) "help.page.react.add" else "help.page.react.remove", Reaction.EMOJIS[content] ?: content),
            listOf(Help.gh(GhCommands.react(page.target.github, id, content, add))))
        val line = WrapRow()
        line.add(iconLink(SMILE, message("page.react"), Help(message("help.page.react"))) { anchor ->
            showMenu(anchor, Reaction.EMOJIS.map { (content, emoji) ->
                val add = reactions.none { it.content == content && it.mine }
                MenuItem("$emoji  " + message("page.reaction.${content.lowercase()}"), help(content, add)) { page.react(id, content, add) }
            })
        })
        reactions.forEach { reaction ->
            line.add(textLink("${reaction.emoji} ${reaction.count}", help(reaction.content, !reaction.mine)) { page.react(id, reaction.content, !reaction.mine) }
                .apply { if (reaction.mine) font = JBFont.label().asBold() })
        }
        return line
    }

    private fun menu(entry: Entry, hidden: Boolean, quote: () -> Unit): List<MenuItem> = listOfNotNull(
        MenuItem(message("page.menu.link"), Help(message("help.page.menu.link", entry.url)), AllIcons.Actions.Copy) { copy(entry.url) },
        MenuItem(message("page.menu.markdown"), Help(message("help.page.menu.markdown")), AllIcons.Actions.Copy) { copy(entry.body) },
        MenuItem(message("page.menu.quote"), Help(message("help.page.menu.quote")), AllIcons.General.Balloon, run = quote),
        if (entry.canEdit) MenuItem(message("page.menu.edit"), Help(message("help.page.menu.edit"),
            listOf(Help.gh(GhCommands.editComment(page.target.github, entry.kind, entry.id, "BODY")))), AllIcons.Actions.Edit) { page.edits.start(entry.kind, entry.id, entry.body) } else null,
        MenuItem(message("page.open.github"), Help(message("help.page.open", entry.url)), AllIcons.Ide.External_link_arrow) { BrowserUtil.browse(entry.url) },
        when {
            !entry.canHide -> null
            hidden -> MenuItem(message("page.menu.show"), Help(message("help.page.menu.show"), listOf(Help.gh(GhCommands.hideComment(page.target.github, entry.id, null)))),
                AllIcons.Actions.Show, section = "") { page.hide(entry.id, null) }
            else -> MenuItem(message("page.menu.hide"), Help(message("help.page.menu.hide")), AllIcons.Actions.ToggleVisibility, section = "", children = GhCommands.HIDE_REASONS.map { reason ->
                MenuItem(message("page.hide.${reason.lowercase()}"), Help(message("help.page.menu.hide.as"), listOf(Help.gh(GhCommands.hideComment(page.target.github, entry.id, reason))))) {
                    opened -= entry.id
                    page.hide(entry.id, reason)
                }
            }) {}
        },
        if (entry.canDelete) MenuItem(message("page.menu.delete"), Help(message("help.page.menu.delete"), listOf(Help.gh(GhCommands.deleteComment(page.target.github, entry.kind, entry.id)))),
            AllIcons.Actions.GC, section = if (entry.canHide) null else "") { if (confirmsDeleting()) page.delete(entry.kind, entry.id) } else null,
    )

    private fun confirmsDeleting(): Boolean = MessageDialogBuilder.yesNo(message("page.delete.title"), message("page.delete.text"))
        .yesText(message("page.delete.yes")).ask(page.project)

    private fun copy(text: String) = Copying.copy(text)

    companion object {
        const val AVATAR = 20
        private val ROLES = setOf("OWNER", "MEMBER", "COLLABORATOR", "CONTRIBUTOR", "FIRST_TIME_CONTRIBUTOR", "FIRST_TIMER")
        private val SMILE = AllIcons.General.Add

        /** ⌘↩ or Ctrl+Enter, as on GitHub. */
        val SUBMIT: KeyStroke get() = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,
            if (java.awt.GraphicsEnvironment.isHeadless()) InputEvent.CTRL_DOWN_MASK else Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx)
    }
}
