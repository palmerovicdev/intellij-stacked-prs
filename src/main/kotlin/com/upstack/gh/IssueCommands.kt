package com.upstack.gh

import com.upstack.stack.FieldKind
import com.upstack.stack.GitHubRepo
import com.upstack.stack.Issue
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueField
import com.upstack.stack.IssueRow
import com.upstack.stack.PrLabel
import com.upstack.stack.PrLink
import com.upstack.stack.Reference
import com.upstack.stack.Relation
import com.upstack.stack.Suggestion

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

    /** With its stack, where the server has them. */
    private fun pull(extended: Boolean): String = if (extended) "$PULL ${GhCommands.STACK_POSITION_FIELDS}" else PULL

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

    /** What the repository offers for its issues: templates and, where there are some, types, statuses and fields. Only reads. */
    fun setup(repo: GitHubRepo, extended: Boolean = true): List<String> = onRepository(repo, "isBlankIssuesEnabled contactLinks { name about url } " +
        "issueTemplates { name about title body ${if (extended) "type { name } " else ""}labels(first: 20) { nodes { name } } assignees(first: 10) { nodes { login } } } " +
        "forms: object(expression: \"HEAD:.github/ISSUE_TEMPLATE\") { ... on Tree { entries { name object { ... on Blob { text } } } } } " +
        if (!extended) "" else "viewerCanCreateIssues issueTypes(first: 50) { nodes { name color } } planningStatuses(first: 50) { nodes { id name category { key } } } " +
            "suggestedActors(first: 50, capabilities: [CAN_BE_ASSIGNED]) { nodes { __typename login } } " +
            "issueFields(first: 50) { nodes { __typename " + listOf("SingleSelect", "MultiSelect", "Text", "Number", "Date").joinToString(" ") {
                "... on IssueField$it { id name ${if ("Select" in it) "options { id name } " else ""}}" } + " } }")

    /** The open projects of the repository. Only reads, with a login that can. */
    fun projects(repo: GitHubRepo): List<String> =
        onRepository(repo, "projectsV2(first: 50, query: \"is:open\") { nodes { title number owner { ... on Organization { login } ... on User { login } } } }")

    /** The teams of its organization; a person has none. Only reads. */
    fun teams(repo: GitHubRepo): List<String> = onRepository(repo, "owner { ... on Organization { teams(first: 100) { nodes { combinedSlug name } } } }")

    internal fun onRepository(repo: GitHubRepo, fields: String): List<String> = listOf("api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}",
        "-f", "name=${repo.name}", "-f", "query=query(\$owner: String!, \$name: String!) { repository(owner: \$owner, name: \$name) { $fields } }")

    /** Everything the page of an issue shows, with the last hundred things that happened in it. Only reads. */
    fun issue(repo: GitHubRepo, number: Int, extended: Boolean = true): List<String> {
        val related = "nodes { $LINK repository { nameWithOwner } $STATUS }"
        val new = "$STATUS isPinned issueType { name color } parent { $LINK repository { nameWithOwner } $STATUS } " +
            "subIssuesSummary { total completed } subIssues(first: 100) { $related } blockedBy(first: 50) { nodes { $LINK repository { nameWithOwner } $STATUS closedByPullRequestsReferences(first: 5) { nodes { number state } } } } blocking(first: 50) { $related } " +
            "relatesTo(first: 50) { $related } duplicateOf { $LINK repository { nameWithOwner } $STATUS } pinnedIssueComment { issueComment { id } } " +
            "assignedActors(first: 20) { nodes { ... on User { login } ... on Bot { login } } } $VALUES viewerSubscription $SUGGESTIONS" +
            listOf("Label", "Assign", "SetMilestone", "SetStatus", "Type", "SetFields", "Delete").joinToString("") { "viewerCan$it " }
        return onIssue(repo, number, "viewer { login } ", "$LINK body createdAt updatedAt closedAt lastEditedAt locked " +
            "author { __typename login } editor { login } $REACTIONS labels(first: 100) { nodes { name color } } " +
            "assignees(first: 20) { nodes { login } } milestone { title url } comments { totalCount } " +
            "participants(first: 50) { totalCount nodes { login } } viewerCanUpdate viewerCanClose viewerCanReopen " + (if (extended) new else "") +
            "closedByPullRequestsReferences(first: 20, includeClosedPrs: true) { nodes { ${pull(extended)} } } linkedBranches(first: 20) { nodes { ref { name } } } " +
            "timelineItems(last: 100) { ${events(extended)} }", if (extended) FIELD_NAME + WHO else "")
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
            if (extended) " isPinned status { id } parent { number title state } subIssues(first: 100) { $few } blockedBy(first: 50) { $few } blocking(first: 50) { $few } " +
                "relatesTo(first: 50) { $few } linkedBranches(first: 20) { nodes { id } } viewerSubscription pinnedIssueComment { issueComment { id } }" else "")
    }

    internal fun onIssue(repo: GitHubRepo, number: Int, more: String, fields: String, fragment: String = "", before: String? = null): List<String> {
        require(number > 0)
        return listOf("api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number") +
            (if (before != null) listOf("-f", "before=$before") else emptyList()) +
            listOf("-f", "query=query(\$owner: String!, \$name: String!, \$number: Int!${if (before != null) ", \$before: String!" else ""}) { " +
                "${more}repository(owner: \$owner, name: \$name) { issue(number: \$number) { $fields } } }$fragment")
    }

    private fun events(extended: Boolean): String {
        fun on(type: String, more: String = "") = "... on $type { createdAt actor { login } $more} "
        fun named(whole: Boolean) = "{ ... on Issue { number title url } ... on PullRequest { ${pull(whole)} } } "
        val named = "{ ... on Issue { number title url } ... on PullRequest { number title url } } "
        val person = "assignee { ... on User { login } ... on Bot { login } } "
        return "totalCount pageInfo { hasPreviousPage startCursor } nodes { __typename ... on Node { id } " +
            "... on IssueComment { body url createdAt author { __typename login } authorAssociation lastEditedAt viewerCanUpdate isMinimized minimizedReason viewerCanDelete viewerCanMinimize $REACTIONS } " +
            on("LabeledEvent", "label { name color } ") + on("UnlabeledEvent", "label { name color } ") +
            on("AssignedEvent", person) + on("UnassignedEvent", person) +
            on("ClosedEvent", "stateReason closer { __typename ... on PullRequest { number title url } ... on Commit { abbreviatedOid messageHeadline url } } ") +
            on("ReopenedEvent") + on("RenamedTitleEvent", "previousTitle currentTitle ") +
            on("MilestonedEvent", "milestoneTitle ") + on("DemilestonedEvent", "milestoneTitle ") +
            on("CrossReferencedEvent", "willCloseTarget source ${named(extended)}") +
            on("ReferencedEvent", "commit { abbreviatedOid messageHeadline url } ") +
            on("ConnectedEvent", "source ${named(extended)}") + on("DisconnectedEvent", "source $named") +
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

    /** What agents propose and nobody answered yet. */
    private val SUGGESTIONS = "pendingSuggestions { __typename " +
        "... on PendingAssigneeSuggestion { rationale actor { ...Who } assignee { ... on User { id login } ... on Bot { id login } } } " +
        "... on PendingCloseSuggestion { rationale actor { ...Who } reason: stateReason } " +
        "... on PendingFieldSuggestion { rationale actor { ...Who } suggestedValue issueField { " +
        listOf("SingleSelect", "MultiSelect", "Text", "Number", "Date").joinToString(" ") { "... on IssueField$it { id name }" } + " } } " +
        "... on PendingLabelSuggestion { rationale actor { ...Who } label { id name } } " +
        "... on PendingTypeSuggestion { rationale actor { ...Who } issueType { id name } } } "
    private const val WHO = " fragment Who on Actor { login ... on User { id } ... on Bot { id } }"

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

    fun editBody(url: String, body: String): List<String> = listOf("issue", "edit", url, "--body", body)

    /** The same [change] in all of [urls], of one repository. gh says which ones GitHub refused, and changes the rest. */
    fun edit(urls: List<String>, change: IssueChange): List<String> = listOf("issue", "edit") + urls + change.flags
    fun edit(url: String, change: IssueChange): List<String> = edit(listOf(url), change)

    fun comment(url: String, body: String): List<String> = listOf("issue", "comment", url, "--body", body)

    /** [comment]: said before closing it. */
    fun close(url: String, reason: CloseReason, comment: String?): List<String> =
        listOf("issue", "close", url, "--reason", reason.flag) + said(comment)

    /** [of]: the address of the one it repeats. */
    fun closeAsDuplicate(url: String, of: String, comment: String? = null): List<String> = listOf("issue", "close", url, "--duplicate-of", of) + said(comment)

    fun reopen(url: String, comment: String? = null): List<String> = listOf("issue", "reopen", url) + said(comment)

    private fun said(comment: String?): List<String> = if (comment.isNullOrBlank()) emptyList() else listOf("--comment", comment)

    /** [of]: the id of the one it was a duplicate of. */
    fun unmarkDuplicate(repo: GitHubRepo, id: String, of: String): List<String> = write(repo, listOf("id" to id, "of" to of),
        "mutation(\$id: ID!, \$of: ID!) { unmarkIssueAsDuplicate(input: {duplicateId: \$id, canonicalId: \$of}) { clientMutationId } }")

    /** Ties the issue [id] to the pull request [pull], which closes it when it gets in, or unties it. Its description stays as it is. */
    fun tie(repo: GitHubRepo, id: String, pull: String, add: Boolean): List<String> = write(repo, listOf("id" to id, "pull" to pull),
        "mutation(\$id: ID!, \$pull: ID!) { ${if (add) "add" else "remove"}CloseIssueReferences(input: {issueId: \$id, pullRequestIds: [\$pull]}) { clientMutationId } }")

    /** What each of [asked] is part of, as `r0`, `r1`…: its parent, the one of that, up to the first. Only reads. */
    fun chains(host: String, asked: List<Reference>): List<String> {
        // GitHub takes eight levels.
        val parents = (1..8).fold("") { inner, _ -> "parent { $LINK $inner} " }
        val fields = asked.withIndex().flatMap { (at, one) -> listOf("-f", "o$at=${one.repo.owner}", "-f", "n$at=${one.repo.name}") }
        val variables = asked.indices.joinToString(", ") { "\$o$it: String!, \$n$it: String!" }
        val all = asked.withIndex().joinToString("") { (at, one) -> "r$at: repository(owner: \$o$at, name: \$n$at) { issue(number: ${one.number}) { $parents} } " }
        return listOf("api", "graphql", "--hostname", host) + fields + listOf("-f", "query=query($variables) { $all}")
    }

    /** Ties the issue ([id], [url]) to another one, which is [relation] to it, or unties them. [moves]: that one is part of another issue now. */
    fun relate(repo: GitHubRepo, id: String, url: String, relation: Relation, other: String, otherUrl: String, add: Boolean, moves: Boolean): List<String> {
        fun edit(url: String, flag: String, vararg value: String) = listOf("issue", "edit", url, flag) + value
        return when (relation) {
            Relation.PARENT -> if (add) edit(url, "--parent", otherUrl) else edit(url, "--remove-parent")
            // Only this way it leaves the one it is in.
            Relation.CHILD -> if (add && moves) edit(otherUrl, "--parent", url) else edit(url, if (add) "--add-sub-issue" else "--remove-sub-issue", otherUrl)
            Relation.BLOCKED_BY -> edit(url, if (add) "--add-blocked-by" else "--remove-blocked-by", otherUrl)
            Relation.BLOCKING -> edit(url, if (add) "--add-blocking" else "--remove-blocking", otherUrl)
            Relation.RELATED -> write(repo, listOf("id" to id, "other" to other),
                "mutation(\$id: ID!, \$other: ID!) { ${if (add) "add" else "remove"}RelatesTo(input: {issueId: \$id, relatedIssueId: \$other}) { clientMutationId } }")
        }
    }

    /** Puts the sub-issue [child] of [id] right after [other], or before it. */
    fun reorder(repo: GitHubRepo, id: String, child: String, other: String, after: Boolean): List<String> = write(repo, listOf("id" to id, "child" to child, "other" to other),
        "mutation(\$id: ID!, \$child: ID!, \$other: ID!) { reprioritizeSubIssue(input: {issueId: \$id, subIssueId: \$child, ${if (after) "afterId" else "beforeId"}: \$other}) { clientMutationId } }")

    /** A branch on GitHub, tied to the issue, and here, where it is checked out. */
    fun develop(url: String, branch: String, base: String?): List<String> =
        listOf("issue", "develop", url, "--name", branch) + (if (base == null) emptyList() else listOf("--base", base)) + "--checkout"

    /** What has happened in the issues that are of whoever is logged in: the ones they opened, have, were named in or commented. Only reads. */
    fun watched(repo: GitHubRepo, extended: Boolean = true): List<String> {
        val events = "timelineItems(last: 20, itemTypes: [ASSIGNED_EVENT, CLOSED_EVENT${if (extended) ", BLOCKED_BY_REMOVED_EVENT" else ""}]) { nodes { __typename " +
            "... on AssignedEvent { createdAt actor { login } assignee { ... on User { login } } } ... on ClosedEvent { createdAt actor { login } } " +
            (if (extended) "... on BlockedByRemovedEvent { createdAt actor { login } } " else "") + "} } " + if (extended) "blockedBy(first: 20) { nodes { url state } } " else ""
        return listOf("api", "graphql", "--hostname", repo.host, "-f", "search=repo:${repo.owner}/${repo.name} is:issue involves:@me sort:updated-desc",
            "-f", "query=query(\$search: String!) { viewer { login } search(type: ISSUE, first: 50, query: \$search) { nodes { ... on Issue { $LINK " +
                "comments(last: 10) { nodes { viewerDidAuthor createdAt bodyText author { __typename login } } } $events} } } }")
    }

    fun setStatus(repo: GitHubRepo, id: String, status: String): List<String> = write(repo, listOf("id" to id, "status" to status),
        "mutation(\$id: ID!, \$status: ID!) { setIssueStatus(input: {issueId: \$id, statusId: \$status}) { clientMutationId } }")

    /** [values]: the ids of the chosen options, or what is written; none takes it out. */
    fun setField(repo: GitHubRepo, id: String, field: String, kind: FieldKind, values: List<String>): List<String> {
        val given = mutableListOf("id" to id, "field" to field)
        val variables = StringBuilder("\$id: ID!, \$field: ID!")
        fun one(type: String, name: String, value: String): String {
            given += "value" to value
            variables.append(", \$value: $type!")
            return "$name: \$value"
        }
        val value = if (values.isEmpty()) "delete: true" else when (kind) {
            FieldKind.ONE -> one("ID", "singleSelectOptionId", values.single())
            FieldKind.TEXT -> one("String", "textValue", values.single())
            FieldKind.DATE -> one("String", "dateValue", values.single().trim())
            // gh has no way to give a number with decimals as one.
            FieldKind.NUMBER -> "numberValue: ${values.single().trim().toDouble()}"
            FieldKind.SEVERAL -> values.withIndex().joinToString(", ", "multiSelectOptionIds: [", "]") { (at, option) ->
                given += "v$at" to option
                variables.append(", \$v$at: ID!")
                "\$v$at"
            }
        }
        return write(repo, given, "mutation($variables) { setIssueFieldValue(input: {issueId: \$id, issueFields: [{fieldId: \$field, $value}]}) { clientMutationId } }")
    }

    /** [state]: `SUBSCRIBED`, `UNSUBSCRIBED` or `IGNORED`. It needs the scope `notifications`. */
    fun subscribe(repo: GitHubRepo, id: String, state: String): List<String> = write(repo, listOf("id" to id, "state" to state),
        "mutation(\$id: ID!, \$state: SubscriptionState!) { updateSubscription(input: {subscribableId: \$id, state: \$state}) { clientMutationId } }")

    /** Puts a comment over the others, or takes it back to its place. */
    fun pinComment(repo: GitHubRepo, id: String, pin: Boolean): List<String> = write(repo, listOf("id" to id),
        "mutation(\$id: ID!) { ${if (pin) "pin" else "unpin"}IssueComment(input: {issueCommentId: \$id}) { clientMutationId } }")

    /** Accepts what an agent proposed for the issue [id], or refuses it. */
    fun answer(repo: GitHubRepo, id: String, suggestion: Suggestion, accept: Boolean): List<String> {
        val about = suggestion.about
        return write(repo, listOf("id" to id, "actor" to suggestion.actor) + listOfNotNull(about?.let { "of" to it.second }),
            "mutation(\$id: ID!, \$actor: ID!${if (about == null) "" else ", \$of: ID!"}) { ${if (accept) "apply" else "reject"}PendingIssueSuggestions(input: {issueId: \$id, actorId: \$actor, " +
                "suggestions: [{kind: ${suggestion.kind}${if (about == null) "" else ", ${about.first}: \$of"}}]}) { clientMutationId } }")
    }

    /** The last hundred versions of the description of an issue or of a comment, the newest first. Only reads. */
    fun versions(repo: GitHubRepo, id: String): List<String> = "userContentEdits(first: 100) { nodes { editedAt diff deletedAt editor { login } } }".let { all ->
        write(repo, listOf("id" to id), "query(\$id: ID!) { node(id: \$id) { ... on Issue { $all } ... on IssueComment { $all } } }")
    }

    // ---- its files and its artifacts:

    /** [files]: images and videos, each with what it shows after `#`. In the description, or with [comment] in a new one. */
    fun attach(url: String, files: List<String>, comment: String?): List<String> =
        (if (comment == null) listOf("issue", "edit", url) else listOf("issue", "comment", url, "--body", comment)) + files.flatMap { listOf("--attach", it) }

    /** Only reads. */
    fun artifacts(url: String): List<String> = listOf("issue", "artifact", "list", url, "--json", "number,name,type,url,updatedAt,creator")
    fun artifact(url: String): List<String> = listOf("issue", "artifact", "view", url, "--json", "body")
    /** [what]: a file or an address. */
    fun addArtifact(url: String, what: String, name: String?): List<String> = listOf("issue", "artifact", "create", url, what) + if (name == null) emptyList() else listOf("--name", name)
    fun deleteArtifact(url: String): List<String> = listOf("issue", "artifact", "delete", url, "--yes")

    // ---- what is done with a whole one:

    /** Why a conversation is locked, as gh calls it. */
    val LOCKS: List<String> = listOf("off_topic", "resolved", "spam", "too_heated")
    fun lock(url: String, reason: String?): List<String> = listOf("issue", "lock", url) + if (reason == null) emptyList() else listOf("--reason", reason)
    fun unlock(url: String): List<String> = listOf("issue", "unlock", url)
    fun pin(url: String, pin: Boolean): List<String> = listOf("issue", if (pin) "pin" else "unpin", url)
    /** [to]: `owner/name`. It prints its new address. */
    fun transfer(url: String, to: String): List<String> = listOf("issue", "transfer", url, to)
    fun delete(url: String): List<String> = listOf("issue", "delete", url, "--yes")

    /** A new issue. It prints its address. */
    fun create(repo: GitHubRepo, draft: IssueDraft): List<String> = listOf("issue", "create", "--repo", repo.cliName, "--title", draft.title.trim(), "--body", draft.body) +
        draft.labels.flatMap { listOf("--label", it) } + draft.people.flatMap { listOf("--assignee", IssueChange.person(it)) } +
        (if (draft.milestone == null) emptyList() else listOf("--milestone", draft.milestone)) + (if (draft.type == null) emptyList() else listOf("--type", draft.type)) +
        if (draft.parent == null) emptyList() else listOf("--parent", draft.parent)

    internal fun write(repo: GitHubRepo, fields: List<Pair<String, String>>, text: String): List<String> =
        listOf("api", "graphql", "--hostname", repo.host) + fields.flatMap { (name, value) -> listOf("-f", "$name=$value") } + listOf("-f", "query=$text")
}

/** What changes of an issue besides its text: what is not named stays as it is. */
data class IssueChange(
    val addLabels: Collection<String> = emptyList(), val removeLabels: Collection<String> = emptyList(),
    /** `@me` is who is logged in. */
    val addPeople: Collection<String> = emptyList(), val removePeople: Collection<String> = emptyList(),
    /** Empty takes it out, as the type. */
    val milestone: String? = null, val type: String? = null,
) {
    internal val flags: List<String> get() = buildList {
        fun many(flag: String, all: Collection<String>) = all.forEach { add(flag); add(it) }
        fun one(name: String, value: String?) { if (value == null) return; if (value.isEmpty()) add("--remove-$name") else { add("--$name"); add(value) } }
        many("--add-label", addLabels); many("--remove-label", removeLabels)
        many("--add-assignee", addPeople.map(::person)); many("--remove-assignee", removePeople.map(::person))
        one("milestone", milestone); one("type", type)
    }

    /** [issue] once GitHub takes it, to see it at once. [viewer]: who is logged in. */
    fun on(issue: Issue): Issue = issue.copy(row = on(issue.row, issue.viewer))

    fun on(row: IssueRow, viewer: String?): IssueRow = row.copy(
        labels = (row.labels.filter { it.name !in removeLabels } + addLabels.map { PrLabel(it, "") }).distinctBy { it.name },
        assignees = (row.assignees.filter { it !in removePeople } + addPeople.map { if (it == "@me") viewer ?: it else it }).distinct(),
        milestone = when { milestone == null -> row.milestone; milestone.isEmpty() -> null; else -> PrLink(milestone, row.url) },
        type = when { type == null -> row.type; type.isEmpty() -> null; else -> PrLabel(type, "") },
    )

    companion object {
        /** What gh calls each one: Copilot has a name of its own. */
        internal fun person(login: String): String = if (login == "copilot-swe-agent") "@copilot" else login
    }
}
