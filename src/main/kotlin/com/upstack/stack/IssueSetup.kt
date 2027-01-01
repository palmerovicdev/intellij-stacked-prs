package com.upstack.stack

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One of the statuses an owner has, as `In progress`. */
data class IssueStatus(val id: String, val name: String, val category: IssueCategory)

/** What can be written in a field of the issues of an organization. */
enum class FieldKind(internal val type: String) { ONE("SingleSelect"), SEVERAL("MultiSelect"), TEXT("Text"), NUMBER("Number"), DATE("Date") }

data class FieldOption(val id: String, val name: String)

/** `Priority`, and what it can be. */
data class IssueField(val id: String, val name: String, val kind: FieldKind, val options: List<FieldOption>) {
    /** Whether [text], not empty, is something it can say. */
    fun takes(text: String): Boolean = when (kind) {
        FieldKind.NUMBER -> text.trim().toDoubleOrNull()?.isFinite() == true
        FieldKind.DATE -> try { java.time.LocalDate.parse(text.trim()); true } catch (_: java.time.DateTimeException) { false }
        else -> true
    }

    companion object {
        internal fun parse(node: JsonObject): IssueField? {
            val kind = FieldKind.entries.firstOrNull { "IssueField${it.type}" == node.string("__typename") } ?: return null
            return IssueField(node.string("id") ?: return null, node.string("name") ?: return null, kind, node.objects("options").mapNotNull { one ->
                one.string("id")?.let { FieldOption(it, one.string("name") ?: return@mapNotNull null) }
            })
        }
    }
}

/** A text to start an issue from. */
data class IssueTemplate(
    val name: String, val about: String, val title: String, val body: String, val type: String?, val labels: List<String>, val assignees: List<String>,
)

/** Another place to ask, as a forum. */
data class ContactLink(val name: String, val about: String, val url: String)

/** What a repository offers for its issues. Empty what its server does not have. */
data class IssueSetup(
    val canCreate: Boolean,
    /** An issue can be opened without a template. */
    val blank: Boolean,
    val statuses: List<IssueStatus>, val types: List<PrLabel>, val fields: List<IssueField>,
    /** The ones that can be assigned besides the people, as Copilot. */
    val agents: List<String>,
    val templates: List<IssueTemplate>, val contacts: List<ContactLink>,
    val forms: List<IssueForm> = emptyList(),
) {
    /** There is something to choose before writing one. */
    val hasStarts: Boolean get() = !blank || templates.isNotEmpty() || forms.isNotEmpty() || contacts.isNotEmpty()

    companion object {
        private val FORM = Regex("\\.ya?ml$", RegexOption.IGNORE_CASE)

        fun parse(text: String): IssueSetup? {
            val repo = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository") ?: return null
            return IssueSetup(
                repo.bool("viewerCanCreateIssues") != false, repo.bool("isBlankIssuesEnabled") != false,
                repo.nodes("planningStatuses").mapNotNull { one ->
                    IssueStatus(one.string("id") ?: return@mapNotNull null, one.string("name") ?: return@mapNotNull null, IssueCategory.of(one.obj("category")?.string("key")))
                },
                repo.nodes("issueTypes").mapNotNull(IssueRow::label), repo.nodes("issueFields").mapNotNull(IssueField::parse),
                repo.nodes("suggestedActors").filter { it.string("__typename") == "Bot" }.mapNotNull { it.string("login") },
                repo.objects("issueTemplates").mapNotNull { one ->
                    IssueTemplate(one.string("name") ?: return@mapNotNull null, one.string("about").orEmpty(), one.string("title").orEmpty(), one.string("body").orEmpty().replace("\r\n", "\n"),
                        one.obj("type")?.string("name"), one.nodes("labels").mapNotNull { it.string("name") }, one.nodes("assignees").mapNotNull { it.string("login") })
                },
                repo.objects("contactLinks").mapNotNull { one ->
                    ContactLink(one.string("name") ?: return@mapNotNull null, one.string("about").orEmpty(), one.string("url") ?: return@mapNotNull null)
                },
                repo.obj("forms")?.objects("entries").orEmpty().filter { it.string("name").orEmpty().let { name -> FORM.containsMatchIn(name) && !name.startsWith("config.") } }
                    .mapNotNull { one -> one.obj("object")?.string("text")?.let(IssueForm::parse) },
            )
        }
    }
}

/** The objects of the list [key], which is not in pages. */
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
