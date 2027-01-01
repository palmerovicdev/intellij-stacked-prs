package com.upstack.flow

import com.upstack.stack.GitHubRepo

/** What GitHub answers for the list and the page of the issues. */
internal object IssueSamples {
    val github = GitHubRepo("github.com", "acme", "shop")
    const val URL = "https://github.com/acme/shop/issues/7"

    fun row(number: Int, more: String = ""): String =
        """{"id":"I_$number","number":$number,"title":"Issue $number","url":"https://github.com/acme/shop/issues/$number","state":"OPEN","stateReason":null,
           "createdAt":"2026-12-20T10:00:00Z","author":{"login":"ana"},"labels":{"nodes":[{"name":"bug","color":"ff0000"}]},"comments":{"totalCount":2}$more}"""

    fun list(numbers: List<Int>, next: String?, found: Int = numbers.size, rows: List<String> = numbers.map { row(it) }): String =
        """{"data":{"open":{"issueCount":5},"closed":{"issueCount":2},"search":{"issueCount":$found,
           "pageInfo":{"hasNextPage":${next != null},"endCursor":"${next.orEmpty()}"},"nodes":[${rows.joinToString(",")}]}}}"""

    fun comment(id: String, author: String, body: String, at: String, more: String = ""): String =
        """{"__typename":"IssueComment","id":"$id","body":"$body","url":"$URL#$id","author":{"__typename":"User","login":"$author"},"authorAssociation":"MEMBER",
           "viewerCanUpdate":${author == "me"},"createdAt":"$at"$more}"""

    fun issue(
        title: String = "Prices are slow", body: String = "- [ ] one\\n- [x] two\\n- #5", state: String = "OPEN", before: String? = null,
        comments: List<String> = listOf(comment("IC1", "ana", "First comment", "2026-12-21T10:00:00Z"), comment("IC2", "me", "Mine", "2026-12-21T12:00:00Z")),
    ): String = """{"data":{"viewer":{"login":"me"},"repository":{"issue":{
        "id":"I_7","number":7,"title":"$title","url":"$URL","state":"$state","stateReason":null,"body":"$body","createdAt":"2026-12-21T09:00:00Z",
        "author":{"__typename":"User","login":"ana"},"locked":false,"viewerSubscription":"SUBSCRIBED","viewerCanUpdate":true,"viewerCanClose":true,"viewerCanReopen":true,
        "status":${if (state == "OPEN") """{"id":"S","name":"In progress","category":{"key":"started"}}""" else "null"},
        "labels":{"nodes":[{"name":"bug","color":"ff0000"}]},"assignees":{"nodes":[{"login":"ana"}]},"milestone":null,"comments":{"totalCount":${comments.size}},
        "participants":{"totalCount":1,"nodes":[{"login":"ana"}]},"issueType":{"name":"Bug","color":"RED"},
        "subIssuesSummary":{"total":2,"completed":1},
        "subIssues":{"nodes":[{"id":"I_8","number":8,"title":"Cache","url":"https://github.com/acme/shop/issues/8","state":"OPEN","repository":{"nameWithOwner":"acme/shop"}}]},
        "blockedBy":{"nodes":[{"id":"I_2","number":2,"title":"API","url":"https://github.com/acme/api/issues/2","state":"CLOSED","stateReason":"COMPLETED","repository":{"nameWithOwner":"acme/api"}},null]},
        "closedByPullRequestsReferences":{"nodes":[{"number":12,"title":"Faster prices","url":"${Samples.URL_B}","state":"OPEN","isDraft":false,"headRefName":"feat/b","baseRefName":"main"}]},
        "timelineItems":{"totalCount":${comments.size + 3},"pageInfo":{"hasPreviousPage":${before != null},"startCursor":"${before.orEmpty()}"},"nodes":[
          {"__typename":"LabeledEvent","id":"E1","createdAt":"2026-12-21T09:01:00Z","actor":{"login":"ana"},"label":{"name":"bug","color":"ff0000"}},
          ${comments.joinToString("") { "$it," }}
          {"__typename":"ClosedEvent","id":"E2","createdAt":"2026-12-21T12:10:00Z","actor":{"login":"ana"},"stateReason":"COMPLETED","closer":{"__typename":"PullRequest","number":9,"title":"Fix","url":"https://github.com/acme/shop/pull/9"}},
          {"__typename":"SubscribedEvent","id":"E3"},
          {"__typename":"AssignedEvent","id":"E4","createdAt":"2026-12-21T12:20:00Z","actor":{"login":"ana"},"assignee":{"login":"ana"}}]}
        }}}}"""

    fun name(number: Int, title: String, state: String = "OPEN"): String =
        """{"data":{"r0":{"issueOrPullRequest":{"__typename":"Issue","id":"I_$number","number":$number,"title":"$title","url":"https://github.com/acme/shop/issues/$number","state":"$state","stateReason":null}}}}"""
}
