package com.upstack.stack

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What closes it, as it was chosen in *Publish* the last time. */
enum class CloseWith { NOTHING, LAYER, STACK }

/** An issue and the branches of here that are for it. */
data class StartedIssue(val url: String, val title: String, val branches: List<String>, val closes: CloseWith = CloseWith.NOTHING) {
    val reference: Reference? get() = References.parse(url)

    /** `#12`, for a note. */
    val name: String get() = "#${reference?.number}"
}

/** Which issue each branch of each repository is for. Only this computer knows it; it survives closing the project. */
@Service(Service.Level.PROJECT)
@State(name = "UpstackStartedIssues", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class StartedIssues : PersistentStateComponent<StartedIssues.Saved> {
    private val all = LinkedHashMap<String, List<StartedIssue>>()
    private val _version = MutableStateFlow(0)

    /** Another number each time something of it changes. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /** The ones of the repository at [root]. */
    @Synchronized
    fun of(root: String): List<StartedIssue> = all[root].orEmpty()

    fun of(root: String, branch: String): List<StartedIssue> = of(root).filter { branch in it.branches }

    /** [branch] is for the issue at [url]. */
    fun start(root: String, url: String, title: String, branch: String) = change(root) { known ->
        val one = known.firstOrNull { it.url == url }
        if (one == null) known + StartedIssue(url, title, listOf(branch))
        else known.map { if (it !== one) it else it.copy(title = title, branches = (it.branches + branch).distinct()) }
    }

    fun stop(root: String, url: String, branch: String) = change(root) { known -> known.map { if (it.url == url) it.copy(branches = it.branches - branch) else it } }

    fun closeWith(root: String, url: String, closes: CloseWith) = change(root) { known -> known.map { if (it.url == url) it.copy(closes = closes) else it } }

    /** [old] is called [new] now or, with null, there is no such branch any more. */
    fun rename(root: String, old: String, new: String?) = change(root) { known -> known.map { one -> one.copy(branches = one.branches.mapNotNull { if (it == old) new else it }) } }

    @Synchronized
    private fun change(root: String, change: (List<StartedIssue>) -> List<StartedIssue>) {
        val now = change(all[root].orEmpty()).filter { it.branches.isNotEmpty() }
        if (now == all[root].orEmpty()) return
        if (now.isEmpty()) all -= root else all[root] = now
        _version.value++
    }

    @Synchronized
    override fun getState(): Saved = Saved().apply {
        all.forEach { (root, some) -> some.mapTo(issues) { one -> SavedIssue().apply { repository = root; url = one.url; title = one.title; closes = one.closes; branches = one.branches.toMutableList() } } }
    }

    @Synchronized
    override fun loadState(state: Saved) {
        all.clear()
        state.issues.groupBy { it.repository }.forEach { (root, some) -> all[root] = some.map { StartedIssue(it.url, it.title, it.branches.toList(), it.closes) } }
    }

    class Saved {
        @get:XCollection(style = XCollection.Style.v2)
        var issues: MutableList<SavedIssue> = ArrayList()
    }

    @Tag("issue")
    class SavedIssue {
        @get:Attribute var repository: String = ""
        @get:Attribute var url: String = ""
        @get:Attribute var title: String = ""
        @get:Attribute var closes: CloseWith = CloseWith.NOTHING
        @get:XCollection(style = XCollection.Style.v2, elementName = "branch", valueAttributeName = "name")
        var branches: MutableList<String> = ArrayList()
    }

    companion object {
        fun getInstance(project: Project): StartedIssues = project.service()
    }
}
