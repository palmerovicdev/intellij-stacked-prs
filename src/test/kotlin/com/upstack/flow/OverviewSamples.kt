package com.upstack.flow

import com.upstack.gh.GhCommands
import com.upstack.stack.GitHubRepo

/** What GitHub answers for the page of a pull request (PullRequestDetailPanel). */
internal object OverviewSamples {
    /** What GitHub answers when the text of something is asked for. */
    fun text(body: String, title: String? = null): String =
        """{"data":{"node":{${if (title == null) "" else "\"title\":${kotlinx.serialization.json.JsonPrimitive(title)},"}"body":${kotlinx.serialization.json.JsonPrimitive(body)}}}}"""

    val github = GitHubRepo("github.com", "acme", "shop")

    private const val NO_REACTIONS = """"reactionGroups":[{"content":"THUMBS_UP","viewerHasReacted":false,"reactors":{"totalCount":0}}]"""

    fun comment(id: String, author: String, body: String, at: String, extra: String = "", type: String = "User"): String =
        """{"id":"$id","body":"$body","url":"${Samples.URL_B}#$id","author":{"__typename":"$type","login":"$author"},"authorAssociation":"MEMBER",
           "lastEditedAt":null,"viewerCanUpdate":${author == "me"},"isMinimized":false,"minimizedReason":null,$NO_REACTIONS,$extra"createdAt":"$at"}"""

    fun overview(
        title: String = "API changes", body: String = "See **this** and #7", state: String = "OPEN", draft: Boolean = false,
        decision: String? = "REVIEW_REQUIRED", mergeState: String = "BLOCKED", mergeable: String = "MERGEABLE",
        comments: List<String> = listOf(comment("IC1", "alice", "First comment", "2026-12-21T10:00:00Z"), comment("IC2", "me", "My comment", "2026-12-21T12:00:00Z")),
        reviews: List<String> = listOf(
            comment("R1", "helper", "Automatic review", "2026-12-21T11:00:00Z", """"state":"COMMENTED","submittedAt":"2026-12-21T11:00:00Z",""", "Bot"),
            comment("R2", "bob", "", "2026-12-21T11:30:00Z", """"state":"APPROVED","submittedAt":"2026-12-21T11:30:00Z","""),
            comment("R3", "bob", "", "2026-12-21T11:31:00Z", """"state":"COMMENTED","submittedAt":"2026-12-21T11:31:00Z","""),
        ),
        olderComments: Int = 0, extra: String = "",
    ): String = """{"data":{"viewer":{"login":"me"},"repository":{"pullRequest":{
        "id":"PR_1","number":12,"title":"$title","body":"$body","url":"${Samples.URL_B}","state":"$state","isDraft":$draft,"locked":false,"isArchived":false,
        "stack":{"number":3,"size":4},"stackEntry":{"position":1},
        "baseRef":{"branchProtectionRule":null,"rules":{"nodes":[{"parameters":null},{"parameters":{"__typename":"PullRequestParameters","requiredApprovingReviewCount":2,"requiredReviewThreadResolution":false}}]}},
        "createdAt":"2026-12-21T09:00:00Z","lastEditedAt":"2026-12-21T09:30:00Z","author":{"__typename":"User","login":"carol"},"editor":{"login":"carol"},
        "baseRefName":"main","headRefName":"feature/api","additions":2055,"deletions":2,"changedFiles":21,
        "reviewDecision":${decision?.let { "\"$it\"" }},"mergeable":"$mergeable","mergeStateStatus":"$mergeState",
        "viewerCanUpdate":true,"viewerCanClose":true,"viewerCanReopen":true,
        "reactionGroups":[{"content":"HEART","viewerHasReacted":true,"reactors":{"totalCount":2}}],
        "labels":{"nodes":[{"name":"backend","color":"00ff00"}]},"assignees":{"nodes":[]},"milestone":null,
        "reviewRequests":{"nodes":[{"requestedReviewer":{"__typename":"Team","name":"Maintainers","combinedSlug":"acme/maintainers"}}]},
        "opinions":{"nodes":[{"state":"APPROVED","author":{"login":"bob"}}]},
        "latestReviews":{"nodes":[{"state":"COMMENTED","author":{"login":"bob"}},{"state":"COMMENTED","author":{"login":"carol"}}]},
        "comments":{"totalCount":${comments.size + olderComments},"nodes":[${comments.joinToString(",")}]},
        "reviews":{"totalCount":${reviews.size},"nodes":[${reviews.joinToString(",")}]},
        "closingIssuesReferences":{"nodes":[{"id":"I_5","number":5,"title":"Slow API","url":"https://github.com/acme/shop/issues/5"}]},
        "participants":{"totalCount":2,"nodes":[{"login":"carol"},{"login":"bob"}]},
        "ready":{"nodes":[{"createdAt":"2026-12-21T10:30:00Z"}]},"requests":{"nodes":[{"createdAt":"2026-12-21T10:31:00Z"},{"createdAt":"2026-12-21T09:01:00Z"}]},
        "deployed":{"nodes":[
          {"deployment":{"environment":"slack","createdAt":"2026-12-21T09:00:00Z","latestStatus":{"state":"FAILURE","createdAt":"2026-12-21T09:01:00Z","environmentUrl":null,"logUrl":null}}},
          {"deployment":{"environment":"slack","createdAt":"2026-12-21T10:00:00Z","latestStatus":{"state":"SUCCESS","createdAt":"2026-12-21T10:01:00Z","environmentUrl":"https://slack.example.com","logUrl":null}}}]}
        $extra}}}}"""

    fun run(name: String, conclusion: String?, required: Boolean = false, startedAt: String = "2026-12-21T10:00:00Z"): String =
        """{"__typename":"CheckRun","name":"$name","status":"${if (conclusion == null) "IN_PROGRESS" else "COMPLETED"}","conclusion":${conclusion?.let { "\"$it\"" }},
           "startedAt":"$startedAt","completedAt":${if (conclusion == null) null else "\"2026-12-21T10:00:13Z\""},"detailsUrl":"https://github.com/acme/shop/actions/runs/1/job/2","title":null,
           "isRequired":$required,"checkSuite":{"workflowRun":{"event":"pull_request","workflow":{"name":"CI"}}}}"""

    const val STATUS = """{"__typename":"StatusContext","context":"review/verdict","state":"SUCCESS","targetUrl":null,"description":"Nothing found","createdAt":"2026-12-21T10:00:00Z","isRequired":true}"""

    fun checks(vararg nodes: String): String = """[${checksPage(nodes.toList(), more = false)}]"""

    fun checksPage(nodes: List<String>, more: Boolean): String = """{"data":{"repository":{"pullRequest":{"commits":{"nodes":[{"commit":{"statusCheckRollup":
        {"contexts":{"nodes":[${nodes.joinToString(",")}],"pageInfo":{"hasNextPage":$more,"endCursor":"c"}}}}}]}}}}}"""

    const val NO_CHECKS = """[{"data":{"repository":{"pullRequest":{"commits":{"nodes":[{"commit":{"statusCheckRollup":null}}]}}}}}]"""

    fun threads(resolvedFirst: Boolean = false): String = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[
        {"id":"T1","path":"src/api.kt","line":2,"startLine":null,"originalLine":2,"originalStartLine":null,"diffSide":"RIGHT","isOutdated":false,"isResolved":$resolvedFirst,
         "comments":{"totalCount":2,"nodes":[
           {"id":"C1","body":"Please rename this","url":"${Samples.URL_B}#discussion_r1","author":{"login":"alice"},"createdAt":"2026-12-21T10:45:00Z","diffHunk":"@@ -1 +1,2 @@\n one\n+two"},
           {"id":"C2","body":"Why?","url":"${Samples.URL_B}#discussion_r2","author":{"login":"me"},"createdAt":"2026-12-21T10:50:00Z","diffHunk":"@@ -1 +1,2 @@\n one\n+two"}]}},
        {"id":"T2","path":"README.md","line":1,"startLine":null,"originalLine":1,"originalStartLine":null,"diffSide":"RIGHT","isOutdated":false,"isResolved":true,
         "comments":{"totalCount":1,"nodes":[{"id":"C3","body":"Solved typo","url":"${Samples.URL_B}#discussion_r3","author":{"login":"alice"},"createdAt":"2026-12-21T10:40:00Z","diffHunk":"@@ -1 +1 @@\n+Shop"}]}}
        ],"pageInfo":{"hasNextPage":false}}}}}}]"""

    const val PROJECTS = """{"data":{"repository":{"pullRequest":{"projectItems":{"nodes":[{"project":{"title":"Roadmap","url":"https://github.com/orgs/acme/projects/1"}}]}}}}}"""

    fun FakeGh.answerPage(
        overview: String = overview(), checks: String = checks(run("test", "SUCCESS", required = true), run("lint", "SKIPPED"), STATUS), threads: String = threads(),
    ): List<FakeGh.Rule> = listOf(
        respond(GhCommands.pullRequestOverview(github, 12), stdout = overview),
        respond(GhCommands.pullRequestChecks(github, 12), stdout = checks),
        respond(GhCommands.reviewThreads(github, 12), stdout = threads),
        respond(GhCommands.pullRequestProjects(github, 12), stdout = PROJECTS),
    )
}
