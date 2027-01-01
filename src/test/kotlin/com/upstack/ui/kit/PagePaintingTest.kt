package com.upstack.ui.kit

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.upstack.ui.page.MarkdownView
import java.awt.BorderLayout
import java.awt.Color
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.RepaintManager

/** What made the whole IDE slow while the page of a pull request was open, with nobody touching it. */
class PagePaintingTest : BasePlatformTestCase() {

    private val text = "## What changes\n\n" + (1..12).joinToString("\n") { "- **Point $it**: `refund$it()` converts before calling [the gateway](https://example.com/$it)." } +
        "\n\n| File | Change |\n| --- | --- |\n| `src/api/refunds.ts` | rounds once |\n\n```ts\nconst rate = await rates.rate(from, to);\n```\n"

    fun `test a text that was laid out is not laid out again each time it is painted`() {
        val view = MarkdownView(text)
        val page = JPanel(BorderLayout()).apply { add(view, BorderLayout.NORTH); setSize(420, 2000) }
        val before = RepaintManager.currentManager(page)
        var asked = 0
        RepaintManager.setCurrentManager(object : RepaintManager() {
            override fun addInvalidComponent(component: JComponent) { asked++ }
        })
        try {
            // The first rounds may still settle its size.
            repeat(3) { round(page) }
            asked = 0
            repeat(5) { round(page) }
        } finally {
            RepaintManager.setCurrentManager(before)
        }
        assertEquals("painting asks for a layout, which measures and paints again: it never ends", 0, asked)
    }

    fun `test a text measured again at another width has another height`() {
        val view = MarkdownView(text)
        view.setSize(600, 10)
        val wide = view.preferredSize.height
        view.setSize(200, 10)
        val narrow = view.preferredSize.height
        assertTrue("$narrow at 200px, $wide at 600px", narrow > wide)
        view.setSize(600, 10)
        assertEquals(wide, view.preferredSize.height)
    }

    fun `test an avatar is cut round at the size it is painted`() {
        val icon = AvatarIcon("octocat", null, 20) {}
        icon.picture = BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().apply { color = Color.RED; fillRect(0, 0, 48, 48); dispose() }
        }
        for (scale in listOf(1, 2)) {
            val side = icon.iconWidth * scale
            val image = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
            image.createGraphics().apply { scale(scale.toDouble(), scale.toDouble()); icon.paintIcon(null, this, 0, 0); dispose() }
            assertEquals("the corner is empty", 0, Color(image.getRGB(0, 0), true).alpha)
            assertEquals(Color.RED, Color(image.getRGB(side / 2, side / 2), true))
            assertEquals("it reaches the side", Color.RED, Color(image.getRGB(side / 2, side - 2), true))
        }
    }

    /** What Swing does when something of [page] changed: measure, lay out and paint. */
    private fun round(page: JPanel) {
        page.doLayout()
        val image = BufferedImage(page.width, page.height, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply { page.paint(this); dispose() }
    }
}
