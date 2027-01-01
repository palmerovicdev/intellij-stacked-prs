package com.upstack.stack

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.gh.GhResult
import com.upstack.gh.ReviewVerdict
import java.time.Instant

/**
 * When everything of a page was last read: [pulse] is what the short question said then, null if it had no answer; [at] is of
 * [System.nanoTime], and [writes] how many there had been from here (GhReads.writes).
 */
data class WholeRead(val pulse: String?, val at: Long, val writes: Int)

/** A review that did not reach GitHub. */
class ReviewDraft(val verdict: ReviewVerdict, val text: String)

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
        /** null: something could not be read, or changed since. */
        val whole: WholeRead? = null,
    )

    private class Latest<V>(private val most: Int) : LinkedHashMap<String, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, V>): Boolean = size > most
    }

    private val pages = Latest<Page>(PAGES)
    private val changes = Latest<ReviewSnapshot>(PAGES)
    private val files = Latest<String>(FILES)
    private val logs = Latest<GhResult>(LOGS)
    private val stacks = Latest<PullRequestStack>(PAGES)

    private val drafts = HashMap<String, ReviewDraft>()

    /** The review of [url] that was being written: closing its window, or GitHub refusing it, does not lose it. */
    @Synchronized
    fun draft(url: String): ReviewDraft? = drafts[url]

    @Synchronized
    fun keep(url: String, draft: ReviewDraft?) { if (draft == null) drafts -= url else drafts[url] = draft }

    @Synchronized
    fun page(url: String): Page? = pages[url]

    @Synchronized
    fun keep(url: String, page: Page) { pages[url] = page }

    /** It was changed from here: the next time its page opens, it is read whole. */
    @Synchronized
    fun changed(url: String) { pages[url]?.let { pages[url] = it.copy(whole = null) } }

    @Synchronized
    fun changes(url: String): ReviewSnapshot? = changes[url]

    @Synchronized
    fun keep(url: String, snapshot: ReviewSnapshot) { changes[url] = snapshot }

    /** The layers of the stack [pr] is in: any of them shows the same one. */
    @Synchronized
    fun stack(repo: GitHubRepo, pr: OpenPullRequest): PullRequestStack? = stacks[key(repo, pr)]

    /** null: it is in none any more. */
    @Synchronized
    fun keep(repo: GitHubRepo, pr: OpenPullRequest, stack: PullRequestStack?) {
        if (stack == null) stacks -= key(repo, pr) else stacks[key(repo, pr)] = stack
    }

    private fun key(repo: GitHubRepo, pr: OpenPullRequest) = "${repo.host}/${repo.owner}/${repo.name}#${pr.stack?.number ?: "pr ${pr.number}"}"

    /** The text of a file in a commit, which never changes. */
    @Synchronized
    fun file(repo: GitHubRepo, commit: String, path: String): String? = files[key(repo, commit, path)]

    @Synchronized
    fun keepFile(repo: GitHubRepo, commit: String, path: String, text: String) {
        if (text.length <= FILE_LENGTH) files[key(repo, commit, path)] = text
    }

    /** The texts of [blobs]: the ones there are, and the others read in one question. */
    suspend fun contents(repo: GitHubRepo, blobs: List<ReviewBlob>, run: suspend (List<String>) -> GhResult): Map<ReviewBlob, ReviewFileRead> {
        val known = blobs.mapNotNull { blob -> file(repo, blob.commit, blob.path)?.let { blob to ReviewFileRead.Text(it) } }.toMap()
        val read = ReviewDiffReader.readContents(repo, blobs.distinct() - known.keys, run)
        read.forEach { (blob, text) -> if (text is ReviewFileRead.Text) keepFile(repo, blob.commit, blob.path, text.content) }
        return known + read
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
        private const val FILES = 400
        private const val FILE_LENGTH = 300_000
        private const val LOGS = 20
        private const val LOG_LENGTH = 1_000_000

        fun getInstance(project: Project): PullRequestMemory = project.service()
    }
}
