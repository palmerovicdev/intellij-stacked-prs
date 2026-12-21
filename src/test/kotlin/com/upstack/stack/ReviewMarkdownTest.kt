package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A review comment as GitHub shows it: its Markdown as HTML for the window, with nothing loaded from the web. */
class ReviewMarkdownTest {

    private fun chip(text: String) = Regex("""<span class="chip">(&nbsp;)?${Regex.escape(text)}(&nbsp;)?</span>""")

    @Test
    fun `bold, italic and inline code become their tags`() {
        val html = ReviewMarkdown.html("**Falla cuando:** abres `font-family: Arial, serif` y *luego* guardas")

        assertTrue(html, html.contains("<strong>Falla cuando:</strong>"))
        assertTrue(html, html.contains("<code>font-family: Arial, serif</code>"))
        assertTrue(html, html.contains("<em>luego</em>"))
        assertFalse(html, html.contains("**"))
        assertFalse(html, html.contains("`"))
    }

    @Test
    fun `a picture shows as a chip named after its image and loads nothing`() {
        val icons = "https://github.com/acme/shop/blob/61efd63/.github/review/icons"
        val body = "Sugerencia: <picture><source media=\"(prefers-color-scheme: dark)\" srcset=\"$icons/dark/pills/media.svg?raw=true\">" +
            "<img src=\"$icons/light/pills/media.svg?raw=true\" align=\"absmiddle\"></picture> Conviene que el primer bucle"

        val html = ReviewMarkdown.html(body)

        assertTrue(html, chip("Media").containsMatchIn(html))
        assertTrue(html, html.contains("Sugerencia:"))
        assertTrue(html, html.contains("Conviene que el primer bucle"))
        for (gone in listOf("<img", "<picture", "<source", "srcset", "github.com")) assertFalse(html, html.contains(gone))
    }

    @Test
    fun `an image with alt text shows its alt text`() {
        val markdown = ReviewMarkdown.html("Status: ![Build passing](https://img.shields.io/badge/build-passing.svg)")
        val tag = ReviewMarkdown.html("<img alt=\"High\" src=\"https://example.com/high.png\"> risk")

        assertTrue(markdown, chip("Build passing").containsMatchIn(markdown))
        assertFalse(markdown, markdown.contains("<img"))
        assertTrue(tag, chip("High").containsMatchIn(tag))
        assertFalse(tag, tag.contains("<img"))
    }

    @Test
    fun `other html tags are dropped and their text kept`() {
        val html = ReviewMarkdown.html("<details><summary>Prompt for agents</summary>\n\nRename **it**\n</details>\n\n<!-- review-id: 42 -->Thanks <script>alert(1)</script>")

        assertTrue(html, html.contains("Prompt for agents"))
        assertTrue(html, html.contains("<strong>it</strong>"))
        assertTrue(html, html.contains("Thanks"))
        for (gone in listOf("<details", "<summary", "review-id", "<script", "<!--")) assertFalse(html, html.contains(gone))
    }

    @Test
    fun `simple inline tags stay, without their attributes`() {
        val html = ReviewMarkdown.html("<b onclick=\"steal()\">bold</b> then<br>next <kbd>⌘C</kbd>")

        assertTrue(html, html.contains("<b>bold</b>"))
        assertTrue(html, html.contains("<br>"))
        assertTrue(html, html.contains("<kbd>⌘C</kbd>"))
        assertFalse(html, html.contains("onclick"))
    }

    @Test
    fun `links keep their address and code blocks keep their text as typed`() {
        val html = ReviewMarkdown.html("See [the docs](https://example.com/a?b=1).\n\n```kotlin\nval a = 1 < 2 && ok\n```")

        assertTrue(html, html.contains("<a href=\"https://example.com/a?b=1\">the docs</a>"))
        assertTrue(html, html.contains("<pre"))
        assertTrue(html, html.contains("val a = 1 &lt; 2 &amp;&amp; ok"))
    }

    @Test
    fun `a javascript link goes nowhere`() {
        val html = ReviewMarkdown.html("[click](javascript:alert(1))")

        assertFalse(html, html.contains("javascript:"))
        assertTrue(html, html.contains("click"))
    }

    @Test
    fun `task list boxes are characters, not form fields`() {
        val html = ReviewMarkdown.html("- [x] done\n- [ ] todo")

        assertFalse(html, html.contains("<input"))
        assertTrue(html, html.contains("☑"))
        assertTrue(html, html.contains("☐"))
    }

    @Test
    fun `plain text is escaped and line breaks of Windows are read as such`() {
        val html = ReviewMarkdown.html("a < b & c\r\n\r\nsecond")

        assertTrue(html, html.contains("a &lt; b &amp; c"))
        assertEquals(html, 2, Regex("<p>").findAll(html).count())
    }

    @Test
    fun `links pull requests and people as GitHub does, but not in code nor in links`() {
        val web = "https://github.com/acme/shop"
        val html = ReviewMarkdown.html("Fix #7 by @ana-b, not `#8` nor [see #9](https://x.dev) or a&#39;b mail@host.com $web/pull/10", web)
        assertTrue(html, html.contains("<a href=\"$web/issues/7\">#7</a>"))
        assertTrue(html, html.contains("<a href=\"https://github.com/ana-b\">@ana-b</a>"))
        assertTrue(html, html.contains("<code>#8</code>"))
        assertTrue(html, html.contains(">see #9</a>"))
        assertTrue(html, html.contains("mail@host.com"))
        assertTrue(html, html.contains("href=\"$web/pull/10\">#10</a>"))
        assertFalse(ReviewMarkdown.html("Fix #7").contains("<a"))
    }
}
