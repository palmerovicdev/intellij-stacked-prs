package com.upstack.gh

import com.upstack.stack.GitHubRepo
import com.upstack.stack.Reference

/** Why an issue is closed, as `gh issue close` takes it. */
enum class CloseReason(val flag: String) { COMPLETED("completed"), NOT_PLANNED("not planned") }

/**
 * The `gh` arguments of every read of issues, and of what changes them.
 *
 * Statuses, types, fields, sub-issues and dependencies are new: a server without them refuses the whole question, and
 * who asks does it again with `extended` false (IssueReader).
 */
object IssueCommands {
    private const val REACTIONS = "reactionGroups { content viewerHasReacted reactors { totalCount } }"
    private const val LINK = "id number title url state stateReason"
    private const val STATUS = "status { id name category { key } }"
    private const val PULL = "number title url state isDraft headRefName baseRefName"

    private val VALUES = "issueFieldValues(first: 25) { nodes { " + listOf("SingleSelect" to "text: value", "MultiSelect" to "options { name }",
        "Text" to "text: value", "Number" to "number: value", "Date" to "date: value").joinToString(" ") { (type, value) ->
        "... on IssueField${type}Value { $value field { ... on IssueField$type { name } } }" } + " } }"

    /** What a card of the list says. */
    private fun row(extended: Boolean): String =
        "$LINK createdAt updatedAt closedAt author { login } labels(first: 30) { nodes { name color } } " +
            "assignees(first: 10) { nodes { login } } milestone { title url } comments { totalCount } " +
            "closedByPullRequestsReferences(first: 5, includeClosedPrs: true) { nodes { $PULL } } " +
            if (extended) "isPinned $STATUS issueType { name color } subIssuesSummary { total completed } issueDependenciesSummary { blockedBy } parent { $LINK } $VALUES " else ""

    /**
     * [size] issues that [search] finds, in the words of GitHub, from the cursor of the previous page. The first page also
     * counts the ones [open] and [closed] find.
     */
    fun page(repo: GitHubRepo, search: String, open: String, closed: String, after: String?, size: Int, extended: Boolean): List<String> = buildList {
        require(size in 1..100)
        addAll(listOf("api", "graphql"))
        if (!repo.isSshAlias) addAll(listOf("--hostname", repo.host))
        addAll(listOf("-f", "search=$search"))
        if (after != null) addAll(listOf("-f", "after=$after")) else addAll(listOf("-f", "open=$open", "-f", "closed=$closed"))
        val type = if (extended) "ISSUE_ADVANCED" else "ISSUE"
        val counted = if (after != null) "" else
            " open: search(type: $type, first: 1, query: \$open) { issueCount } closed: search(type: $type, first: 1, query: \$closed) { issueCount }"
        addAll(listOf("-f", "query=query(\$search: String!, \$after: String${if (after == null) ", \$open: String!, \$closed: String!" else ""}) { " +
            "search(type: $type, first: $size, after: \$after, query: \$search) { issueCount pageInfo { hasNextPage endCursor } " +
            "nodes { ... on Issue { ${row(extended)}} } }$counted }"))
    }

    /** The types, the statuses and the fields of the repository: where there are some. Only reads. */
    fun setup(repo: GitHubRepo): List<String> = onRepository(repo, "issueTypes(first: 50) { nodes { name color } } planningStatuses(first: 50) { nodes { name category { key } } } " +
        "issueFields(first: 50) { nodes { " + listOf("SingleSelect", "MultiSelect", "Text", "Number", "Date").joinToString(" ") {
            "... on IssueField$it { name ${if ("Select" in it) "options { name } " else ""}}" } + " } }")

    /** The open projects of the repository. Only reads, with a login that can. */
    fun projects(repo: GitHubRepo): List<String> =
        onRepository(repo, "projectsV2(first: 50, query: \"is:open\") { nodes { title number owner { ... on Organization { login } ... on User { login } } } }")

    /** The teams of its organization; a person has none. Only reads. */
    fun teams(repo: GitHubRepo): List<String> = onRepository(repo, "owner { ... on Organization { teams(first: 100) { nodes { combinedSlug name } } } }")

    private fun onRepository(repo: GitHubRepo, fields: String): List<String> = listOf("api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}",
        "-f", "name=${repo.name}", "-f", "query=query(\$owner: String!, \$name: String!) { repository(owner: \$owner, name: \$name) { $fields } }")

    /** Everything the page of an issue shows, with the last hundred things that happened in it. Only reads. */
    fun issue(repo: GitHubRepo, number: Int, extended: Boolean = true): List<String> {
        val related = "nodes { $LINK repository { nameWithOwner } $STATUS }"
        val new = "$STATUS isPinned issueType { name color } parent { $LINK repository { nameWithOwner } $STATUS } " +
            "subIssuesSummary { total completed } subIssues(first: 100) { $related } blockedBy(first: 50) { $related } blocking(first: 50) { $related } "
        return onIssue(repo, number, "viewer { login } ", "$LINK body createdAt updatedAt closedAt lastEditedAt locked " +
            "author { __typename login } editor { login } $REACTIONS labels(first: 100) { nodes { name color } } " +
            "assignees(first: 20) { nodes { login } } milestone { title url } comments { totalCount } " +
            "participants(first: 50) { totalCount nodes { login } } viewerCanUpdate viewerCanClose viewerCanReopen " + (if (extended) new else "") +
            "closedByPullRequestsReferences(first: 20, includeClosedPrs: true) { nodes { $PULL } } " +
            "timelineItems(last: 100) { ${events(extended)} }", if (extended) FIELD_NAME else "")
    }

    /** What happened in it before the cursor [before]. Only reads. */
    fun earlier(repo: GitHubRepo, number: Int, before: String, extended: Boolean = true): List<String> =
        onIssue(repo, number, "", "timelineItems(last: 100, before: \$before) { ${events(extended)} }", if (extended) FIELD_NAME else "", before)

    /**
     * Little, but another answer when almost anything of the issue changed. `updatedAt` stays as it was with a sub-issue,
     * what blocks it and a reaction.
     */
    fun pulse(repo: GitHubRepo, number: Int, extended: Boolean = true): List<String> {
        val few = "nodes { number title state }"
        return onIssue(repo, number, "", "updatedAt lastEditedAt state locked reactionGroups { reactors { totalCount } } " +
            "comments(last: 100) { totalCount nodes { id updatedAt isMinimized reactionGroups { reactors { totalCount } } } } timelineItems(last: 1) { totalCount } " +
            "closedByPullRequestsReferences(first: 20, includeClosedPrs: true) { nodes { number title state isDraft } }" +
            if (extended) " isPinned status { id } parent { number title state } subIssues(first: 100) { $few } blockedBy(first: 50) { $few } blocking(first: 50) { $few }" else "")
    }

    private fun onIssue(repo: GitHubRepo, number: Int, more: String, fields: String, fragment: String = "", before: String? = null): List<String> {
        require(number > 0)
        return listOf("api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number") +
            (if (before != null) listOf("-f", "before=$before") else emptyList()) +
            listOf("-f", "query=query(\$owner: String!, \$name: String!, \$number: Int!${if (before != null) ", \$before: String!" else ""}) { " +
                "${more}repository(owner: \$owner, name: \$name) { issue(number: \$number) { $fields } } }$fragment")
    }

    private fun events(extended: Boolean): String {
        fun on(type: String, more: String = "") = "... on $type { createdAt actor { login } $more} "
        val named = "{ ... on Issue { number title url } ... on PullRequest { number title url } } "
        val person = "assignee { ... on User { login } ... on Bot { login } } "
        return "totalCount pageInfo { hasPreviousPage startCursor } nodes { __typename ... on Node { id } " +
            "... on IssueComment { body url createdAt author { __typename login } authorAssociation lastEditedAt viewerCanUpdate isMinimized minimizedReason $REACTIONS } " +
            on("LabeledEvent", "label { name color } ") + on("UnlabeledEvent", "label { name color } ") +
            on("AssignedEvent", person) + on("UnassignedEvent", person) +
            on("ClosedEvent", "stateReason closer { __typename ... on PullRequest { number title url } ... on Commit { abbreviatedOid messageHeadline url } } ") +
            on("ReopenedEvent") + on("RenamedTitleEvent", "previousTitle currentTitle ") +
            on("MilestonedEvent", "milestoneTitle ") + on("DemilestonedEvent", "milestoneTitle ") +
            on("CrossReferencedEvent", "willCloseTarget source $named") +
            on("ReferencedEvent", "commit { abbreviatedOid messageHeadline url } ") +
            on("ConnectedEvent", "source $named") + on("DisconnectedEvent", "source $named") +
            on("MarkedAsDuplicateEvent", "canonical $named") + on("UnmarkedAsDuplicateEvent") +
            on("LockedEvent") + on("UnlockedEvent") + on("PinnedEvent") + on("UnpinnedEvent") +
            on("TransferredEvent", "fromRepository { nameWithOwner } ") + (if (extended) newEvents(::on) else "") + "}"
    }

    private fun newEvents(on: (String, String) -> String): String {
        fun other(of: String) = "other: $of { number title url } "
        return listOf("SubIssueAdded" to "subIssue", "SubIssueRemoved" to "subIssue", "ParentIssueAdded" to "parent", "ParentIssueRemoved" to "parent",
            "BlockedByAdded" to "blockingIssue", "BlockedByRemoved" to "blockingIssue", "BlockingAdded" to "blockedIssue", "BlockingRemoved" to "blockedIssue")
            .joinToString("") { (type, field) -> on("${type}Event", other(field)) } +
            listOf("Added", "Changed", "Removed").joinToString("") { on("IssueType${it}Event", "issueType { name } ") } +
            on("IssueFieldAddedEvent", "value issueField { ...FieldName } ") + on("IssueFieldChangedEvent", "newValue issueField { ...FieldName } ") +
            on("IssueFieldRemovedEvent", "issueField { ...FieldName } ")
    }

    private val FIELD_NAME = " fragment FieldName on IssueFields { " +
        listOf("SingleSelect", "MultiSelect", "Text", "Number", "Date").joinToString(" ") { "... on IssueField$it { name }" } + " }"

    /** What each of [of] is, an issue or a pull request, as `r0`, `r1`… Only reads. */
    fun references(host: String, of: List<Reference>, extended: Boolean = true): List<String> {
        require(of.isNotEmpty())
        val asked = of.withIndex().joinToString(" ") { (at, it) ->
            "r$at: repository(owner: \$o$at, name: \$n$at) { issueOrPullRequest(number: ${it.number}) { __typename " +
                "... on Issue { $LINK ${if (extended) "$STATUS " else ""}} ... on PullRequest { number title url state isDraft } } }"
        }
        return listOf("api", "graphql", "--hostname", host) +
            of.flatMapIndexed { at, it -> listOf("-f", "o$at=${it.repo.owner}", "-f", "n$at=${it.repo.name}") } +
            listOf("-f", "query=query(${of.indices.joinToString { "\$o$it: String!, \$n$it: String!" }}) { $asked }")
    }

    // ---- what changes them:

    /** [body] null: it stays as it is. */
    fun edit(url: String, title: String, body: String?): List<String> =
        listOf("issue", "edit", url, "--title", title) + if (body == null) emptyList() else listOf("--body", body)

    fun comment(url: String, body: String): List<String> = listOf("issue", "comment", url, "--body", body)

    /** [comment]: said before closing it. */
    fun close(url: String, reason: CloseReason, comment: String?): List<String> =
        listOf("issue", "close", url, "--reason", reason.flag) + if (comment.isNullOrBlank()) emptyList() else listOf("--comment", comment)

    fun reopen(url: String): List<String> = listOf("issue", "reopen", url)
}
