package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.upstack.UpstackBundle.message
import com.upstack.settings.UpstackProjectSettings
import com.upstack.stack.GitHubRepo
import com.upstack.stack.PullRequestState
import com.upstack.ui.pr.PullRequestList
import com.upstack.ui.pr.PullRequestsPanel
import java.awt.Component
import java.awt.Container
import javax.swing.JButton

class ReviewFilterEdgeFlowTest : FlowTestCase() {
    private fun descendants(c: Component): List<Component> = listOf(c) + ((c as? Container)?.components?.flatMap(::descendants) ?: emptyList())
    private val repo = GitHubRepo("github.com", "acme", "shop")
    private fun response(number: Int, decision: String?, next: String? = null): String = """{"data":{"repository":{"pullRequests":{"nodes":[{"number":$number,"title":"PR $number","url":"https://github.com/acme/shop/pull/$number","headRefName":"feature","baseRefName":"main","isDraft":false,"reviewDecision":${decision?.let { "\"$it\"" } ?: "null"},"labels":{"nodes":[],"labelPageInfo":{"hasNextPage":false}},"assignees":{"nodes":[],"assigneePageInfo":{"hasNextPage":false}}}],"pageInfo":{"hasNextPage":${next != null},"endCursor":${next?.let { "\"$it\"" } ?: "null"}}}}}}"""

    fun `test review changes during page load preserves identity and failure then status resets`() {
        val first = pullRequestsPage(repo)
        val second = pullRequestsPage(repo, after = "C1")
        gh.respond(first, stdout = response(12, "APPROVED", "C1"), times = 1)
        val page = gh.respond(second, stdout = response(13, "REVIEW_REQUIRED"), hold = true)
        val failed = gh.respond(first, exit = 1, stderr = "Denied", hold = true)
        val closed = pullRequestsPage(repo, setOf(PullRequestState.CLOSED))
        gh.respond(closed, stdout = response(14, null))
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val more = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.text == message("prs.load.more") } }
        val chips = onEdt { chips(panel) }
        try {
            onEdt { refresh.doClick() }
            waitUntil("first page") { onEdt { list.model.size == 1 && more.isEnabled } }
            onEdt { list.selectedIndex = 0; chips[5].selectedIndex = 2; more.doClick() }
            waitUntil("second page started") { second in gh.calls() }
            onEdt { chips[5].selectedIndex = 4; assertEquals(0, list.model.size); assertNull(list.selectedValue) }
            page.release()
            waitUntil("current filter applies on new page") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 13 } }
            onEdt { list.selectedIndex = 0; refresh.doClick() }
            waitUntil("refresh started") { gh.calls().count { it == first } == 2 }
            onEdt { assertEquals(13, list.selectedValue?.number); chips[5].selectedIndex = 2; assertEquals(12, list.model.getElementAt(0).number); assertNull(list.selectedValue) }
            failed.release()
            waitUntil("failure") { onEdt { descendants(panel).filterIsInstance<com.intellij.ui.components.JBLabel>().any { it.text.contains("Denied") } } }
            onEdt { assertEquals(2, chips[5].selectedIndex); assertEquals(12, list.model.getElementAt(0).number); chips[0].selectedIndex = 1; assertEquals(0, chips[5].selectedIndex) }
            waitUntil("status results") { onEdt { list.model.size == 1 && list.model.getElementAt(0).number == 14 } }
            assertEquals(1, gh.calls().count { it == second })
            assertTrue(gh.writes().isEmpty())
        } finally { page.release(); failed.release() }
    }

    fun `test review resets on changed remote and null decision never means required`() {
        gh.respond(pullRequestsPage(repo), stdout = response(12, "REVIEW_REQUIRED"))
        val other = GitHubRepo("github.com", "acme-upstream", "shop")
        val otherArgs = pullRequestsPage(other)
        val held = gh.respond(otherArgs, stdout = response(13, null), hold = true)
        val settings = UpstackProjectSettings.getInstance(project)
        val previous = settings.remote
        val panel = onEdt { PullRequestsPanel(project).also { Disposer.register(testRootDisposable, it) } }
        val list = onEdt { descendants(panel).filterIsInstance<PullRequestList>().single() }
        val refresh = onEdt { descendants(panel).filterIsInstance<JButton>().single { it.accessibleContext.accessibleName == message("prs.refresh") } }
        val chips = onEdt { chips(panel) }
        try {
            onEdt { settings.remote = "origin"; refresh.doClick() }
            waitUntil("initial") { onEdt { list.model.size == 1 } }
            onEdt { chips[5].selectedIndex = 4; list.selectedIndex = 0; settings.remote = "upstream"; refresh.doClick(); assertEquals(0, chips[5].selectedIndex); assertEquals(0, list.model.size); assertNull(list.selectedValue) }
            waitUntil("new remote") { otherArgs in gh.calls() }
            held.release()
            waitUntil("new rows") { onEdt { list.model.size == 1 } }
            onEdt { chips[5].selectedIndex = 4; assertEquals(0, list.model.size); assertEquals(message("prs.search.empty"), list.emptyText.text); chips[5].selectedIndex = 0; assertEquals(13, list.model.getElementAt(0).number) }
        } finally { held.release(); onEdt { settings.remote = previous } }
    }
}
