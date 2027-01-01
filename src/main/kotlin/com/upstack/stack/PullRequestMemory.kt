package com.upstack.stack

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.gh.GhResult
import java.time.Instant

/**
 * What the page of each pull request read last, while the project is open: closing its tab and opening it again
 * shows that at once, and reads GitHub behind. Nothing that merges, closes or publishes starts from here: that is always asked again.
 */
@Service(Service.Level.PROJECT)
class PullRequestMemory {

    data class Page(
        val overview: PullRequestOverview, val threads: List<ReviewThread>?, val checks: List<OverviewCheck>?,
        /** null when the login cannot read them; [projectsRead] tells that from not having asked. */
        val projects: List<PrLink>?, val projectsRead: Boolean, val readAt: Instant,
    )

    private class Latest<V>(private val most: Int) : LinkedHashMap<String, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, V>): Boolean = size > most
    }

    private val pages = Latest<Page>(PAGES)
    private val changes = Latest<ReviewSnapshot>(PAGES)
    private val files = Latest<String>(FILES)
    private val logs = Latest<GhResult>(LOGS)

    @Synchronized
    fun page(url: String): Page? = pages[url]

    @Synchronized
    fun keep(url: String, page: Page) { pages[url] = page }

    @Synchronized
    fun changes(url: String): ReviewSnapshot? = changes[url]

    @Synchronized
    fun keep(url: String, snapshot: ReviewSnapshot) { changes[url] = snapshot }

    /** The text of a file in a commit, which never changes. */
    @Synchronized
    fun file(repo: GitHubRepo, commit: String, path: String): String? = files[key(repo, commit, path)]

    @Synchronized
    fun keepFile(repo: GitHubRepo, commit: String, path: String, text: String) {
        if (text.length <= FILE_LENGTH) files[key(repo, commit, path)] = text
    }

    /** The log of a job that ended, which never changes: running it again makes another job. */
    @Synchronized
    fun log(run: ActionsRun, job: Long): GhResult? = logs["${run.repo}/$job"]

    @Synchronized
    fun keepLog(run: ActionsRun, job: Long, log: GhResult) {
        // An empty one may be that GitHub does not have it yet.
        if (log.ok && log.stdout.isNotBlank() && log.stdout.length <= LOG_LENGTH) logs["${run.repo}/$job"] = log
    }

    private fun key(repo: GitHubRepo, commit: String, path: String) = "${repo.host}/${repo.owner}/${repo.name}@$commit:$path"

    companion object {
        /** One page with everything takes some hundreds of KB. */
        const val PAGES = 30
        private const val FILES = 120
        private const val FILE_LENGTH = 300_000
        private const val LOGS = 20
        private const val LOG_LENGTH = 1_000_000

        fun getInstance(project: Project): PullRequestMemory = project.service()
    }
}
