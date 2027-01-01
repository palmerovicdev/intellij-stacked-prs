package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.intellij.ui.SearchTextField
import com.upstack.UpstackBundle.message
import com.upstack.stack.GitHubRepo
import com.upstack.ui.pr.PullRequestList
import com.upstack.ui.pr.PullRequestsPanel
import java.awt.Component
import java.awt.Container
import javax.swing.JButton

class PullRequestsReviewFilterFlowTest : FlowTestCase() {
    private fun descendants(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::descendants) ?: emptyList())

    fun `test review decision combines with search and survives refresh`() {
        val args = pullRequestsPage(GitHubRepo("github.com", "acme", "shop"))
        fun node(number: Int, decision: String?, author: String) = """{"number":$number,"title":"Editor $number","url":"https://github.com/acme/shop/pull/$number","headRefName":"editor","baseRefName":"main","isDraft":false,"author":{"login":"$author"},"reviewDecision":${decision?.let { "\"$it\"" } ?: "null"},"labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}}}"""
        val nodes = listOf(node(12, "APPROVED", "alice"), node(13, "CHANGES_REQUESTED", "alice"), node(14, "REVIEW_REQUIRED", "bob"), node(15, null, "alice"), node(16, "APPROVED", "bob"))
        val response = """[{"data":{"repository":{"pullRequests":{"nodes":[${nodes.joinToString(",")}],"pageInfo":{"hasNextPage":false}}}}}]"""
        gh.respond(args, stdout = response, times = 1)
        val held = gh.respond(args, stdout = response.replace("Editor 14", "Editor 14 updated"), hold = true)
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val search = onEdt { descendants(panel).filterIsInstance<SearchTextField>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val filters = onEdt { chips(panel) }
        fun numbers() = (0 until list.model.size).map { list.model.getElementAt(it).number }
        try {
            onEdt { refresh.doClick() }
            waitUntil("PRs loaded") { onEdt { list.model.size == 5 } }
            onEdt {
                assertEquals(7, filters.size)
                val review = filters[5]
                list.selectedIndex = 0
                review.selectedIndex = 2
                assertEquals(listOf(12, 16), numbers())
                assertEquals(12, list.selectedValue?.number)
                filters[1].selectedItem = "alice"
                search.text = "Editor"
                assertEquals(listOf(12), numbers())
                review.selectedIndex = 3
                assertEquals(listOf(13), numbers())
                review.selectedIndex = 4
                assertTrue(numbers().isEmpty())
                filters[1].selectedIndex = 0
                assertEquals(listOf(14), numbers())
                refresh.doClick()
            }
            waitUntil("refresh starts") { gh.calls().count { it == args } >= 2 }
            assertEquals(listOf(14), onEdt { numbers() })
            held.release()
            waitUntil("review filter reapplied") { onEdt { list.model.size == 1 && list.model.getElementAt(0).title == "Editor 14 updated" } }
            onEdt {
                assertEquals(4, filters[5].selectedIndex)
                filters[5].selectedIndex = 0
                search.text = ""
                assertEquals(listOf(12, 13, 14, 15, 16), numbers())
            }
        } finally { held.release() }
    }
}
