package com.upstack.gh

import com.upstack.stack.GitHubRepo
import com.upstack.stack.ManagedLabel
import com.upstack.stack.ManagedMilestone

/** The `gh` arguments of what a repository has for all its issues: its labels, its milestones and its projects. */
object RepositoryCommands {
    /** The labels, with how much each one is used. Only reads. */
    fun labels(repo: GitHubRepo): List<String> = IssueCommands.onRepository(repo, "viewerPermission labels(first: 100, orderBy: {field: NAME, direction: ASC}) { pageInfo { hasNextPage } nodes { name color description " +
        "issues(states: OPEN) { totalCount } pullRequests(states: OPEN) { totalCount } all: issues { totalCount } } }")

    /** [before]: the name of the one that changes; null: it is a new one. */
    fun saveLabel(repo: GitHubRepo, before: String?, label: ManagedLabel): List<String> =
        (if (before == null) listOf("label", "create", label.name) else listOf("label", "edit", before)) + listOf("--repo", repo.cliName) +
            (if (before != null && before != label.name) listOf("--name", label.name) else emptyList()) + listOf("--color", label.color, "--description", label.about)

    fun deleteLabel(repo: GitHubRepo, name: String): List<String> = listOf("label", "delete", name, "--yes", "--repo", repo.cliName)

    /** The milestones, with what is done of each one. Only reads. */
    fun milestones(repo: GitHubRepo): List<String> = IssueCommands.onRepository(repo, "viewerPermission milestones(first: 100, orderBy: {field: DUE_DATE, direction: ASC}) { pageInfo { hasNextPage } nodes { " +
        "number title description dueOn state url openIssueCount closedIssueCount } }")

    private fun milestone(repo: GitHubRepo, method: String, number: Int?): List<String> =
        listOf("api", "--hostname", repo.host, "--method", method, "repos/${repo.owner}/${repo.name}/milestones" + if (number == null) "" else "/$number")

    /** [number]: the one that changes; null: it is a new one. */
    fun saveMilestone(repo: GitHubRepo, number: Int?, milestone: ManagedMilestone): List<String> =
        milestone(repo, if (number == null) "POST" else "PATCH", number) + listOf("-f", "title=${milestone.title}", "-f", "description=${milestone.about}") + when {
            // At noon: GitHub keeps the day of another time zone.
            milestone.due.isNotEmpty() -> listOf("-f", "due_on=${milestone.due}T12:00:00Z")
            number != null -> listOf("-F", "due_on=null")
            else -> emptyList()
        }

    fun openMilestone(repo: GitHubRepo, number: Int, open: Boolean): List<String> = milestone(repo, "PATCH", number) + listOf("-f", "state=${if (open) "open" else "closed"}")

    private val MILESTONES = Regex("^repos/[^/]+/[^/]+/milestones(/\\d+)?$")

    /** [args] changes the labels or the milestones of a repository: what was kept of them is old. */
    fun changesProperties(args: List<String>): Boolean = args.firstOrNull() == "label" || (args.firstOrNull() == "api" && "--method" in args && args.any(MILESTONES::containsMatchIn))

    fun deleteMilestone(repo: GitHubRepo, number: Int): List<String> = milestone(repo, "DELETE", number)

    /** The repositories of the same owner, where an issue may go. Only reads. */
    fun siblings(repo: GitHubRepo): List<String> = listOf("repo", "list", if (repo.host == "github.com") repo.owner else "${repo.host}/${repo.owner}",
        "--no-archived", "--limit", "200", "--json", "nameWithOwner,hasIssuesEnabled")

    // ---- projects. The login needs the scope `project`:

    private const val PROJECT = "id title url viewerCanUpdate"

    /** The open projects of the repository and of its owner, with their columns. Only reads. */
    fun projects(repo: GitHubRepo): List<String> {
        val all = "projectsV2(first: 50, query: \"is:open\") { nodes { $PROJECT field(name: \"Status\") { ... on ProjectV2SingleSelectField { id options { id name } } } } }"
        return IssueCommands.onRepository(repo, "$all owner { ... on ProjectV2Owner { $all } }")
    }

    /** The projects the issue is in, and its column in each. Only reads. */
    fun projectsOf(repo: GitHubRepo, number: Int): List<String> = IssueCommands.onIssue(repo, number, "", "projectItems(first: 50) { nodes { id project { $PROJECT } " +
        "fieldValueByName(name: \"Status\") { ... on ProjectV2ItemFieldSingleSelectValue { name } } } }")

    fun addToProject(repo: GitHubRepo, project: String, id: String): List<String> = IssueCommands.write(repo, listOf("project" to project, "id" to id),
        "mutation(\$project: ID!, \$id: ID!) { addProjectV2ItemById(input: {projectId: \$project, contentId: \$id}) { clientMutationId } }")

    /** [item]: the issue in that project, which has an id of its own. */
    fun leaveProject(repo: GitHubRepo, project: String, item: String): List<String> = IssueCommands.write(repo, listOf("project" to project, "item" to item),
        "mutation(\$project: ID!, \$item: ID!) { deleteProjectV2Item(input: {projectId: \$project, itemId: \$item}) { clientMutationId } }")

    /** [column]: null takes it out of the one it is in. */
    fun setColumn(repo: GitHubRepo, project: String, item: String, field: String, column: String?): List<String> {
        val given = listOf("project" to project, "item" to item, "field" to field)
        val where = "projectId: \$project, itemId: \$item, fieldId: \$field"
        return if (column == null) IssueCommands.write(repo, given, "mutation(\$project: ID!, \$item: ID!, \$field: ID!) { clearProjectV2ItemFieldValue(input: {$where}) { clientMutationId } }")
        else IssueCommands.write(repo, given + ("column" to column),
            "mutation(\$project: ID!, \$item: ID!, \$field: ID!, \$column: String!) { updateProjectV2ItemFieldValue(input: {$where, value: {singleSelectOptionId: \$column}}) { clientMutationId } }")
    }
}
