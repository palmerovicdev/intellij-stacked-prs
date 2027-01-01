package com.upstack.stack

import java.net.URI
import java.time.Instant

/** How a check ended (or is going), in the groups of `bucket` from `gh pr checks --json`. */
enum class CheckStatus {
    FAIL, CANCELLED, PENDING, PASS, SKIPPED;

    companion object {
        /** [bucket] when gh gives it; otherwise GitHub's raw [state] (an older gh). */
        fun of(bucket: String?, state: String?): CheckStatus = when (bucket) {
            "pass" -> PASS
            "fail" -> FAIL
            "pending" -> PENDING
            "skipping" -> SKIPPED
            "cancel" -> CANCELLED
            else -> when (state) {
                "SUCCESS" -> PASS
                "FAILURE", "ERROR", "TIMED_OUT", "ACTION_REQUIRED", "STARTUP_FAILURE" -> FAIL
                "CANCELLED" -> CANCELLED
                "SKIPPED", "NEUTRAL" -> SKIPPED
                else -> PENDING
            }
        }
    }
}

/**
 * The GitHub Actions run behind a check: what `gh run view` and `gh run rerun` need. Taken
 * from the check's link, `https://HOST/OWNER/REPO/actions/runs/RUN/job/JOB`, so the run is
 * always looked up in the repository that ran it.
 */
data class ActionsRun(val repo: GitHubRepo, val id: Long, val job: Long?) {

    companion object {
        private val LINK = Regex("""^https?://([^/]+)/([^/]+)/([^/]+)/actions/runs/(\d+)(?:/job/(\d+))?(?:[/?#].*)?$""")

        fun fromLink(link: String): ActionsRun? {
            val (host, owner, name, run, job) = LINK.matchEntire(link.trim())?.destructured ?: return null
            val id = run.toLongOrNull() ?: return null
            return ActionsRun(GitHubRepo(host, owner, name), id, job.toLongOrNull())
        }
    }
}

/** One check of a pull request, as `gh pr checks --json` gives it. */
data class PrCheck(
    val name: String,
    val status: CheckStatus,
    /** The GitHub Actions workflow; empty for checks of other apps. */
    val workflow: String,
    /** The check's page, on GitHub or on the app that reported it. */
    val link: String,
    /** What the app published as the check's title or summary; often empty for Actions. */
    val description: String,
    /** null: it is not a GitHub Actions check, so it cannot be re-run from here. */
    val run: ActionsRun?,
    val startedAt: Instant? = null,
    val completedAt: Instant? = null,
) {
    /** `workflow / job` for Actions, as GitHub lists them; the bare name for other apps. */
    val title: String get() = if (workflow.isEmpty()) name else "$workflow / $name"

    /** Failed or cancelled: what *Copy failure* and *Re-run* are for. */
    val needsAttention: Boolean get() = status == CheckStatus.FAIL || status == CheckStatus.CANCELLED

    /** How long it took, as GitHub shows it; null while it runs or when gh does not say. */
    val duration: String? get() = if (status == CheckStatus.PENDING) null else Durations.between(startedAt, completedAt)

    /** Who reported it: GitHub Actions, the app its link points to, or null if the link does not say. */
    val app: String? get() = if (run != null) ACTIONS else CheckApps.of(link)

    companion object {
        const val ACTIONS = "GitHub Actions"
    }
}

/** The app behind a check that is not from GitHub Actions, guessed from its link. */
internal object CheckApps {

    private val KNOWN = listOf(
        "vercel.com" to "Vercel",
        "circleci.com" to "CircleCI",
        "travis-ci.com" to "Travis CI",
        "travis-ci.org" to "Travis CI",
        "netlify.com" to "Netlify",
        "netlify.app" to "Netlify",
        "codecov.io" to "Codecov",
        "sonarcloud.io" to "SonarCloud",
        "buildkite.com" to "Buildkite",
        "dev.azure.com" to "Azure Pipelines",
        "gitlab.com" to "GitLab",
        "bitrise.io" to "Bitrise",
        "codeclimate.com" to "Code Climate",
        "snyk.io" to "Snyk",
    )

    // The page GitHub gives a check run whose app has no page of its own: it does not name the app.
    private val GITHUB_RUN_PAGE = Regex("""^/[^/]+/[^/]+/runs/\d+.*""")

    fun of(link: String): String? {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        KNOWN.firstOrNull { (domain, _) -> host == domain || host.endsWith(".$domain") }?.let { return it.second }
        if (host == "github.com" || GITHUB_RUN_PAGE.matches(uri.path.orEmpty())) return null
        return host
    }
}

/** What the checks window shows after reading `gh pr checks`: the checks, or why they could not be read. */
sealed interface ChecksRead {
    data class Loaded(val checks: List<PrCheck>) : ChecksRead
    data class Failed(val error: String) : ChecksRead
}

/** How a *Re-run*, or stopping a run, asked from the checks window ended. */
sealed interface RerunOutcome {
    /** GitHub accepted it: it queues the jobs again, or cancels them. */
    data object Requested : RerunOutcome

    /** gh refused it (no write access, a run too old…): [error] is what gh said. */
    data class Refused(val error: String) : RerunOutcome

    /** It did not run: another operation was running, or there is no gh. A notification says which. */
    data object NotRun : RerunOutcome
}

/** How a job of GitHub Actions, or one of its steps, ended or is going: `status` and `conclusion` of `gh run view --json jobs`. */
enum class StepStatus {
    SUCCESS, FAILURE, CANCELLED, SKIPPED, IN_PROGRESS, QUEUED;

    /** It ended, whichever way: its log can be read. */
    val finished: Boolean get() = this != IN_PROGRESS && this != QUEUED

    companion object {
        fun of(status: String?, conclusion: String?): StepStatus = when (status?.lowercase()) {
            "completed" -> when (conclusion?.lowercase()) {
                "success" -> SUCCESS
                "failure", "timed_out", "startup_failure", "action_required" -> FAILURE
                "cancelled" -> CANCELLED
                // skipped, neutral, stale: it did nothing that passed or failed.
                else -> SKIPPED
            }
            "in_progress" -> IN_PROGRESS
            // queued, waiting, pending, requested.
            else -> QUEUED
        }
    }
}

/** One step of a job, as `gh run view --json jobs` lists it. [number]: GitHub's, with gaps (post steps go last). */
data class JobStep(
    val number: Int,
    val name: String,
    val status: StepStatus,
    val startedAt: Instant? = null,
    val completedAt: Instant? = null,
) {
    /** It printed something: it was not skipped, and it started. */
    val ran: Boolean
        get() = status != StepStatus.SKIPPED && status != StepStatus.QUEUED && !(status == StepStatus.CANCELLED && startedAt == null)

    /** How long it took, as GitHub shows it; null until it ends. */
    val duration: String? get() = Durations.between(startedAt, completedAt)
}

/** One job of a GitHub Actions run, with its steps: what a check of GitHub Actions is. */
data class ActionsJob(
    val id: Long,
    val name: String,
    val status: StepStatus,
    /** Its page on GitHub. */
    val url: String,
    val steps: List<JobStep>,
    val startedAt: Instant? = null,
    val completedAt: Instant? = null,
)

/** Times as GitHub shows them: `5s`, `3m 12s`, `1h 5m`. */
object Durations {
    fun between(start: Instant?, end: Instant?): String? {
        if (start == null || end == null) return null
        val seconds = maxOf(0L, end.epochSecond - start.epochSecond)
        return when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
            else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
        }
    }
}
