package com.upstack.stack

import com.upstack.UpstackBundle.message
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** What an agent proposes to change in an issue, which waits for somebody to accept it. */
data class Suggestion(
    /** As GitHub calls it: `LABEL`. */
    val kind: String,
    /** The label, the type, the person or the field it is about: how the answer names it, and its id. */
    val about: Pair<String, String>?,
    /** What would change, in words. */
    val text: String, val why: String?,
    /** Who proposes it: the id, and the login. */
    val actor: String, val who: String,
) {
    companion object {
        /** null for a kind that is not known here. */
        internal fun parse(node: JsonObject): Suggestion? {
            val actor = node.obj("actor") ?: return null
            fun one(kind: String, about: Pair<String, String>?, text: String): Suggestion? =
                Suggestion(kind, about, text.trim(), node.string("rationale")?.takeIf { it.isNotBlank() }, actor.string("id") ?: return null, actor.string("login") ?: return null)
            fun named(kind: String, key: String, name: String, field: String, text: (String) -> String): Suggestion? {
                val of = node.obj(key) ?: return null
                return one(kind, field to (of.string("id") ?: return null), text(of.string(name) ?: return null))
            }
            return when (node.string("__typename")) {
                "PendingLabelSuggestion" -> named("LABEL", "label", "name", "labelId") { message("issue.suggest.label", it) }
                "PendingTypeSuggestion" -> named("TYPE", "issueType", "name", "issueTypeId") { message("issue.suggest.type", it) }
                "PendingAssigneeSuggestion" -> named("ASSIGNEE", "assignee", "login", "assigneeId") { message("issue.suggest.assignee", it) }
                "PendingFieldSuggestion" -> named("FIELD", "issueField", "name", "issueFieldId") { message("issue.suggest.field", it, node.string("suggestedValue").orEmpty()) }
                "PendingCloseSuggestion" -> one("CLOSE", null, message("issue.suggest.close", node.string("reason").orEmpty().lowercase().replace('_', ' ')))
                else -> null
            }
        }
    }
}

/** What a text said after a change. [text]: null when somebody deleted that version from the history. */
data class TextVersion(val at: Instant?, val who: String?, val text: String?) {
    companion object {
        /** The newest first; none when it never changed. */
        fun parse(text: String): List<TextVersion>? = (parseJson(text) as? JsonObject)?.obj("data")?.obj("node")?.nodes("userContentEdits")
            ?.map { TextVersion(it.instant("editedAt"), it.obj("editor")?.string("login"), it.string("diff").takeIf { _ -> it.string("deletedAt") == null }) }
    }
}

/** A document or a link attached to an issue. [kind]: `generic`, `plan`, `link` or `embedded_html`. */
data class IssueArtifact(val number: Int, val name: String, val kind: String, val url: String, val at: Instant?, val who: String?) {
    /** Its text can be read here. */
    val isText: Boolean get() = kind != "link"

    companion object {
        fun parse(text: String): List<IssueArtifact>? = (parseJson(text) as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { one ->
            IssueArtifact(one.int("number") ?: return@mapNotNull null, one.string("name") ?: return@mapNotNull null, one.string("type").orEmpty().lowercase(),
                one.string("url") ?: return@mapNotNull null, one.instant("updatedAt"), one.obj("creator")?.string("login"))
        }

        /** What it says; of a link, where it goes. */
        fun body(text: String): String? = (parseJson(text) as? JsonObject)?.string("body")
    }
}

/** The same change for several issues. */
object Refusals {
    private val ONE = Regex("^\\s*failed to update (\\S+): (.*)$")

    /** Why each of [urls] could not be changed, from what gh said. When it names none, none changed. */
    fun of(error: String, urls: List<String>): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        for (line in error.lines()) {
            val (url, why) = ONE.matchEntire(line)?.destructured ?: run {
                // The end of a reason of more than a line.
                if (!line.startsWith("failed to update") && line.isNotBlank()) found.keys.lastOrNull()?.let { found[it] = "${found[it]} ${line.trim()}" }
                null
            } ?: continue
            if (url in urls) found[url] = why
        }
        return found.ifEmpty { error.lines().first().let { why -> urls.associateWith { why } } }
    }
}

/** A new issue that starts from what there is. */
object IssueStarts {
    private const val MOST_TITLE = 100

    /** With what [issue] has: not its relations nor its comments. */
    fun copyOf(issue: Issue): IssueDraft = with(issue.row) { IssueDraft(title, issue.body.replace("\r\n", "\n"), labels.map { it.name }, assignees, milestone?.title, type?.name) }

    /** About a comment, as *Reference in new issue* of GitHub. */
    fun about(who: String?, body: String, url: String): IssueDraft {
        val lines = body.replace("\r\n", "\n").trimEnd().lines()
        val title = lines.map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().trimStart('#', '>', '-', '*', ' ').take(MOST_TITLE)
        return IssueDraft(title, lines.joinToString("\n") { "> $it" } + "\n\n" + message("issue.about.from", who ?: "ghost", url))
    }
}
