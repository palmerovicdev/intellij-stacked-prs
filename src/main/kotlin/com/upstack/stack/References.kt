package com.upstack.stack

import com.upstack.UpstackBundle.message
import kotlinx.serialization.json.JsonObject

/** An issue or a pull request by its number: only GitHub knows which of the two `#12` is. */
data class Reference(val repo: GitHubRepo, val number: Int)

/** What a [Reference] is. */
sealed interface Named {
    data class AnIssue(val title: String, val url: String, val state: IssueState, val id: String = "") : Named
    data class APullRequest(val title: String, val url: String, val state: PullRequestState, val draft: Boolean) : Named

    /** It is not there, or this login cannot see it. */
    data object Unreadable : Named

    /** Its title and how it is, to say them next to its number; null when it could not be read. */
    val said: Pair<String, String>? get() = when (this) {
        is AnIssue -> title to state.text
        is APullRequest -> title to message(if (draft && state == PullRequestState.OPEN) "status.draft" else "status.${state.name.lowercase()}")
        Unreadable -> null
    }

    companion object {
        internal fun parse(node: JsonObject): Named? {
            val title = node.string("title") ?: return null
            val url = node.string("url") ?: return null
            if (node.string("__typename") != "PullRequest") return AnIssue(title, url, IssueState.parse(node), node.string("id").orEmpty())
            return APullRequest(title, url, PullRequestState.entries.firstOrNull { it.name == node.string("state") } ?: return null, node.bool("isDraft") == true)
        }
    }
}

object References {
    private val PAGE = Regex("""^https://([^/\s]+)/([^/\s?#]+)/([^/\s?#]+)/(?:issues|pull)/([0-9]{1,9})/?(?:[?#]\S*)?$""")
    private val LINK = Regex("<a href=\"([^\"]+)\"")

    /** The issue or pull request whose page is at [address]; null when it is another thing, as the files of one. */
    fun parse(address: String): Reference? {
        val (host, owner, name, number) = PAGE.matchEntire(address.trim())?.destructured ?: return null
        return Reference(GitHubRepo(host, owner, name), number.toIntOrNull()?.takeIf { it > 0 } ?: return null)
    }

    /** What [body] names, once each. [repository]: the address of the one `#12` is of. */
    fun of(body: String, repository: String): List<Reference> =
        if ('#' !in body && "GH-" !in body && "://" !in body) emptyList()
        else LINK.findAll(ReviewMarkdown.html(body, repository)).mapNotNull { parse(it.groupValues[1]) }.distinct().toList()
}
