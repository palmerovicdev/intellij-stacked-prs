package com.upstack.ui.pr

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.CollectionListModel
import com.upstack.stack.*
import com.upstack.ui.kit.Chip
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.JLabel
import javax.swing.SwingUtilities

class PullRequestRowRendererTest : BasePlatformTestCase() {
    fun `test narrow list renders metadata and wrapped chips without overflow`() {
        val details = PrDetails(
            1365, "A very long title about choosing columns for the website editor", "https://github.com/a/b/pull/1365",
            PrState.OPEN, false, ReviewDecision.CHANGES_REQUESTED, ChecksState.FAILURE,
            listOf(PrLabel("website-editor", "8250df"), PrLabel("bug", "d73a4a")), "dev", PrSize(120, 30, 4), true,
        )
        val pr = OpenPullRequest(details.number, details.title, details.url, "feature/some-very-long-branch", "dev", false,
            "victor", "2026-11-25T10:00:00Z", details)
        val model = CollectionListModel(listOf(pr))
        val list = PullRequestList(model)
        list.setSize(300, 300)
        val cell = list.cellRenderer.getListCellRendererComponent(list, pr, 0, false, false)
        assertTrue("cell width ${cell.preferredSize.width} exceeds list width", cell.preferredSize.width <= list.width)
        val labels = descendants(cell).filterIsInstance<JLabel>().map { it.text.orEmpty() }
        assertTrue(labels.any { it.contains("#1365") && it.contains("victor") })
        assertTrue(labels.any { it.contains("…") })
        assertTrue(labels.any { it.contains("website-editor") })
        assertTrue(labels.any { it.contains("Checks") })
        assertTrue(labels.any { it.contains("Changes requested") })
        assertTrue(list.scrollableTracksViewportWidth)
        val bounds = requireNotNull(list.getCellBounds(0, 0))
        cell.setBounds(0, 0, bounds.width, bounds.height)
        fun layout(component: Component) {
            if (component is Container) { component.doLayout(); component.components.forEach(::layout) }
        }
        layout(cell)
        val checks = descendants(cell).single { Chip.isChecks(it) }
        val position = SwingUtilities.convertPoint(checks, checks.width / 2, checks.height / 2, cell)
        assertEquals(pr, list.checksAt(Point(bounds.x + position.x, bounds.y + position.y)))
        val over = MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, bounds.x + position.x, bounds.y + position.y, 0, false)
        list.mouseMotionListeners.forEach { it.mouseMoved(over) }
        assertEquals("it can be pressed", Cursor.HAND_CURSOR, list.cursor.type)
    }

    fun `test the card shows its review conversations and a click on them is found`() {
        fun pr(threads: Int?) = OpenPullRequest(
            7, "Editor", "https://github.com/a/b/pull/7", "feature/editor", "dev", false, "victor", "2026-11-25T10:00:00Z",
            PrDetails(7, "Editor", "https://github.com/a/b/pull/7", PrState.OPEN, false, null, ChecksState.SUCCESS, emptyList(), "dev", reviewThreads = threads),
        )
        val list = PullRequestList(CollectionListModel(listOf(pr(3))))
        list.setSize(320, 300)
        val cell = list.cellRenderer.getListCellRendererComponent(list, pr(3), 0, false, false)
        val bounds = requireNotNull(list.getCellBounds(0, 0))
        cell.setBounds(0, 0, bounds.width, bounds.height)
        fun layout(component: Component) {
            if (component is Container) { component.doLayout(); component.components.forEach(::layout) }
        }
        layout(cell)
        val comments = descendants(cell).single { Chip.isReviewComments(it) } as JLabel
        assertEquals("3", comments.text)
        assertNotNull(comments.icon)
        val position = SwingUtilities.convertPoint(comments, comments.width / 2, comments.height / 2, cell)
        val point = Point(bounds.x + position.x, bounds.y + position.y)
        assertEquals(pr(3), list.reviewCommentsAt(point))
        assertNull(list.checksAt(point))
        val checks = descendants(cell).single { Chip.isChecks(it) }
        val onChecks = SwingUtilities.convertPoint(checks, checks.width / 2, checks.height / 2, cell)
        assertNull(list.reviewCommentsAt(Point(bounds.x + onChecks.x, bounds.y + onChecks.y)))
        for (none in listOf(0, null)) {
            val other = list.cellRenderer.getListCellRendererComponent(list, pr(none), 0, false, false)
            assertTrue(descendants(other).none { Chip.isReviewComments(it) })
        }
    }

    fun `test the card shows the source branch and marks the one checked out`() {
        val pr = OpenPullRequest(7, "Title", "https://github.com/a/b/pull/7", "feat/x", "main", false, "victor", "2026-11-25T10:00:00Z")
        val other = OpenPullRequest(8, "Other", "https://github.com/a/b/pull/8", "feat/y", "main", false, "victor", "2026-11-25T10:00:00Z")
        val list = PullRequestList(CollectionListModel(listOf(pr, other))) { "feat/x" }
        list.setSize(400, 300)
        fun texts(value: OpenPullRequest) =
            descendants(list.cellRenderer.getListCellRendererComponent(list, value, 0, false, false)).filterIsInstance<JLabel>().map { it.text.orEmpty() }
        assertTrue(texts(pr).contains("feat/x"))
        assertTrue(texts(pr).contains("Checked out"))
        assertTrue(texts(other).contains("feat/y"))
        assertFalse(texts(other).contains("Checked out"))
    }

    private fun descendants(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::descendants) ?: emptyList())

}
