package com.upstack.stack

import kotlinx.serialization.json.JsonObject

/** A project of GitHub. [columns]: the id of its field *Status* and what it can be, when it has it. */
data class IssueProject(val id: String, val title: String, val url: String, val canUpdate: Boolean, val columns: Pair<String, List<FieldOption>>?) {
    companion object {
        internal fun parse(node: JsonObject): IssueProject? = IssueProject(
            node.string("id") ?: return null, node.string("title") ?: return null, node.string("url") ?: return null, node.bool("viewerCanUpdate") == true,
            node.obj("field")?.let { field -> field.string("id")?.let { id ->
                id to field.objects("options").mapNotNull { one -> one.string("id")?.let { FieldOption(it, one.string("name") ?: return@mapNotNull null) } }
            } },
        )

        /** The ones of the repository first, and then the ones of its owner. */
        fun all(text: String): List<IssueProject>? {
            val repo = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository") ?: return null
            return (repo.nodes("projectsV2") + repo.obj("owner")?.nodes("projectsV2").orEmpty()).mapNotNull(::parse).distinctBy { it.id }
        }

        /** The login cannot read projects, or change them. */
        fun needsScope(error: String): Boolean = "scope" in error && "project" in error
    }
}

/** An issue in a project. [id]: of the issue in it. [column]: where it is, by its name. */
data class ProjectPlace(val id: String, val project: IssueProject, val column: String?) {
    companion object {
        fun all(text: String): List<ProjectPlace>? = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository")?.obj("issue")?.nodes("projectItems")?.mapNotNull { one ->
            ProjectPlace(one.string("id") ?: return@mapNotNull null, one.obj("project")?.let(IssueProject::parse) ?: return@mapNotNull null, one.obj("fieldValueByName")?.string("name"))
        }
    }
}
