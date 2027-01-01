package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.stack.Fate
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueTies
import com.upstack.stack.PublishedLayer
import com.upstack.stack.References
import com.upstack.stack.Rewrite
import com.upstack.stack.TemplateIssue
import com.upstack.stack.Tie
import com.upstack.stack.TiedIssue
import com.upstack.ui.kit.DotsIcon
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.StackColors
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.row
import com.upstack.ui.kit.showHelp
import com.upstack.ui.kit.textLabel
import com.upstack.ui.kit.textLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The issues of a publish: what closes each one, which is written in the descriptions of the pull requests. Nothing closes
 * them by itself.
 *
 * [layers]: the ones with a pull request after it, from the bottom. [published]: the ones that have it already. [fresh]: the
 * ones whose description is written now: what an issue that is added here is about.
 */
internal class PublishIssues(
    private val project: Project, private val own: GitHubRepo, private val layers: List<String>, private val published: List<PublishedLayer>,
    private val fresh: List<String>, known: List<TiedIssue>, owner: Disposable,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())
    private val ties = IssueTies(own)
    private val rows = column(gap = 4)
    private var asking: Job? = null
    private val listeners = mutableListOf<() -> Unit>()

    var all: List<TiedIssue> = known
        private set
    private val top: String get() = layers.last()
    /** The pull requests that say something else of their issues now. */
    val rewrites: List<Rewrite> get() = Rewrite.of(published, all, top)
    val component: JComponent = column(rows, row(textLink(message("publish.issues.add"), Help(message("help.publish.issues.add")), AllIcons.General.Add) { add() }), gap = 4)

    init {
        Disposer.register(owner) { scope.cancel(null) }
        show()
    }

    fun onChange(listener: () -> Unit) { listeners += listener }

    /** [body] with what is said of the issues in the pull request of [branch]. */
    fun written(branch: String, body: String): String = ties.written(body, all, branch, top)

    /** What a template says of the first issue that [branch] is for. */
    fun issueOf(branch: String): TemplateIssue? = all.firstNotNullOfOrNull { issue ->
        issue.tie(branch, top)?.let { TemplateIssue(ties.name(issue.reference), issue.title, "${it.word} ${ties.name(issue.reference)}") }
    }

    internal fun choose(url: String, fate: Fate) {
        all = all.map { if (it.url == url) it.copy(fate = fate) else it }
        show()
        listeners.forEach { it() }
    }

    internal fun fates(issue: TiedIssue): List<Fate> = buildList {
        if (layers.size > 1 || issue.fate == Fate.WithStack) add(Fate.WithStack)
        // The top one first, as in the list of layers.
        layers.asReversed().filter { it in fresh || published.any { one -> one.branch == it } }.forEach { add(Fate.WithLayer(it)) }
        add(Fate.PartOf)
        add(Fate.Nothing)
    }

    private fun textOf(fate: Fate): String = when (fate) {
        Fate.WithStack -> message("publish.issues.stack")
        is Fate.WithLayer -> message("publish.issues.layer", fate.branch)
        Fate.PartOf -> message("publish.issues.part")
        Fate.Nothing -> message("publish.issues.nothing")
    }

    private fun show() {
        rows.removeAll()
        rows.isVisible = all.isNotEmpty()
        all.forEach { issue ->
            val combo = ComboBox(fates(issue).toTypedArray()).apply {
                renderer = textListCellRenderer("") { textOf(it) }
                selectedItem = issue.fate
                accessibleContext.accessibleName = message("publish.issues.fate", ties.name(issue.reference))
                showHelp(Help(message("help.publish.issues"), listOf("gh pr edit PR --body \"… ${Tie.CLOSES.word} ${ties.name(issue.reference)}\"")))
                addActionListener { (selectedItem as? Fate)?.takeIf { it != issue.fate }?.let { choose(issue.url, it) } }
            }
            rows.add(ends(textLabel("${ties.name(issue.reference)} ${issue.title}", StartedIcon), combo))
        }
        (component as JPanel).revalidate()
        component.repaint()
    }

    private fun add() {
        if (asking?.isActive == true) return
        asking = scope.launch {
            val properties = IssueProperties(project, own) { Notifier.error(project, message("publish.issues.add"), Notifier.html(it)) }
            val one = properties.issues(message("issue.pick.title"), single = true, except = all.mapTo(HashSet()) { it.url }, commandOf = null)?.single() ?: return@launch
            val reference = References.parse(one.url) ?: return@launch
            all = all + TiedIssue(one.id, one.url, one.title, reference, if (layers.size > 1) Fate.WithStack else Fate.WithLayer(top), fresh.ifEmpty { layers })
            show()
            listeners.forEach { it() }
        }
    }

    private companion object { val StartedIcon = DotsIcon(StackColors.READY) }
}
