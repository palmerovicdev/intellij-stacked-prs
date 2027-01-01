package com.upstack.flow

import com.intellij.openapi.util.Disposer
import com.intellij.ui.CollectionListModel
import com.upstack.UpstackBundle.message
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.stack.GitHubRepo
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestMemory
import com.upstack.stack.StackPosition
import com.upstack.ui.PullRequestList
import com.upstack.ui.StackNavigator
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.KeyStroke

class StackNavigatorFlowTest : FlowTestCase() {
    private val github = GitHubRepo("github.com", "acme", "shop")
    private val chosen = CopyOnWriteArrayList<Int>()

    private fun pr(number: Int, stack: StackPosition? = StackPosition(40, 3, 1)) =
        OpenPullRequest(number, "PR $number", "https://github.com/acme/shop/pull/$number", "feat/$number", "main", false, stack = stack)

    private val memory = PullRequestMemory()

    private fun navigator() = onEdt {
        StackNavigator(pr(12), { chosen += it.number }, { "checkout ${it.head}" }, memory) { GhCli.run(repoDir, it) }.also {
            Disposer.register(testRootDisposable, it)
            it.setSize(440, 300)
            it.load(github)
        }
    }

    fun `test the stack is listed from the top with the current layer selected and gives the chosen one`() {
        gh.respond(GhCommands.pullRequestStack(github, 12), stdout = Samples.stack(12, 13, 14))
        val navigator = navigator()
        waitUntil("layers listed") { onEdt { navigator.list.model.size == 3 } }
        onEdt {
            val list = navigator.list
            assertEquals(listOf(14, 13, 12), (0 until 3).map { list.model.getElementAt(it).number })
            assertEquals(12, list.selectedValue.number)
            assertEquals("main", navigator.baseText)
            list.selectedIndex = 1
            list.getActionForKeyStroke(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0)).actionPerformed(null)
            list.setSize(440, 300)
            val top = list.getCellBounds(0, 0)
            val click = MouseEvent(list, MouseEvent.MOUSE_CLICKED, 0, 0, top.x + 40, top.y + 5, 1, false, MouseEvent.BUTTON1)
            list.mouseListeners.forEach { it.mouseClicked(click) }
        }
        assertEquals(listOf(13, 14), chosen)
        assertEquals(emptyList<Any>(), gh.writes())
    }

    fun `test opened again it shows the layers at once, reads them behind and keeps the one chosen`() {
        val args = GhCommands.pullRequestStack(github, 12)
        gh.respond(args, stdout = Samples.stack(12, 13, 14), times = 1)
        val held = gh.respond(args, stdout = Samples.stack(12, 13, 14, 15), hold = true, times = 1)
        gh.respond(args, exit = 1, stderr = "offline", times = 1)
        gh.respond(args, stdout = """{"data":{"repository":{"pullRequest":{"stack":null}}}}""")
        fun numbers(of: StackNavigator) = onEdt { (0 until of.list.model.size).map { of.list.model.getElementAt(it).number } }
        val first = navigator()
        waitUntil("layers listed") { numbers(first) == listOf(14, 13, 12) }
        val again = navigator()
        assertEquals("without waiting for GitHub", listOf(14, 13, 12), numbers(again))
        onEdt { again.list.selectedIndex = 1 }
        held.release()
        waitUntil("the new layer arrives") { numbers(again) == listOf(15, 14, 13, 12) }
        assertEquals(13, onEdt { again.list.selectedValue.number })
        val offline = navigator()
        waitUntil("it says it is from before") { onEdt { offline.baseText } == "main · could not be read again" }
        assertEquals(listOf(15, 14, 13, 12), numbers(offline))
        val gone = navigator()
        waitUntil("it is in no stack any more") { onEdt { gone.list.emptyText.text == message("prs.stack.none") && gone.list.model.size == 0 } }
    }

    private fun currentBranch() = git("rev-parse", "--abbrev-ref", "HEAD").trim()

    fun `test a layer that is local is checked out with git`() {
        git("branch", "feat/13")
        repository.update()
        assertEquals("git checkout feat/13", StackFlows.checkoutLayerCommand(repository, pr(13)))
        onEdt { StackFlows.checkoutLayer(project, repository, pr(13)) }
        waitUntil("branch checked out") { currentBranch() == "feat/13" }
        assertEquals(emptyList<Any>(), gh.writes())
    }

    fun `test a layer that is not local is brought by gh and the one checked out runs nothing`() {
        val url = pr(13).url
        gh.respond(GhCommands.checkoutPr(url))
        assertEquals("gh pr checkout $url", StackFlows.checkoutLayerCommand(repository, pr(13)))
        onEdt { StackFlows.checkoutLayer(project, repository, pr(13).copy(head = "main")) }
        onEdt { StackFlows.checkoutLayer(project, repository, pr(13)) }
        waitUntil("gh checks it out") { gh.writes().isNotEmpty() }
        waitUntil("operation over") { service.running.value == null }
        assertEquals(listOf(GhCommands.checkoutPr(url)), gh.writes())
        assertEquals("main", currentBranch())
    }

    fun `test a failed read and a stack that is gone say so`() {
        val args = GhCommands.pullRequestStack(github, 12)
        gh.respond(args, exit = 1, stderr = "Access denied", times = 1)
        gh.respond(args, stdout = """{"data":{"repository":{"pullRequest":{"stack":null}}}}""")
        val failed = navigator()
        waitUntil("error shown") { onEdt { failed.list.emptyText.text.contains("Access denied") } }
        val gone = navigator()
        waitUntil("no stack shown") { onEdt { gone.list.emptyText.text == message("prs.stack.none") } }
    }

    fun `test only a stacked pull request has the pill on its card`() {
        onEdt {
            val list = PullRequestList(CollectionListModel(listOf(pr(12), pr(13, null))))
            list.setSize(320, 400)
            fun hits(row: Int): Set<Int> {
                val bounds = requireNotNull(list.getCellBounds(row, row))
                return (bounds.x until bounds.x + bounds.width step 3).flatMap { x ->
                    (bounds.y until bounds.y + bounds.height step 3).mapNotNull { y -> list.stackAt(Point(x, y))?.number }
                }.toSet()
            }
            assertEquals(setOf(12), hits(0))
            assertEquals(emptySet<Int>(), hits(1))
        }
    }
}
