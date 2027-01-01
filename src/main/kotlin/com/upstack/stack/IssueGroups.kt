package com.upstack.stack

import com.upstack.UpstackBundle.message
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the issues of the list are put together by. Only what is loaded: GitHub has no way to ask for it. */
data class IssueGroup(val name: String) {
    val text: String get() = if (name.startsWith(FIELD)) name.removePrefix(FIELD) else message("issues.group.$name")

    /** Where [row] goes; null: it has none of this. */
    private fun valueOf(row: IssueRow): String? = when (this) {
        STATUS -> row.state.text
        TYPE -> row.type?.name
        // Several people are a group of their own: twice in the list it would seem two issues.
        ASSIGNEE -> row.assignees.takeIf { it.isNotEmpty() }?.joinToString()
        MILESTONE -> row.milestone?.title
        PARENT -> row.parent?.let { "#${it.number} ${it.title}" }
        else -> row.fields[name.removePrefix(FIELD)]
    }

    /**
     * [rows] in groups with their names, in the order they had. By status, what is under way goes first; what has no value, last.
     */
    fun group(rows: List<IssueRow>): List<Pair<String, List<IssueRow>>> {
        val groups = rows.groupBy(::valueOf).toList()
        return groups.sortedWith(compareBy({ it.first == null }, { if (this == STATUS) placeOf(it.second.first().state) else 0 }))
            .map { (value, all) -> (value ?: message("issues.group.none", text)) to all }
    }

    /** An open one without a status is not planned yet, whatever its colour. */
    private fun placeOf(state: IssueState): Int = PLACES.indexOf(if (state.open && state.status == null) IssueCategory.OTHER else state.category)

    companion object {
        private const val FIELD = "field."
        val OFF = IssueGroup("off")
        val STATUS = IssueGroup("status")
        val TYPE = IssueGroup("type")
        val ASSIGNEE = IssueGroup("assignee")
        val MILESTONE = IssueGroup("milestone")
        val PARENT = IssueGroup("parent")
        private val PLACES = listOf(IssueCategory.STARTED, IssueCategory.PLANNED, IssueCategory.OTHER, IssueCategory.BACKLOG,
            IssueCategory.COMPLETED, IssueCategory.NOT_PLANNED, IssueCategory.DUPLICATE)
        private val FIXED = listOf(OFF, STATUS, TYPE, ASSIGNEE, MILESTONE, PARENT)

        /** What was kept; one that is not known any more is none. */
        fun of(name: String?): IssueGroup = name?.let(::IssueGroup)?.takeIf { it in FIXED || it.name.startsWith(FIELD) } ?: OFF

        /** The ones there are for [rows]: also each field that some of them have. */
        fun all(rows: List<IssueRow>): List<IssueGroup> = FIXED + rows.flatMap { it.fields.keys }.distinct().sorted().map { IssueGroup(FIELD + it) }
    }
}

/** A search with a name, of one repository. The saved views of GitHub cannot be read from outside: these are of this project. */
data class SavedView(val name: String, val view: IssueView, val text: String, val group: IssueGroup) {
    companion object {
        fun write(all: List<SavedView>): String = buildJsonArray {
            all.forEach { add(buildJsonObject { put("name", it.name); put("view", it.view.name); put("text", it.text); put("group", it.group.name) }) }
        }.toString()

        /** One that cannot be read is left out. */
        fun read(text: String?): List<SavedView> = (text?.let(::parseJson) as? JsonArray)?.mapNotNull { node ->
            val one = node as? JsonObject ?: return@mapNotNull null
            SavedView(one.string("name") ?: return@mapNotNull null, IssueView.of(one.string("view")) ?: return@mapNotNull null,
                one.string("text").orEmpty(), IssueGroup.of(one.string("group")))
        }.orEmpty()
    }
}
