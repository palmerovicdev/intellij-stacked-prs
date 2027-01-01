package com.upstack.stack

import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A stack as GitHub has it, whether or not its branches are local. [layers]: from the base up. */
data class PullRequestStack(val number: Int, val base: String, val layers: List<OpenPullRequest>)

sealed interface PullRequestStackRead {
    /** [stack] is null when the pull request is no longer in one. */
    data class Success(val stack: PullRequestStack?) : PullRequestStackRead
    /** [message] is null when gh answered something that is not a stack. */
    data class Failure(val message: String?) : PullRequestStackRead
}

object PullRequestStackReader {
    suspend fun read(repo: GitHubRepo, number: Int, run: suspend (List<String>) -> GhResult): PullRequestStackRead {
        val result = run(GhCommands.pullRequestStack(repo, number))
        return if (result.ok) parse(result.stdout) ?: PullRequestStackRead.Failure(null)
        else PullRequestStackRead.Failure(result.errorText)
    }

    fun parse(text: String): PullRequestStackRead.Success? {
        val root = parseJson(text) as? JsonObject ?: return null
        val pr = root.obj("data")?.obj("repository")?.obj("pullRequest") ?: return null
        val stack = pr["stack"] ?: return null
        if (stack !is JsonObject) return PullRequestStackRead.Success(null)
        val number = stack.int("number") ?: return null
        val size = stack.int("size") ?: return null
        val base = stack.string("baseRefName") ?: return null
        val nodes = stack.obj("entries")?.get("nodes") as? JsonArray ?: return null
        val layers = nodes.mapNotNull { node ->
            val entry = node as? JsonObject ?: return null
            // GitHub gives no pull request for one the user cannot see.
            val layer = entry.obj("pullRequest") ?: return@mapNotNull null
            OpenPullRequests.parseNode(layer, StackPosition(number, size, entry.int("position") ?: return null)) ?: return null
        }
        return PullRequestStackRead.Success(PullRequestStack(number, base, layers.sortedBy { it.stack?.position }))
    }
}
