package com.upstack.stack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.format.DateTimeParseException

// How every answer of `gh api` is read: what is missing, or is of another kind, is null, and who reads says whether it can be.

/** null when [text] is not JSON. */
internal fun parseJson(text: String): JsonElement? = try { Json.parseToJsonElement(text) } catch (_: IllegalArgumentException) { null }

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.instant(key: String): Instant? = string(key)?.let { try { Instant.parse(it) } catch (_: DateTimeParseException) { null } }

/** The `nodes` of the connection [key], without the ones GitHub gives as null. */
internal fun JsonObject.nodes(key: String): List<JsonObject> = obj(key)?.nodesOf().orEmpty()
internal fun JsonObject.nodesOf(): List<JsonObject> = (this["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

/** What `data.repository.pullRequest` has in this answer. */
internal val JsonObject.pullRequest: JsonObject? get() = obj("data")?.obj("repository")?.obj("pullRequest")

/** The pages of a `gh api graphql --paginate --slurp`; null when there is none, or one came with errors. */
internal fun graphQlPages(text: String): List<JsonObject>? {
    val pages = (parseJson(text) as? JsonArray)?.takeIf { it.isNotEmpty() } ?: return null
    return pages.map { element ->
        (element as? JsonObject)?.takeIf { (it["errors"] as? JsonArray).isNullOrEmpty() } ?: return null
    }
}

/** Whether this connection, in the page [index] of [last], says there is another one only if it is not the last: none is missing. */
internal fun JsonObject.isPage(index: Int, last: Int): Boolean = obj("pageInfo")?.bool("hasNextPage") == (index < last)
