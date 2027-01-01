package com.upstack.stack

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import java.time.Instant

/**
 * What the page of each pull request read last, while the project is open: closing its tab and opening it again
 * shows that at once, and reads GitHub behind. Nothing that merges, closes or publishes starts from here: that is always asked again.
 */
@Service(Service.Level.PROJECT)
class PullRequestMemory {

    data class Page(
        val overview: PullRequestOverview, val threads: List<ReviewThread>?, val checks: List<OverviewCheck>?,
        /** null when the login cannot read them; [projectsRead] tells that from not having asked. */
        val projects: List<PrLink>?, val projectsRead: Boolean, val readAt: Instant,
    )

    private val pages = object : LinkedHashMap<String, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Page>): Boolean = size > PAGES
    }

    @Synchronized
    fun page(url: String): Page? = pages[url]

    @Synchronized
    fun keep(url: String, page: Page) { pages[url] = page }

    companion object {
        /** One page with everything takes some hundreds of KB. */
        const val PAGES = 30

        fun getInstance(project: Project): PullRequestMemory = project.service()
    }
}
