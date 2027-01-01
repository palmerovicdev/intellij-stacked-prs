package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.stack.FilterValue
import com.upstack.stack.IssueGroup
import com.upstack.stack.IssueSearch
import com.upstack.stack.IssueView
import com.upstack.stack.SavedView
import com.upstack.ui.kit.ChoiceButton
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.FilterChip
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.filterBar
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.showMenu
import java.awt.BorderLayout
import java.time.LocalDate
import javax.swing.ButtonGroup
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/** What the filters need of the list they are for. */
internal interface IssueFiltersHost {
    val text: String
    val view: IssueView
    val group: IssueGroup
    /** The groups there are for what is loaded. */
    val groups: List<IssueGroup>
    val saved: List<SavedView>
    val hasStatuses: Boolean
    /** Asks for the values of the filter [name], and says them once they are known. */
    fun values(name: String, then: (List<FilterValue>) -> Unit)
    /** Looks for [text], in another view if it says so. */
    fun look(text: String, view: IssueView = this.view, group: IssueGroup = this.group)
    /** Leaves [text] in the search to go on writing it. */
    fun write(text: String)
    fun save()
    fun forget(view: SavedView)
    fun copySearch()
    /** Opens the labels of the repository, or its milestones. */
    fun manage(labels: Boolean)
    val search: String
}

/**
 * The filters over the list of issues. None of them keeps anything: each one shows what the search says of it, and
 * choosing writes it there. So whatever is written by hand, chosen here or opened from a view is always the same thing.
 */
internal class IssueFilters(private val host: IssueFiltersHost) {
    /** A value of a filter, by the word it writes; null: any. */
    private class Option(val word: String?, val text: String, val icon: Icon) {
        override fun equals(other: Any?) = other is Option && other.word == word
        override fun hashCode() = word.hashCode()
        override fun toString() = text
    }

    /** A filter with its chip: [any] is its name when nothing is chosen. */
    private inner class Chosen(val name: String, val any: String, val icon: Icon, private val none: String?) {
        val chip = FilterChip<Option>({ it.icon to if (it.word == null) any else it.text }, { if (it.word == null) message(if (name == "sort") "issues.sort.default" else "issues.filter.any") else it.text })
        private val fixed = listOf(Option(null, any, icon)) + listOfNotNull(none?.let { Option("no:$name", it, icon) })
        private var options = fixed

        init {
            chip.showHelp(Help(message("help.issues.filter.chip"), listOf("$name:")))
            chip.accessibleContext.accessibleName = any
            chip.onPress = { host.values(name) { all -> offer(all); chip.openList() } }
            chip.addActionListener { chip.selectedItem?.let { host.look(IssueSearch.with(host.text, name, it.word)) } }
            show()
        }

        fun offer(all: List<FilterValue>) {
            // What a label says of itself is not its name.
            options = fixed + all.map { Option(IssueSearch.word(name, it.value), if (name == "sort" || it.value == "@me") it.about else it.value, if (it.color.isEmpty()) icon else DotsIcon.forLabel(it.color)) }
            show()
        }

        /** What the search says now, also when it is not among the ones of the repository. */
        fun show() {
            // `label:`, still without its value, chooses nothing.
            val words = IssueSearch.wordsOf(host.text, name).filter { IssueSearch.valueOf(it).isNotEmpty() }
            val word = words.firstOrNull()
            val known = options.firstOrNull { it.word.equals(word, ignoreCase = true) }
            val text = (known?.text ?: IssueSearch.valueOf(word.orEmpty())) + if (words.size > 1) " +${words.size - 1}" else ""
            val now = Option(known?.word ?: word, text, known?.icon ?: icon)
            chip.show(if (known == null) options + now else options.map { if (it == known) now else it }, now)
        }
    }

    private val open = ChoiceButton(message("issues.open"), true).apply { showHelp(Help(message("help.issues.open.all"))) }
    private val closed = ChoiceButton(message("issues.closed")).apply { showHelp(Help(message("help.issues.closed.all"))) }
    private val choices = ButtonGroup().apply { add(open); add(closed) }
    private val views = FilterChip<String>({ AllIcons.Actions.ListFiles to it })
    private val more = FilterChip<String>({ AllIcons.Actions.More to it })
    private val order = Chosen("sort", message("issues.filter.sort"), AllIcons.ObjectBrowser.Sorted, null)
    private val groups = FilterChip<IssueGroup>({ AllIcons.Actions.GroupBy to if (it == IssueGroup.OFF) message("issues.group") else it.text }, { it.text })
    private val chosen = listOf(
        Chosen("author", message("issues.filter.author"), AllIcons.General.User, null),
        Chosen("assignee", message("issues.filter.assignee"), AllIcons.General.User, message("issues.view.unassigned")),
        Chosen("label", message("issues.filter.label"), AllIcons.General.Filter, message("issues.filter.no.label")),
        Chosen("type", message("issues.filter.type"), AllIcons.General.Filter, message("issues.filter.no.type")),
        Chosen("status", message("issues.filter.status"), AllIcons.General.Filter, message("issues.filter.no.status")),
        Chosen("milestone", message("issues.filter.milestone"), AllIcons.General.Filter, message("issues.filter.no.milestone")),
    )

    /** The row scrolls in a narrow window; *More* has every filter and is always in sight. */
    val bar: JComponent = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(filterBar(open, closed, views, *chosen.map { it.chip }.toTypedArray(), order.chip, groups), BorderLayout.CENTER)
        add(more.apply { border = JBUI.Borders.empty(0, 6) }, BorderLayout.EAST)
    }

    init {
        open.addActionListener { host.look(host.text, IssueView.OPEN) }
        closed.addActionListener { host.look(host.text, IssueView.CLOSED) }
        views.onPress = { showMenu(views, viewItems()) }
        views.showHelp(Help(message("help.issues.views")))
        more.onPress = { showMenu(more, moreItems()) }
        more.showHelp(Help(message("help.issues.filter.more")))
        order.chip.onPress = { order.offer(ORDERS.map { FilterValue(it, message("issues.sort.$it")) }); order.chip.openList() }
        groups.onPress = { showGroups(); groups.openList() }
        groups.showHelp(Help(message("help.issues.group")))
        groups.addActionListener { groups.selectedItem?.let { host.look(host.text, group = it) } }
        order.offer(ORDERS.map { FilterValue(it, message("issues.sort.$it")) })
        show()
    }

    fun count(openOnes: Int?, closedOnes: Int?) {
        open.text = message("issues.open") + openOnes?.let { " $it" }.orEmpty()
        closed.text = message("issues.closed") + closedOnes?.let { " $it" }.orEmpty()
    }

    /** Shows what the search, the view and the group are now. */
    fun show() {
        (chosen + order).forEach { it.show() }
        for (one in chosen) if (one.name == "type" || one.name == "status") one.chip.isVisible = host.hasStatuses
        when (host.view) {
            IssueView.OPEN -> open.isSelected = true
            IssueView.CLOSED -> closed.isSelected = true
            else -> choices.clearSelection()
        }
        val saved = now()
        // *Open* and *Closed* already say it at their side.
        val name = saved?.name ?: if (host.view == IssueView.OPEN || host.view == IssueView.CLOSED) message("issues.views") else nameOf(host.view)
        views.show(listOf(name), name)
        val some = moreWords().count { it in IssueSearch.words(host.text) }
        val text = message("issues.filter.more") + if (some > 0) " $some" else ""
        more.show(listOf(text), text)
        showGroups()
    }

    private fun showGroups() = groups.show((host.groups + host.group).distinct(), host.group)

    private fun now(): SavedView? = host.saved.firstOrNull { it.view == host.view && it.text.trim() == host.text.trim() && it.group == host.group }

    internal fun viewItems(): List<MenuItem> = buildList {
        val now = now()
        for ((at, view) in IssueView.entries.filter { host.hasStatuses || !it.needsStatuses }.withIndex()) {
            add(MenuItem(nameOf(view), Help(message("help.issues.view"), listOf(view.words)), check(now == null && view == host.view),
                section = message("issues.views").takeIf { at == 0 }) { host.look(host.text, view) })
        }
        for ((at, one) in host.saved.withIndex()) {
            add(MenuItem(one.name, Help(message("help.issues.view"), listOf("${one.view.words} ${one.text}".trim())), check(one == now),
                section = message("issues.views.saved").takeIf { at == 0 }) { host.look(one.text, one.view, one.group) })
        }
        add(MenuItem(message("issues.view.save"), Help(message("help.issues.view.save")), AllIcons.General.Add, section = "") { host.save() })
        add(MenuItem(message("issues.view.copy"), Help(message("help.issues.view.copy"), listOf(host.search)), AllIcons.Actions.Copy) { host.copySearch() })
        if (host.saved.isNotEmpty()) add(MenuItem(message("issues.view.forget"), Help(message("help.issues.view.forget")), AllIcons.General.Remove,
            children = host.saved.map { one -> MenuItem(one.name, Help(message("help.issues.view.forget"))) { host.forget(one) } }) {})
    }

    private fun check(on: Boolean): Icon? = if (on) AllIcons.Actions.Checked else null

    private fun moreWords(): List<String> = MORE.flatMap { (name, values) -> values.map { IssueSearch.word(name, it) } }

    /** Every other filter there is: the ones with a few values, with them; the rest are written, and the search completes them. */
    internal fun moreItems(): List<MenuItem> = buildList {
        val words = IssueSearch.words(host.text)
        fun word(word: String, text: String, view: IssueView = host.view) =
            MenuItem(text, Help(message("help.issues.filter.word"), listOf(word)), check(word in words)) {
                // An issue is closed for one reason.
                host.look(if (word.startsWith("reason:")) IssueSearch.with(host.text, "reason", word.takeIf { it !in words }) else IssueSearch.toggled(host.text, word), view)
            }
        for ((at, one) in MORE.entries.withIndex()) {
            val (name, values) = one
            // Only a closed one has a reason.
            val view = if (name == "reason" && host.view == IssueView.OPEN) IssueView.CLOSED else host.view
            add(MenuItem(message("issues.filter.name.$name"), Help(message("issues.filter.about.$name")), section = message("issues.filter.section.choose").takeIf { at == 0 },
                children = values.map { word(IssueSearch.word(name, it), message("issues.filter.$name.$it"), view) }) {})
        }
        for (name in DATES) add(MenuItem(message("issues.filter.name.$name"), Help(message("issues.filter.about.$name")), children =
            IssueSearch.dates(LocalDate.now()).map { date ->
                val word = IssueSearch.word(name, date.value)
                MenuItem(message("issues.date.${date.about}"), Help(message("help.issues.filter.word"), listOf(word)), check(word in words)) { host.look(IssueSearch.with(host.text, name, word.takeIf { it !in words })) }
            } + MenuItem(message("issues.filter.write"), Help(message("help.issues.filter.write"), listOf("$name:"))) { start(name) }) {})
        for ((at, name) in WRITTEN.withIndex()) add(MenuItem(message("issues.filter.name.$name"), Help(message("help.issues.filter.write"), listOf("$name:")),
            section = message("issues.filter.section.write").takeIf { at == 0 }) { start(name) })
        for (labels in listOf(true, false)) add(MenuItem(message(if (labels) "issues.manage.labels" else "issues.manage.milestones"), Help(message(if (labels) "help.issues.manage.labels" else "help.issues.manage.milestones")),
            AllIcons.General.Settings, section = message("issues.manage").takeIf { labels }) { host.manage(labels) })
        if (host.text.isNotBlank()) add(MenuItem(message("issues.clear"), Help(message("help.issues.clear")), AllIcons.Actions.GC, section = "") { host.look("") })
    }

    private fun start(name: String) = host.write((host.text.trim() + " $name" + if (name == "field") "." else ":").trim())

    companion object {
        fun nameOf(view: IssueView): String = message("issues.view.${view.name.lowercase()}")

        private val ORDERS = listOf("created-desc", "created-asc", "updated-desc", "updated-asc", "comments-desc", "reactions-desc", "interactions-desc", "relevance")
        private val MORE = linkedMapOf(
            "has" to listOf("label", "milestone", "assignee", "type", "project", "parent-issue", "sub-issue", "blocked-by", "blocking"),
            "no" to listOf("project", "parent-issue", "sub-issue", "blocked-by"),
            "is" to listOf("blocked", "blocking", "locked", "unlocked"),
            "linked" to listOf("pr"),
            "reason" to listOf("completed", "not-planned", "duplicate"),
            "in" to listOf("title", "body", "comments"),
        )
        private val DATES = listOf("created", "updated", "closed")
        private val WRITTEN = listOf("mentions", "commenter", "involves", "team", "project", "field", "parent-issue", "sub-issue", "blocked-by", "blocking", "comments", "reactions", "interactions", "category")
    }
}
