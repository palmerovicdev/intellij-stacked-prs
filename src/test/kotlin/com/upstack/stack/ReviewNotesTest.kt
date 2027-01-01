package com.upstack.stack

import com.intellij.configurationStore.serialize
import com.intellij.util.xmlb.XmlSerializer
import com.upstack.gh.GhCommands
import com.upstack.gh.ReviewVerdict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewNotesTest {
    private val one = "1".repeat(40)
    private val two = "2".repeat(40)
    private val base = "0".repeat(40)

    private fun note(from: Int, vararg lines: String) = LineNote(1, "src/a.kt", true, from, from + lines.size - 1, lines.toList(), "Why?", one)
    private fun file(vararg new: IntRange) = ReviewFile("src/a.kt", "src/a.kt", "modified", pieces = new.map { ReviewPiece(it, it) })

    @Test
    fun `it follows its lines to other commits`() {
        val text = (1..20).map { if (it == 10) "ten" else "$it" }
        val note = note(10, "ten", "11")
        assertEquals(note, note.follow(one, file(7..13), text))

        // Two lines more over it.
        val moved = note.follow(two, file(9..15), listOf("a", "b") + text)
        assertEquals(listOf(12, 13, two, false), listOf(moved.from, moved.to, moved.commit, moved.lost))
        assertEquals("a.kt:12-13", moved.place)

        // They say something else, and later they are there again.
        val lost = moved.follow("3".repeat(40), file(9..15), text)
        assertEquals(listOf(true, two), listOf(moved.follow(one, file(9..15), text.map { it.replace("ten", "10") }).lost, moved.commit))
        assertFalse("where they are, GitHub takes comments", lost.lost)
        assertTrue("there, but where GitHub takes none", note.follow(two, file(1..5), text).lost)
        assertTrue("a text that is shorter than they are", note.follow(two, file(1..5), listOf("ten")).lost)
        assertFalse(note.copy(lost = true).follow(two, file(7..13), text).lost)
    }

    @Test
    fun `of the lines that say the same it takes the nearest`() {
        val text = List(30) { if (it % 7 == 0) "}" else "$it" }
        assertEquals(15, note(16, "}").follow(two, file(1..30), text).from)
    }

    @Test
    fun `a suggestion starts with the lines there are`() {
        assertEquals("```suggestion\n\ta\n```", LineNote.suggestion(listOf("\ta")))
        assertEquals("````suggestion\n```kotlin\n````", LineNote.suggestion(listOf("```kotlin")))
    }

    @Test
    fun `what ends the last line does not start another`() {
        assertEquals(listOf("a", "", "b"), LineNote.lines("a\r\n\nb\n"))
        assertEquals(emptyList<String>(), LineNote.lines(""))
    }

    @Test
    fun `only files with comments of other commits are read, and all at once`() = runBlocking {
        val snapshot = ReviewSnapshot(ReviewRevisions(base, two, 2), base, listOf(
            ReviewFile("src/old.kt", "src/a.kt", "renamed", pieces = listOf(ReviewPiece(1..3, 1..3))), ReviewFile("b.kt", null, "removed", pieces = listOf(ReviewPiece(1..3, 0 until 0))),
        ), emptyList())
        val notes = listOf(
            note(1, "x"), note(1, "x").copy(id = 2, path = "src/old.kt"), note(2, "gone").copy(id = 3, path = "b.kt", new = false),
            note(1, "x").copy(id = 4, path = "c.kt"), note(9, "here").copy(id = 5, commit = two),
        )
        val asked = mutableListOf<List<ReviewBlob>>()
        val read = ReviewNotesReader.follow(snapshot, notes) { blobs ->
            asked += blobs
            blobs.associateWith { ReviewFileRead.Text(if (it.path == "b.kt") "here\ngone\n" else "new\nx\n") }
        } as NotesRead.Success
        assertEquals(listOf(listOf(ReviewBlob("src/a.kt", two), ReviewBlob("b.kt", base))), asked)
        assertEquals(listOf("src/a.kt 2 false", "src/a.kt 2 false", "b.kt 2 false", "c.kt 1 true", "src/a.kt 9 false"), read.notes.map { "${it.path} ${it.from} ${it.lost}" })
        assertEquals(two, read.head)

        val failed = ReviewNotesReader.follow(snapshot, notes) { blobs -> blobs.associateWith { ReviewFileRead.Failure("offline") } }
        assertEquals(NotesRead.Failure("offline"), failed)
    }

    @Test
    fun `a review sends every comment in one call and each text in its own variable`() {
        val repo = GitHubRepo("github.com", "acme", "shop")
        val notes = listOf(note(4, "a", "b", "c").copy(body = "Why \$id?\"}"), note(9, "x").copy(new = false, body = "@file"))
        val call = GhCommands.reviewLines(repo, "PR_7", ReviewVerdict.COMMENT, " All good ", notes)
        assertEquals(listOf("api", "graphql", "--hostname", "github.com", "-f", "id=PR_7", "-f", "body=All good", "-f", "path0=src/a.kt", "-f", "text0=Why \$id?\"}",
            "-f", "path1=src/a.kt", "-f", "text1=@file", "-f"), call.dropLast(1))
        assertEquals("query=mutation(\$id: ID!, \$body: String!, \$path0: String!, \$text0: String!, \$path1: String!, \$text1: String!) { addPullRequestReview(input: " +
            "{pullRequestId: \$id, event: COMMENT, body: \$body, commitOID: \"$one\", threads: [{path: \$path0, startLine: 4, startSide: RIGHT, line: 6, side: RIGHT, body: \$text0}, " +
            "{path: \$path1, line: 9, side: LEFT, body: \$text1}]}) { clientMutationId } }", call.last())
        assertFalse(GhCommands.reviewLines(repo, "PR_7", ReviewVerdict.APPROVE, "", notes).any { it.startsWith("body=") || "\$body" in it })
        assertThrows(IllegalArgumentException::class.java) { GhCommands.reviewLines(repo, "PR_7", ReviewVerdict.COMMENT, "", notes + note(1, "x").copy(commit = two)) }
    }

    @Test
    fun `what is saved in the project comes back as it was`() {
        val saved = ReviewNotes.Saved()
        val note = note(4, "\tval a = \"<b>\"", "", "  }").copy(id = 7, body = "One\n\n```suggestion\n\tx & y\n```\n", lost = true)
        saved.notes += ReviewNotes.SavedNote.of("https://github.com/acme/shop/pull/12", note)
        val text = com.intellij.openapi.util.JDOMUtil.write(serialize(saved)!!)
        val read = XmlSerializer.deserialize(com.intellij.openapi.util.JDOMUtil.load(text), ReviewNotes.Saved::class.java)
        assertEquals(listOf(note), read.notes.map { it.note() })
        assertEquals("https://github.com/acme/shop/pull/12", read.notes.single().pullRequest)
    }
}
