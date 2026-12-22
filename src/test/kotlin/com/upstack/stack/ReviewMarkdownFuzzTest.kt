package com.upstack.stack

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Random pieces of Markdown and HTML: never an exception, never a raw `<`, only safe tags, attributes and addresses. */
class ReviewMarkdownFuzzTest {
    private val frag = listOf("<", ">", "<img src=\"https://evil/x.png\"", "<img ", "src=", "\"", "'", "&lt;", "&#60;", "&#x3c;", "&amp;", "[", "](", ")", "![", "<!--", "-->", "<a href=", "https://x.y/z", "javascript:", "file:", "`", "```", "\n", "\n\n", "  ", "> ", "- ", "1. ", "| a | b |\n|-|-|\n", "<input", "<picture>", "<source srcset=x>", "</", "/>", "*", "**", "~~", "#", "<div>", "<details>", "x", "é", "\u0000", "<html>", "<body background=x>", "<td background=x>", "style=\"background:url(x)\"", "<link href=x>", "<iframe src=x>")
    private val allowed = setOf("p","a","strong","em","code","pre","ul","ol","li","blockquote","h1","h2","h3","h4","h5","h6","hr","br","table","thead","tbody","tr","th","td","span","del","body","b","i","kbd","sub","sup","s","strike","u","mark")
    private val tagRe = Regex("""<(/?)([A-Za-z][A-Za-z0-9-]*)((?:[^>"']|"[^"]*"|'[^']*')*)>""")
    @Test
    fun `random bodies give only safe HTML`() {
        val rnd = Random(42); val bad = mutableListOf<String>(); var shown = 0
        repeat(4000) {
            val s = (1..rnd.nextInt(12) + 1).joinToString("") { frag[rnd.nextInt(frag.size)] }
            val html = try { ReviewMarkdown.html(s) } catch (e: Throwable) { bad += "EXC $e for ${s.replace("\n","\\n")}"; return@repeat }
            try { ReviewMarkdown.plain(s) } catch (e: Throwable) { bad += "EXC plain $e for ${s.replace("\n","\\n")}" }
            // Every '<' starts an allowed tag with allowed attributes.
            val stripped = tagRe.replace(html) { m ->
                val n = m.groupValues[2].lowercase(); val a = m.groupValues[3].trim(); val closing = m.groupValues[1] == "/"
                val okAttr = closing || a.isEmpty() || a == "/" ||
                    (n == "a" && Regex("""^href="(https?://|mailto:)[^"<>]*"$""", RegexOption.IGNORE_CASE).matches(a)) ||
                    (n == "span" && (a == "class=\"chip\"" || a == "class=\"user-del\"")) || (n == "li" && a == "class=\"task-list-item\"") ||
                    (n in setOf("th","td") && Regex("""^(align|style)="[\w: -]*"$""").matches(a)) || (n in setOf("code","tr") && Regex("""^class="[^"<>]*"$""").matches(a))
                if (n !in allowed || !okAttr) bad += "TAG <$n $a> for ${s.replace("\n","\\n")} => ${html.replace("\n","\\n")}"
                ""
            }
            if (stripped.contains('<')) bad += "RAW< for ${s.replace("\n","\\n")} => ${html.replace("\n","\\n")}"
        }
        assertTrue(bad.take(10).joinToString("\n"), bad.isEmpty())
    }
}
