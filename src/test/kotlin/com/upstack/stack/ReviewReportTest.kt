package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** What the review comments window copies: the pull request, then each conversation with its file, lines and code. */
class ReviewReportTest {

    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val pr = "https://github.com/acme/upstack/pull/214"
    private val subject = ReviewSubject(214, "feat: keep pull request templates in Settings", "feat/pr-templates", "main", pr)

    private val hunk = """
        @@ -84,6 +84,11 @@ class PrTextEditor {
             private fun update() {
                 val template = templates.selected ?: return
        -        render()
        +        // Re-read the whole document
        +        val text = document.text
        +        val lines = text.lines()
        +        preview.text = render(lines)
        +        counter.text = "${'$'}{lines.size} lines"
        +        validate(text)
    """.trimIndent()

    private fun comment(id: String, author: String?, body: String, ago: Duration?, diffHunk: String? = null) =
        ReviewComment(id, body, "$pr#discussion_r$id", author, diffHunk, ago?.let { now.minus(it) })

    private fun thread(
        path: String, line: Int?, startLine: Int?, comments: List<ReviewComment>,
        resolved: Boolean = false, outdated: Boolean = false, side: ReviewSide = ReviewSide.RIGHT,
        originalLine: Int? = line, originalStartLine: Int? = startLine,
    ) = ReviewThread("T-$path-$line", path, side, line, startLine, originalLine, originalStartLine, null, resolved, outdated, comments, comments.size)

    private val editor = thread(
        "src/main/kotlin/com/upstack/ui/PrTextEditor.kt", 91, 88,
        listOf(
            comment("1", "lena-k", "This re-reads the whole document on every keystroke.", Duration.ofDays(3), hunk),
            comment("3", "you", "I will debounce it.\n", Duration.ofHours(2), hunk),
        ),
    )
    private val bundle = thread(
        "src/main/resources/messages/UpstackBundle.properties", null, null,
        listOf(comment("2", null, "Typo: \"Templete\"", null)),
        outdated = true, originalLine = 7,
    )

    @Test
    fun `conversations go one after another under their pull request`() {
        val fence = "```"
        assertEquals(
            """
            Review comments on #214 "feat: keep pull request templates in Settings" (feat/pr-templates → main)
            $pr

            ### src/main/kotlin/com/upstack/ui/PrTextEditor.kt:88-91 (unresolved)

            ${fence}diff
            -        render()
            +        // Re-read the whole document
            +        val text = document.text
            +        val lines = text.lines()
            +        preview.text = render(lines)
            +        counter.text = "${'$'}{lines.size} lines"
            +        validate(text)
            $fence

            **@lena-k** (3 days ago):
            This re-reads the whole document on every keystroke.

            **@you** (2 hours ago):
            I will debounce it.

            $pr#discussion_r1

            ### src/main/resources/messages/UpstackBundle.properties:7 (unresolved, outdated)

            **@ghost**:
            Typo: "Templete"

            $pr#discussion_r2
            """.trimIndent(),
            ReviewReport.conversations(subject, listOf(editor, bundle), now),
        )
    }

    @Test
    fun `a single comment goes with its file and lines`() {
        assertEquals(
            """
            src/main/kotlin/com/upstack/ui/PrTextEditor.kt:88-91
            **@you** (2 hours ago):
            I will debounce it.
            $pr#discussion_r3
            """.trimIndent(),
            ReviewReport.comment(editor, editor.comments.last(), now),
        )
    }

    @Test
    fun `the header leaves out what is not known`() {
        val bare = ReviewReport.conversations(ReviewSubject(9, null, null, null, null), listOf(bundle), now)
        assertEquals("Review comments on #9\n\n### ", bare.substringBefore("src/"))
    }

    @Test
    fun `the code shows the commented lines and the three before them`() {
        val excerpt = ReviewReport.excerpt(editor)
        assertEquals(listOf("        render()", "        // Re-read the whole document", "        val text = document.text",
            "        val lines = text.lines()", "        preview.text = render(lines)", "        counter.text = \"\${lines.size} lines\"",
            "        validate(text)"), excerpt.map { it.text })
        assertEquals(listOf(false, false, false, true, true, true, true), excerpt.map { it.commented })
        assertEquals(listOf(HunkKind.REMOVED, HunkKind.ADDED), excerpt.take(2).map { it.kind })
        assertEquals(listOf(86, null), excerpt.take(2).map { it.oldLine })
        assertEquals(listOf(null, 86, 87, 88, 89, 90, 91), excerpt.map { it.newLine })
    }

    @Test
    fun `a comment on the old side marks the removed line`() {
        val left = thread("a.kt", 86, null, listOf(comment("4", "a", "Why remove it?", null, hunk)), side = ReviewSide.LEFT)
        val excerpt = ReviewReport.excerpt(left)
        assertEquals(listOf("    private fun update() {", "        val template = templates.selected ?: return", "        render()"), excerpt.map { it.text })
        assertEquals(listOf(false, false, true), excerpt.map { it.commented })
    }

    @Test
    fun `the code is marked by the lines it had when commented, the title by the current ones`() {
        val moved = thread("a.kt", 120, 117, listOf(comment("5", "a", "Moved", null, hunk)), originalLine = 91, originalStartLine = 88)
        assertEquals("117-120", ReviewReport.lines(moved))
        assertEquals(listOf(88, 89, 90, 91), ReviewReport.excerpt(moved).filter { it.commented }.map { it.newLine })
    }

    @Test
    fun `lines of single line, outdated and file comments`() {
        assertEquals("88-91", ReviewReport.lines(editor))
        assertEquals("7", ReviewReport.lines(bundle))
        val file = thread("a.kt", null, null, listOf(comment("6", "a", "Whole file", null)))
        assertNull(ReviewReport.lines(file))
        assertEquals("### a.kt (unresolved)", ReviewReport.conversations(subject, listOf(file), now).lines()[3])
    }

    @Test
    fun `no code without a hunk, and the last lines when the commented ones are not in it`() {
        assertEquals(emptyList<HunkLine>(), ReviewReport.excerpt(bundle))
        val noHeader = thread("a.kt", 3, null, listOf(comment("7", "a", "x", null, "just text")))
        assertEquals(emptyList<HunkLine>(), ReviewReport.excerpt(noHeader))
        val elsewhere = thread("a.kt", 300, null, listOf(comment("8", "a", "x", null, hunk)))
        assertEquals(4, ReviewReport.excerpt(elsewhere).size)
        assertEquals(false, ReviewReport.excerpt(elsewhere).any { it.commented })
    }

    @Test
    fun `the fence is longer than any backticks in the code`() {
        val markdown = "@@ -1,2 +1,3 @@\n # Title\n+```kotlin\n+val a = 1"
        val readme = thread("README.md", 3, null, listOf(comment("9", "a", "Close the block", null, markdown)))
        val text = ReviewReport.conversations(subject, listOf(readme), now)
        assertEquals(true, text.contains("````diff\n # Title\n+```kotlin\n+val a = 1\n````\n"))
    }

    @Test
    fun `a suggestion is set apart from the text of the comment`() {
        assertEquals(
            listOf(
                ReviewReport.BodyPart.Text("Nit: the `?.` can go."),
                ReviewReport.BodyPart.Suggestion(listOf("        title = templateName.trim()")),
                ReviewReport.BodyPart.Text("Thanks"),
            ),
            ReviewReport.parts("Nit: the `?.` can go.\r\n```suggestion\r\n        title = templateName.trim()\r\n```\r\n\r\nThanks\r\n"),
        )
        assertEquals(listOf(ReviewReport.BodyPart.Text("```kotlin\nval a = 1\n```")), ReviewReport.parts("```kotlin\nval a = 1\n```"))
        assertEquals(listOf(ReviewReport.BodyPart.Suggestion(emptyList())), ReviewReport.parts("```suggestion\n```"))
        // The older form GitHub still keeps in some comments: the range after a colon.
        assertEquals(listOf(ReviewReport.BodyPart.Suggestion(listOf("x"))), ReviewReport.parts("```suggestion:-0+0\nx\n```"))
        // Anything else after the word is another block, kept in the text.
        for (other in listOf("```suggestionx\nx\n```", "```suggestion:abc\nx\n```")) {
            assertEquals(listOf(ReviewReport.BodyPart.Text(other)), ReviewReport.parts(other))
        }
    }

    @Test
    fun `line breaks from GitHub copy as plain ones`() {
        val windows = thread("a.kt", 3, null, listOf(comment("10", "a", "First\r\nSecond\r\n", null)))
        assertEquals("a.kt:3\n**@a**:\nFirst\nSecond\n$pr#discussion_r10", ReviewReport.comment(windows, windows.comments.single(), now))
    }

    @Test
    fun `how long ago a comment was written`() {
        fun ago(duration: Duration) = ReviewReport.ago(now.minus(duration), now)
        assertEquals("just now", ago(Duration.ofSeconds(30)))
        assertEquals("1 minute ago", ago(Duration.ofSeconds(90)))
        assertEquals("5 minutes ago", ago(Duration.ofMinutes(5)))
        assertEquals("1 hour ago", ago(Duration.ofMinutes(61)))
        assertEquals("3 hours ago", ago(Duration.ofHours(3)))
        assertEquals("1 day ago", ago(Duration.ofHours(30)))
        assertEquals("3 days ago", ago(Duration.ofDays(3)))
        assertEquals("2 months ago", ago(Duration.ofDays(65)))
        assertEquals("1 year ago", ago(Duration.ofDays(400)))
        assertEquals("just now", ReviewReport.ago(now.plusSeconds(20), now))
        assertNull(ReviewReport.ago(null, now))
    }
}
