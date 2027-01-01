package com.upstack.stack

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** All there are, but for the ones after the first hundred ([isCut]), and whether whoever looks can change them. */
data class Managed<T>(val all: List<T>, val canChange: Boolean, val isCut: Boolean = false) {
    companion object {
        internal fun <T> parse(text: String, key: String, one: (JsonObject) -> T?): Managed<T>? {
            val repo = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository") ?: return null
            // Triage is enough to give a label, not to change what there is.
            val some = repo.obj(key) ?: return null
            return Managed(some.nodesOf().mapNotNull(one), repo.string("viewerPermission") in setOf("WRITE", "MAINTAIN", "ADMIN"), some.obj("pageInfo")?.bool("hasNextPage") == true)
        }
    }
}

/** A label of the repository. [issues] and [pulls]: the open ones that have it; [allIssues]: the closed ones too. */
data class ManagedLabel(val name: String, val color: String, val about: String, val issues: Int = 0, val pulls: Int = 0, val allIssues: Int = 0) {
    companion object {
        fun all(text: String): Managed<ManagedLabel>? = Managed.parse(text, "labels") { one ->
            fun count(key: String) = one.obj(key)?.int("totalCount") ?: 0
            one.string("name")?.let { ManagedLabel(it, one.string("color").orEmpty(), one.string("description").orEmpty(), count("issues"), count("pullRequests"), count("all")) }
        }

        /** Six hexadecimal digits, with or without `#`, as GitHub wants them; null when it is something else. */
        fun color(text: String): String? = text.trim().removePrefix("#").takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.lowercase()
    }
}

/** A milestone. [due]: `2026-12-31`, or empty. */
data class ManagedMilestone(
    val number: Int, val title: String, val about: String, val due: String, val isOpen: Boolean = true, val url: String = "", val open: Int = 0, val closed: Int = 0,
) {
    /** What is done of it, of a hundred; null: there is nothing in it. */
    val done: Int? get() = if (open + closed == 0) null else closed * 100 / (open + closed)

    companion object {
        /** The open ones first. */
        fun all(text: String): Managed<ManagedMilestone>? = Managed.parse(text, "milestones") { one ->
            ManagedMilestone(one.int("number") ?: return@parse null, one.string("title") ?: return@parse null, one.string("description").orEmpty(), one.string("dueOn").orEmpty().take(10),
                one.string("state") == "OPEN", one.string("url").orEmpty(), one.int("openIssueCount") ?: 0, one.int("closedIssueCount") ?: 0)
        }?.let { read -> read.copy(all = read.all.sortedBy { !it.isOpen }) }
    }
}

/** The repositories of the same owner that take issues, but for [own], as `owner/name`. */
fun siblingsOf(own: GitHubRepo, text: String): List<String>? = (parseJson(text) as? JsonArray)?.filterIsInstance<JsonObject>()
    ?.filter { it.bool("hasIssuesEnabled") == true }?.mapNotNull { it.string("nameWithOwner") }?.filter { !it.equals("${own.owner}/${own.name}", ignoreCase = true) }
