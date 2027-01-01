package com.upstack.stack

import com.upstack.gh.CommentKind
import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.format.DateTimeParseException

/** A reaction of a comment: how many left it, and whether the user did. [content]: GitHub's name, `THUMBS_UP`. */
data class Reaction(val content: String, val count: Int, val mine: Boolean) {
    val emoji: String get() = EMOJIS[content] ?: content

    companion object {
        /** In the order GitHub offers them. */
        val EMOJIS: Map<String, String> = linkedMapOf(
            "THUMBS_UP" to "👍", "THUMBS_DOWN" to "👎", "LAUGH" to "😄", "HOORAY" to "🎉",
            "CONFUSED" to "😕", "HEART" to "❤️", "ROCKET" to "🚀", "EYES" to "👀",
        )

        /** GitHub lists every reaction, also the ones nobody left: those are not kept. */
        internal fun parse(groups: JsonElement?): List<Reaction> = (groups as? JsonArray).orEmpty().mapNotNull { element ->
            val group = element as? JsonObject ?: return@mapNotNull null
            val count = group.obj("reactors")?.int("totalCount") ?: 0
            group.string("content")?.takeIf { count > 0 }?.let { Reaction(it, count, group.bool("viewerHasReacted") == true) }
        }
    }
}

enum class ReviewState { APPROVED, CHANGES_REQUESTED, COMMENTED, DISMISSED, PENDING }

/** A comment on the pull request itself, or a review with what it says ([review] not null). */
data class PrComment(
    val id: String, val kind: CommentKind, val body: String, val url: String, val author: String?, val bot: Boolean,
    val createdAt: Instant?, val association: String?, val editedAt: Instant?, val canEdit: Boolean,
    val review: ReviewState?,
    /** Why it is hidden on GitHub (`outdated`, `spam`…); null when it is not. */
    val hidden: String?,
    val reactions: List<Reaction>,
)

/**
 * A person or a team asked for a review: how they answered, or null while they have not.
 * [handle]: how gh names them, `organization/team` for a team. [required]: merging waits for them, as code owners.
 */
data class PrReviewer(val name: String, val state: ReviewState?, val handle: String = name, val required: Boolean = false) {
    /** Who only commented, or whose review no longer counts: GitHub lists them apart. */
    val additional: Boolean get() = !required && (state == ReviewState.COMMENTED || state == ReviewState.DISMISSED)
}

data class PrLink(val title: String, val url: String)

/** Where the pull request was last deployed in [environment]. [state]: GitHub's name, `SUCCESS`, `INACTIVE`… */
data class PrDeployment(val environment: String, val state: String, val at: Instant?, val url: String?, val logUrl: String?)

/** What the page of a pull request on GitHub shows, but its checks and the conversations on its code. */
data class PullRequestOverview(
    val id: String, val viewer: String?,
    val number: Int, val title: String, val body: String, val url: String,
    val state: PullRequestState, val draft: Boolean, val locked: Boolean, val archived: Boolean,
    val author: String?, val createdAt: Instant?, val editor: String?, val editedAt: Instant?,
    val base: String, val head: String, val size: PrSize,
    /** The last commit of its branch. */
    val commit: String?,
    val decision: ReviewDecision?,
    /** `MERGEABLE`, `CONFLICTING` or `UNKNOWN`, and GitHub's `mergeStateStatus`. */
    val mergeable: String?, val mergeState: String?,
    val canEdit: Boolean, val canClose: Boolean, val canReopen: Boolean,
    val reactions: List<Reaction>, val labels: List<PrLabel>, val assignees: List<String>, val milestone: PrLink?,
    val reviewers: List<PrReviewer>,
    /** Comments and reviews, the oldest first. A review with nothing to say and no verdict is left out. */
    val comments: List<PrComment>,
    /** Older comments and reviews than the hundred of each that are read. */
    val olderComments: Int,
    val issues: List<PrLink>, val participants: List<String>, val participantCount: Int,
    val readyAt: Instant?, val reviewRequestedAt: List<Instant>,
    val deployments: List<PrDeployment>,
    val stack: StackPosition?,
    /** What the base branch asks for; null when GitHub does not say. */
    val requiredApprovals: Int?, val requiresResolution: Boolean,
) {
    val approvals: Int get() = reviewers.count { it.state == ReviewState.APPROVED }

    /** Approvals still missing; null when it is not known how many are asked for. */
    val missingApprovals: Int?
        get() = requiredApprovals?.let { required ->
            if (decision == ReviewDecision.APPROVED) return@let 0
            val missing = (required - approvals).coerceAtLeast(0)
            // GitHub may still want one: from a code owner, or because the ones there do not count.
            if (missing == 0 && decision == ReviewDecision.REVIEW_REQUIRED) 1 else missing
        }

    companion object {
        /** null when [text] has no whole pull request. gh prints what it got also when some field was refused. */
        fun parse(text: String): PullRequestOverview? {
            val data = (parseJson(text) as? JsonObject)?.obj("data") ?: return null
            val pr = data.obj("repository")?.obj("pullRequest") ?: return null
            val comments = pr.nodes("comments").mapNotNull { comment(it, CommentKind.COMMENT) }
            val reviews = pr.nodes("reviews").mapNotNull { comment(it, CommentKind.REVIEW) }
            // A comment after an approval is the latest review, but the approval still stands: the last verdict wins.
            val answered = (pr.nodes("latestReviews") + pr.nodes("opinions")).mapNotNull { node ->
                node.obj("author")?.string("login")?.let { PrReviewer(it, reviewState(node.string("state"))) }
            }.associateBy { it.name }.values
            val rules = pr.obj("baseRef")?.let { base ->
                base.nodes("rules").mapNotNull { it.obj("parameters") }.filter { it.string("__typename") == "PullRequestParameters" }
            }.orEmpty()
            val protection = pr.obj("baseRef")?.obj("branchProtectionRule")
            val ownerRequired = protection?.bool("requiresCodeOwnerReviews") == true || rules.any { it.bool("requireCodeOwnerReview") == true }
            val asked = pr.nodes("reviewRequests").mapNotNull { node ->
                node.obj("requestedReviewer")?.let { asked ->
                    val name = asked.string("login") ?: asked.string("name") ?: return@let null
                    PrReviewer(name, null, asked.string("combinedSlug") ?: name, ownerRequired && node.bool("asCodeOwner") == true)
                }
            }
            val author = pr.obj("author")?.string("login")
            val stack = pr.obj("stack")
            return PullRequestOverview(
                id = pr.string("id") ?: return null,
                viewer = data.obj("viewer")?.string("login"),
                number = pr.int("number") ?: return null,
                title = pr.string("title") ?: return null,
                body = pr.string("body").orEmpty(),
                url = pr.string("url") ?: return null,
                state = PullRequestState.entries.firstOrNull { it.name == pr.string("state") } ?: return null,
                draft = pr.bool("isDraft") == true, locked = pr.bool("locked") == true, archived = pr.bool("isArchived") == true,
                author = author, createdAt = pr.instant("createdAt"),
                editor = pr.obj("editor")?.string("login"), editedAt = pr.instant("lastEditedAt"),
                base = pr.string("baseRefName") ?: return null, head = pr.string("headRefName") ?: return null,
                size = PrSize(pr.int("additions") ?: 0, pr.int("deletions") ?: 0, pr.int("changedFiles") ?: 0), commit = pr.string("headRefOid"),
                // A rule can ask for a code owner and for no number of approvals: GitHub blocks the merge but leaves this empty.
                decision = ReviewDecision.parse(pr.string("reviewDecision")) ?: ReviewDecision.REVIEW_REQUIRED.takeIf { asked.any { it.required } },
                mergeable = pr.string("mergeable"), mergeState = pr.string("mergeStateStatus"),
                canEdit = pr.bool("viewerCanUpdate") == true, canClose = pr.bool("viewerCanClose") == true,
                canReopen = pr.bool("viewerCanReopen") == true,
                reactions = Reaction.parse(pr["reactionGroups"]),
                labels = pr.nodes("labels").mapNotNull { label -> label.string("name")?.let { PrLabel(it, label.string("color").orEmpty()) } },
                assignees = pr.nodes("assignees").mapNotNull { it.string("login") },
                milestone = pr.obj("milestone")?.let(::link),
                // Someone asked again answers again: what they said before no longer counts. The author only comments.
                reviewers = asked + answered.filter { answer -> answer.name != author && asked.none { it.name == answer.name } },
                comments = (comments + reviews).sortedBy { it.createdAt ?: Instant.MAX },
                olderComments = pr.older("comments") + pr.older("reviews"),
                issues = pr.nodes("closingIssuesReferences").mapNotNull { issue ->
                    link(issue)?.let { it.copy(title = "#${issue.int("number")} ${it.title}") }
                },
                participants = pr.nodes("participants").mapNotNull { it.string("login") },
                participantCount = pr.obj("participants")?.int("totalCount") ?: 0,
                readyAt = pr.nodes("ready").lastOrNull()?.instant("createdAt"),
                reviewRequestedAt = pr.nodes("requests").mapNotNull { it.instant("createdAt") },
                // Several deployments of an environment: the last one says how it is.
                deployments = pr.nodes("deployed").mapNotNull { it.obj("deployment") }.mapNotNull(::deployment)
                    .associateBy { it.environment }.values.toList(),
                stack = stack?.let {
                    StackPosition(it.int("number") ?: return@let null, it.int("size") ?: return@let null, pr.obj("stackEntry")?.int("position") ?: return@let null)
                },
                requiredApprovals = (rules + listOfNotNull(protection)).mapNotNull { it.int("requiredApprovingReviewCount") }.maxOrNull(),
                requiresResolution = protection?.bool("requiresConversationResolution") == true ||
                    rules.any { it.bool("requiredReviewThreadResolution") == true },
            )
        }

        private fun comment(node: JsonObject, kind: CommentKind): PrComment? {
            val body = node.string("body").orEmpty()
            val review = if (kind == CommentKind.REVIEW) reviewState(node.string("state")) else null
            // The conversations of a review are listed on their own; a review being written is not published yet.
            if (review == ReviewState.PENDING || (review == ReviewState.COMMENTED && body.isBlank())) return null
            return PrComment(
                node.string("id") ?: return null, kind, body, node.string("url").orEmpty(),
                node.obj("author")?.string("login"), node.obj("author")?.string("__typename") == "Bot",
                node.instant("submittedAt") ?: node.instant("createdAt"), node.string("authorAssociation"), node.instant("lastEditedAt"),
                node.bool("viewerCanUpdate") == true, review,
                if (node.bool("isMinimized") == true) node.string("minimizedReason")?.lowercase().orEmpty() else null,
                Reaction.parse(node["reactionGroups"]),
            )
        }

        private fun deployment(node: JsonObject): PrDeployment? {
            val status = node.obj("latestStatus")
            return PrDeployment(
                node.string("environment") ?: return null, status?.string("state") ?: "PENDING",
                status?.instant("createdAt") ?: node.instant("createdAt"), status?.string("environmentUrl"), status?.string("logUrl"),
            )
        }

        private fun reviewState(name: String?): ReviewState? = ReviewState.entries.firstOrNull { it.name == name }

        internal fun link(node: JsonObject): PrLink? = node.string("title")?.let { PrLink(it, node.string("url").orEmpty()) }

        private fun JsonObject.older(key: String): Int =
            obj(key)?.let { (it.int("totalCount") ?: 0) - ((it["nodes"] as? JsonArray)?.size ?: 0) }?.coerceAtLeast(0) ?: 0
    }
}

/** A check with what only its page tells: the event that ran it (`pull_request`) and whether merging needs it. */
data class OverviewCheck(val check: PrCheck, val event: String?, val required: Boolean) {
    /** `workflow / job (event)`, as GitHub lists it. */
    val title: String get() = check.title + (event?.let { " ($it)" } ?: "")
}

object OverviewChecks {
    /** null when a page is missing or is not one. No checks at all is an empty list. */
    fun parse(text: String): List<OverviewCheck>? {
        val pages = parseJson(text) as? JsonArray ?: return null
        if (pages.isEmpty()) return null
        val checks = mutableListOf<OverviewCheck>()
        pages.forEachIndexed { index, page ->
            val commits = (page as? JsonObject)?.obj("data")?.obj("repository")?.obj("pullRequest")?.obj("commits") ?: return null
            val contexts = commits.nodesOf().firstOrNull()?.obj("commit")?.obj("statusCheckRollup")?.obj("contexts")
                ?: return if (index == 0 && pages.size == 1) emptyList() else null
            if (contexts.obj("pageInfo")?.bool("hasNextPage") != (index < pages.lastIndex)) return null
            contexts.nodesOf().mapNotNullTo(checks) { if (it.string("__typename") == "StatusContext") status(it) else run(it) }
        }
        // A check that ran again is there once per run: as gh does, only the last one counts.
        return checks.groupBy { Triple(it.check.name, it.check.workflow, it.event) }.values
            .map { runs -> runs.maxBy { it.check.startedAt ?: Instant.MIN } }
    }

    private fun run(node: JsonObject): OverviewCheck? {
        val workflow = node.obj("checkSuite")?.obj("workflowRun")
        val link = node.string("detailsUrl").orEmpty()
        return OverviewCheck(
            PrCheck(
                node.string("name") ?: return null, CheckStatus.of(null, node.string("conclusion") ?: node.string("status")),
                workflow?.obj("workflow")?.string("name").orEmpty(), link, node.string("title").orEmpty(), ActionsRun.fromLink(link),
                node.instant("startedAt"), node.instant("completedAt"),
            ),
            workflow?.string("event"), node.bool("isRequired") == true,
        )
    }

    private fun status(node: JsonObject): OverviewCheck? {
        val link = node.string("targetUrl").orEmpty()
        return OverviewCheck(
            PrCheck(
                node.string("context") ?: return null, CheckStatus.of(null, node.string("state")), "", link,
                node.string("description").orEmpty(), ActionsRun.fromLink(link), node.instant("createdAt"), null,
            ),
            null, node.bool("isRequired") == true,
        )
    }
}

/** The names a paginated repository query lists: `assignableUsers` by `login`, `milestones` by `title`. */
object RepositoryNames {
    fun parse(text: String, connection: String, field: String): List<String>? =
        (parseJson(text) as? JsonArray)?.flatMap { page ->
            (page as? JsonObject)?.obj("data")?.obj("repository")?.nodes(connection)?.mapNotNull { it.string(field) } ?: return null
        }
}

object PullRequestProjects {
    fun parse(text: String): List<PrLink>? =
        (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository")?.obj("pullRequest")?.takeIf { it.obj("projectItems") != null }
            ?.nodes("projectItems")?.mapNotNull { item -> item.obj("project")?.let(PullRequestOverview::link) }
}

/** What stops the pull request from being merged, or that nothing does: what the box at the top of its page says. */
enum class MergeStatus {
    MERGED, CLOSED, DRAFT, CONFLICTS, CHECKS_FAILED, CHANGES_REQUESTED, APPROVAL_REQUIRED, CHECKS_RUNNING, UNRESOLVED, BEHIND, BLOCKED, UNKNOWN, READY;

    companion object {
        /** [checks] and [threads] are null when they could not be read. */
        fun of(pr: PullRequestOverview, checks: List<OverviewCheck>?, threads: List<ReviewThread>?): MergeStatus {
            val required = checks.orEmpty().filter { it.required }
            return when {
                pr.state == PullRequestState.MERGED -> MERGED
                pr.state == PullRequestState.CLOSED -> CLOSED
                pr.draft -> DRAFT
                pr.mergeable == "CONFLICTING" -> CONFLICTS
                required.any { it.check.needsAttention } -> CHECKS_FAILED
                pr.decision == ReviewDecision.CHANGES_REQUESTED -> CHANGES_REQUESTED
                pr.decision == ReviewDecision.REVIEW_REQUIRED -> APPROVAL_REQUIRED
                required.any { it.check.status == CheckStatus.PENDING } -> CHECKS_RUNNING
                pr.requiresResolution && threads.orEmpty().any { !it.resolved } -> UNRESOLVED
                pr.mergeState == "BEHIND" -> BEHIND
                pr.mergeState == "BLOCKED" -> BLOCKED
                pr.mergeState == null || pr.mergeState == "UNKNOWN" -> UNKNOWN
                else -> READY
            }
        }
    }
}

sealed interface OverviewRead {
    data class Success(val overview: PullRequestOverview) : OverviewRead
    data class Failure(val message: String) : OverviewRead
}

/** One per open page: once the server or the token refuses the extended query, it is not asked again every time. */
class PullRequestOverviewReader(private val repo: GitHubRepo, private val number: Int, private val run: suspend (List<String>) -> GhResult) {
    private var extended = true

    suspend fun read(): OverviewRead {
        var result = run(GhCommands.pullRequestOverview(repo, number, extended))
        if (extended && !result.ok && PullRequestOverview.parse(result.stdout) == null && REFUSED.containsMatchIn(result.errorText)) {
            extended = false
            result = run(GhCommands.pullRequestOverview(repo, number, extended = false))
        }
        PullRequestOverview.parse(result.stdout)?.let { return OverviewRead.Success(it) }
        return OverviewRead.Failure(if (result.ok) "Invalid pull request response" else result.errorText.ifEmpty { "exit code ${result.exitCode}" })
    }

    private companion object {
        val REFUSED = Regex("doesn't exist on type|isn't a defined|No such type|required scopes", RegexOption.IGNORE_CASE)
    }
}

/** What [GhCommands.pullRequestPulse] says: two equal ones mean that nothing changed. null when it is not an answer. */
internal fun pulseOf(text: String): String? = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository")?.obj("pullRequest")?.toString()

private fun parseJson(text: String): JsonElement? = try { Json.parseToJsonElement(text) } catch (_: IllegalArgumentException) { null }

private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.instant(key: String): Instant? =
    string(key)?.let { try { Instant.parse(it) } catch (_: DateTimeParseException) { null } }
private fun JsonObject.nodesOf(): List<JsonObject> = (this["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun JsonObject.nodes(key: String): List<JsonObject> = obj(key)?.nodesOf().orEmpty()
