package com.upstack.ui.issues

import com.intellij.icons.AllIcons
import com.upstack.UpstackBundle.message
import com.upstack.gh.RepositoryCommands
import com.upstack.stack.Issue
import com.upstack.stack.IssueProject
import com.upstack.stack.IssueRead
import com.upstack.stack.IssueReader
import com.upstack.stack.ProjectPlace
import com.upstack.ui.kit.Choice
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.MenuItem
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.hint
import com.upstack.ui.kit.showMenu
import com.upstack.ui.kit.textLink
import com.upstack.ui.kit.webLink
import com.upstack.ui.page.gear
import com.upstack.ui.page.sideSection
import javax.swing.JComponent

/** The projects of GitHub an issue is in, and its column in each. They are read apart: the login needs a scope that `gh auth login` does not ask for. */
internal class IssueProjectsPart(private val page: IssueDetailPanel) {
    /** null: not read yet. */
    var places: List<ProjectPlace>? = null
        private set
    /** Why they could not be read. */
    var problem: String? = null
        private set

    private val repo get() = page.target.github
    /** What the side shows is made again when it changes. */
    val stamp: Any get() = listOf(places, problem)

    /** What the last read said; null: they were not asked for yet. */
    val last: IssueRead<List<ProjectPlace>>? get() = problem?.let { IssueRead.Failure(it) } ?: places?.let { IssueRead.Success(it) }

    suspend fun read(reader: IssueReader) = take(reader.one(RepositoryCommands.projectsOf(repo, page.target.number), ProjectPlace::all))

    fun take(read: IssueRead<List<ProjectPlace>>) {
        when (read) {
            is IssueRead.Success -> { places = read.value; problem = null }
            is IssueRead.Failure -> problem = read.message
        }
    }

    fun section(read: Issue): JComponent {
        val off = problem?.let { if (IssueProject.needsScope(it)) message("issue.projects.scope") else it.lineSequence().first() }
        val add = Help(message("help.issue.do.projects"), listOf(Help.gh(RepositoryCommands.addToProject(repo, "PROJECT", "ISSUE"))))
        return sideSection(message("page.side.projects"), if (read.can.edit && off == null) gear(message("page.side.projects"), add) { edit(read) } else null,
            places.orEmpty().map { place -> ends(webLink(place.project.title, place.project.url), if (!place.project.canUpdate) hint(place.column.orEmpty()) else {
                lateinit var link: JComponent
                link = textLink(place.column ?: message("issue.column.none"), Help(message("help.issue.column"), listOf(Help.gh(RepositoryCommands.setColumn(repo, "PROJECT", "ITEM", "FIELD", "COLUMN"))))) { columns(link, place) }
                link
            }) }, off ?: message(if (places == null) "issue.projects.reading" else "page.side.none"))
    }

    private fun columns(anchor: JComponent, place: ProjectPlace) = page.choose("projects") {
        // Where it is says nothing of where it can be.
        val project = page.properties.projects()?.firstOrNull { it.id == place.project.id } ?: place.project
        showMenu(anchor, columnItems(project, place))
    }

    internal fun columnItems(project: IssueProject, place: ProjectPlace): List<MenuItem> = project.columns?.let { (field, options) ->
        (options.map { it.id to it.name } + listOfNotNull(if (place.column == null) null else null to message("issue.column.none"))).map { (id, name) ->
            val args = RepositoryCommands.setColumn(repo, project.id, place.id, field, id)
            MenuItem(name, Help(message("help.issue.column"), listOf(Help.gh(args))), if (name == place.column) AllIcons.Actions.Checked else null, section = if (id == null) "" else null) {
                if (name != place.column) write(args) { all -> all.map { if (it.id == place.id) it.copy(column = name.takeIf { id != null }) else it } }
            }
        }
    }.orEmpty() + RepositoryCommands.leaveProject(repo, project.id, place.id).let { args ->
        MenuItem(message("issue.project.leave"), Help(message("help.issue.project.leave"), listOf(Help.gh(args))), AllIcons.Actions.Close, section = "") { write(args) { all -> all.filter { it.id != place.id } } }
    }

    /** Which ones it is in: the new ones are joined, and it leaves the others. */
    private fun edit(read: Issue) = page.choose("projects") {
        val all = page.properties.projects() ?: return@choose
        val now = places.orEmpty()
        // Two can have the same name: then it also says where it is.
        val named = all.filter { it.canUpdate }.groupBy { it.title }.flatMap { (title, some) -> some.map { (if (some.size == 1) title else "$title · ${it.url.substringAfter("//").substringAfter('/')}") to it } }.toMap()
        fun calls(chosen: Set<String>): List<List<String>> {
            val wanted = chosen.mapNotNull { named[it]?.id }.toSet()
            val left = named.values.map { it.id }.toSet() - wanted
            return (wanted - now.map { it.project.id }.toSet()).map { RepositoryCommands.addToProject(repo, it, read.row.id) } +
                now.filter { it.project.id in left }.map { RepositoryCommands.leaveProject(repo, it.project.id, it.id) }
        }
        val before = named.filterValues { one -> now.any { it.project.id == one.id } }.keys
        val chosen = page.properties.among(message("page.side.projects"), named.keys.map { Choice(it) }, before) { calls(it).firstOrNull().orEmpty() } ?: return@choose
        val calls = calls(chosen)
        if (calls.isNotEmpty()) page.writeProjects(calls) { }
    }

    private fun write(args: List<String>, change: (List<ProjectPlace>) -> List<ProjectPlace>) = page.writeProjects(listOf(args)) { places = places?.let(change) }
}
