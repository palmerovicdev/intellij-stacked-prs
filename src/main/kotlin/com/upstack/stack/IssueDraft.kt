package com.upstack.stack

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A new issue while it is written. It is kept until GitHub has it. */
data class IssueDraft(
    val title: String = "", val body: String = "", val labels: List<String> = emptyList(), val people: List<String> = emptyList(),
    val milestone: String? = null, val type: String? = null,
    /** The address of the one it is part of. */
    val parent: String? = null,
) {
    /** Something would be lost with it. */
    val isWritten: Boolean get() = title.isNotBlank() || body.isNotBlank()

    fun write(): String = buildJsonObject {
        put("title", title); put("body", body)
        put("labels", buildJsonArray { labels.forEach { add(JsonPrimitive(it)) } }); put("people", buildJsonArray { people.forEach { add(JsonPrimitive(it)) } })
        milestone?.let { put("milestone", it) }
        type?.let { put("type", it) }
        parent?.let { put("parent", it) }
    }.toString()

    companion object {
        fun read(text: String?): IssueDraft? {
            val one = text?.let(::parseJson) as? JsonObject ?: return null
            fun names(key: String) = (one[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            return IssueDraft(one.string("title").orEmpty(), one.string("body").orEmpty(), names("labels"), names("people"), one.string("milestone"), one.string("type"), one.string("parent"))
        }

        fun from(template: IssueTemplate): IssueDraft = IssueDraft(template.title, template.body, template.labels, template.assignees, null, template.type)
    }
}
