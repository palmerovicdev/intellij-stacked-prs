package com.upstack.stack

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hostile comment bodies: the HTML for the Swing pane keeps only safe tags, attributes and web links, and loads nothing. */
class ReviewMarkdownSafetyTest {
    private val payloads = listOf(
        "[x](javascript:alert(1))", "[x](JaVaScRiPt:alert(1))", "[x](file:///etc/passwd)", "[x](//evil.com/a)", "[x](/relative)", "[x](/Applications/Calculator.app)", "[x](ftp://x.y/z)", "[x](#top)", "[x](data:text/html;base64,AAA)",
        "<javascript:alert(1)>", "<file:///etc/passwd>", "<https://example.com/a>", "<mailto:a@b.c>", "https://example.com/bare www.example.com ftp://x.y/z",
        "[ref][r]\n\n[r]: javascript:alert(1)", "[ref][r]\n\n[r]: file:///etc/hosts", "![img][r]\n\n[r]: https://evil.com/x.png", "![a](https://evil.com/x.png \"t\")", "![](https://evil.com/x.png)", "![a<b>c](x.png)",
        "[![alt](https://evil/x.png)](https://example.com)", "[<img src=\"https://evil/x.png\">](https://example.com)",
        "<img src=\"https://evil/x.png\">", "<IMG SRC=https://evil/x.png>", "<img/src=\"https://evil/x.png\">", "<img src=\"a>b.png\" alt=\"x\">", "<img srcset=\"https://evil/x.png 1x\">",
        "<picture><source srcset=\"https://evil/x.png\"><img src=x></picture>",
        "<link rel=stylesheet href=\"https://evil/x.css\">", "<base href=\"https://evil/\">", "<object data=\"https://evil/x\"></object>", "<iframe src=\"https://evil\"></iframe>", "<embed src=https://evil>",
        "<input type=text value=x>", "<select><option>a</option></select>", "<textarea>x</textarea>", "<button>x</button>", "<form action=https://evil><input></form>",
        "<style>body{background:url(https://evil/x.png)}</style>", "<div style=\"background:url(https://evil/x.png)\">x</div>", "<table background=\"https://evil/x.png\"><tr><td background=\"https://evil/y\">x</td></tr></table>",
        "<body background=\"https://evil/x.png\">x</body>", "<html><head><title>t</title></head><body>x</body></html>",
        "<a href=\"javascript:alert(1)\">x</a>", "<a href=\"file:///etc/passwd\">x</a>", "<a href=\"https://ok.com\" onclick=\"x()\">x</a>", "<a href='https://ok.com\"onmouseover=\"x'>x</a>", "<a href=https://ok.com/a>x</a>", "<A HREF=\"HTTPS://ok.com\">x</A>",
        "<a href=\"https://ok.com/&quot;&gt;&lt;img src=x\">x</a>", "<a href=\"https://ok.com/\" href2=\"javascript:1\">x</a>",
        "&lt;img src=\"https://evil/x.png\"&gt;", "&#60;img src=https://evil/x.png&#62;", "&amp;lt;img src=x&amp;gt;", "&#x3C;input&#x3E;",
        "<b <img src=https://evil/x.png>>x</b>", "<b\n<img src=https://evil/x.png>", "<img src=\"x\" alt=\"<img src=https://evil/y.png>\">", "<img alt='>' src=https://evil/x.png>", "<!-- <img src=https://evil/x.png> -->after",
        "<!--unterminated <img src=https://evil/x.png>", "<img src=\"unterminated", "<img alt=\"a\" alt2='", "<p>a</p><img src=https://evil/x.png>\n\ntext", "a <img src=https://evil/x.png> b",
        "<div>\n\n<img src=\"https://evil/x.png\">\n\n</div>", "<div>\n<img src=\"https://evil/x.png\">\n</div>", "<details><summary>s</summary>\n<img src=https://evil/x.png>\n</details>",
        "- [x] a\n- [ ] b", "| a | b |\n|:-|-:|\n| <img src=https://evil/x.png> | ![x](https://evil/y.png) |", "> <img src=https://evil/x.png>\n> ![x](y)", "```html\n<img src=https://evil/x.png>\n```", "`<img src=https://evil/x.png>`",
        "<svg><image href=\"https://evil/x.png\"/></svg>", "<video src=https://evil/x.mp4></video>", "<audio src=https://evil/x.mp3></audio>", "<marquee>x</marquee>", "<font color=red face=x>x</font>", "<center>x</center>",
        "<h1 background=x>t</h1>", "<td background=x>t</td>", "<br/>", "<br />", "<hr/>x", "<ul type=disc><li value=3>x</li></ul>", "<code class=\"x\">y</code>",
        "[a](<https://ok.com/a b>)", "[a](https://ok.com/a\"onclick=\"x)", "[a](https://ok.com/\"><img src=x>)", "[a](https://ok.com/a'b)", "[a](https://ok.com/a<b)", "<https://ok.com/a\"b>",
        "# h\n\nsetext\n===\n\n---\n\n***", "line one  \nline two\\\nthree", "Footnote[^1]\n\n[^1]: note", "~~strike~~ :smile: @user #12",
        "* a\n  * b\n    * c", "1. a\n2. b", "<kbd>⌘</kbd>+<kbd>C</kbd>", "\u0000<img src=x>", "<im\u0000g src=https://evil/x.png>",
    )
    private val allowedTags = setOf("p","a","strong","em","code","pre","ul","ol","li","blockquote","h1","h2","h3","h4","h5","h6","hr","br","table","thead","tbody","tr","th","td","span","del","body","b","i","kbd","sub","sup","s","strike","u","mark","div")
    private val tagRe = Regex("""<(/?)([A-Za-z][A-Za-z0-9-]*)((?:[^>"']|"[^"]*"|'[^']*')*)>""")

    @Test
    fun `no hostile body gives a tag, attribute or address that is not safe`() {
        val problems = mutableListOf<String>()
        for (p in payloads) {
            val html = ReviewMarkdown.html(p)
            for (m in tagRe.findAll(html)) {
                val name = m.groupValues[2].lowercase()
                val attrs = m.groupValues[3].trim()
                val closing = m.groupValues[1] == "/"
                if (name !in allowedTags) problems += "TAG $name in: $p => $html"
                if (!closing && attrs.isNotEmpty()) {
                    val ok = attrs == "/" || (name == "a" && Regex("""^href="(https?://|mailto:)[^"<>]*"$""", RegexOption.IGNORE_CASE).matches(attrs)) ||
                        (name == "span" && (attrs == "class=\"chip\"" || attrs == "class=\"user-del\"")) ||
                        (name == "li" && attrs == "class=\"task-list-item\"") ||
                        (name in setOf("th", "td") && Regex("""^(align|style)="[\w: -]*"$""").matches(attrs)) ||
                        (name in setOf("code", "tr") && Regex("""^class="[\w -]*"$""").matches(attrs))
                    if (!ok) problems += "ATTR <$name $attrs> in: $p => $html"
                }
            }
            // In a tag; as text they are only words.
            val tags = tagRe.findAll(html).joinToString(" ") { it.value }
            if (Regex("(?i)url\\(|javascript:|file:|data:").containsMatchIn(tags)) problems += "SCHEME/URL in: $p => $html"
            if (html.contains("<a>>")) problems += "BROKEN LINK in: $p => $html"
            if (html.contains("<input", true)) problems += "INPUT in: $p"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun `a link that is not a web address keeps its text and loses its address`() {
        for (body in listOf("[calc](/Applications/Calculator.app)", "[host](//evil.com/a)", "[ftp](ftp://x.y/z)", "[js](javascript:alert(1))", "[top](#top)")) {
            val html = ReviewMarkdown.html(body)
            assertFalse(html, html.contains("href"))
            assertTrue(html, html.contains("<a>"))
        }
        assertTrue(ReviewMarkdown.html("[ok](https://example.com)").contains("<a href=\"https://example.com\">ok</a>"))
        assertTrue(ReviewMarkdown.html("[mail](mailto:a@b.c)").contains("<a href=\"mailto:a@b.c\">mail</a>"))
    }
}
