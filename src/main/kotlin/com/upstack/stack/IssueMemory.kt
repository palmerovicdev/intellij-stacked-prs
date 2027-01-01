package com.upstack.stack

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.gh.GhResult
import kotlinx.coroutines.CoroutineScope
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * What was read of the issues while the project is open: opening one again shows it at once, and reads GitHub behind. And
 * what the numbers that the texts name are ([Named]).
 */
@Service(Service.Level.PROJECT)
internal class IssueMemory(val scope: CoroutineScope) {
    /** [whole] null: something could not be read, or changed since. [projects] null: they were not asked for. */
    data class Page(val issue: Issue, val readAt: Instant, val whole: WholeRead? = null, val projects: IssueRead<List<ProjectPlace>>? = null)
    private class Kept(val named: Named, val at: Long)

    private val pages = object : LinkedHashMap<String, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Page>): Boolean = size > PAGES
    }
    private val names = HashMap<Reference, Kept>()
    private val servers = HashMap<String, Extended>()

    /** Another number when what is known of some name changed: what shows them is made again. */
    @Volatile
    var version = 0
        private set

    @Synchronized
    fun page(url: String): Page? = pages[url]

    @Synchronized
    fun keep(url: String, page: Page) {
        pages[url] = page
        val row = page.issue.row
        References.parse(url)?.let { keep(mapOf(it to Named.AnIssue(row.title, row.url, row.state, row.id))) }
    }

    /** It was changed from here: the next time its page opens, it is read whole. */
    @Synchronized
    fun changed(url: String) { pages[url]?.let { pages[url] = it.copy(whole = null) } }

    /** It is not there any more. */
    @Synchronized
    fun forget(url: String) {
        pages.remove(url)
        References.parse(url)?.let(names::remove)
    }

    @Synchronized
    fun named(one: Reference): Named? = names[one]?.named

    /** It was asked a moment ago. */
    @Synchronized
    fun knows(one: Reference): Boolean = names[one]?.let { System.nanoTime() - it.at < TimeUnit.MINUTES.toNanos(FRESH_MINUTES) } == true

    /** true: something was not as it was known. */
    @Synchronized
    fun keep(read: Map<Reference, Named>): Boolean {
        val changed = read.any { (one, named) -> names[one]?.named != named }
        val now = System.nanoTime()
        read.forEach { (one, named) -> names[one] = Kept(named, now) }
        if (changed) version++
        return changed
    }

    @Synchronized
    fun reader(repo: GitHubRepo, run: suspend (List<String>) -> GhResult): IssueReader =
        IssueReader(repo, servers.getOrPut(repo.host) { Extended() }, run)

    private val choices = HashMap<Pair<GitHubRepo, String>, List<FilterValue>>()

    /**
     * The values that filter had the last time they were read: to show something at once. Whether they have to be read again is only
     * known by GhReads.readKept.
     */
    @Synchronized
    fun choices(repo: GitHubRepo, filter: String): List<FilterValue>? = choices[repo to filter]

    @Synchronized
    fun keepChoices(repo: GitHubRepo, filter: String, all: List<FilterValue>) { choices[repo to filter] = all }

    private val setups = HashMap<GitHubRepo, IssueSetup>()

    /** What the repository offers for its issues, the last time it was read. */
    @Synchronized
    fun setup(repo: GitHubRepo): IssueSetup? = setups[repo]

    @Synchronized
    fun keep(repo: GitHubRepo, setup: IssueSetup) { setups[repo] = setup }

    /** The labels or the milestones were changed from here: what was known of them is not shown any more. */
    @Synchronized
    fun forgetChoices() { choices.keys.removeIf { it.second in CHANGED_HERE } }

    /** false once the server said it has no statuses. */
    @Synchronized
    fun hasStatuses(host: String): Boolean = servers[host]?.on != false

    companion object {
        private const val PAGES = 30
        private const val FRESH_MINUTES = 5L
        private val CHANGED_HERE = setOf("label", "milestone")

        fun getInstance(project: Project): IssueMemory = project.service()
    }
}
