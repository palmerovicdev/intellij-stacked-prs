package com.upstack.stack

import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReviewDiffTest {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val mergeBase = "c".repeat(40)
    private val repo = GitHubRepo("ghe.example.com", "acme", "shop")

    @Test
    fun `reads immutable revisions and actual merge base`() {
        val revisions = ReviewDiff.parseRevisions("""{"baseRefOid":"$base","headRefOid":"$head","changedFiles":2}""")!!
        assertEquals(base, revisions.base)
        assertEquals(head, revisions.head)
        assertEquals(2, revisions.changedFiles)
        assertEquals(mergeBase, ReviewDiff.parseMergeBase("""{"merge_base_commit":{"sha":"$mergeBase"}}"""))
        assertNull(ReviewDiff.parseRevisions("""{"baseRefOid":"branch","headRefOid":"$head","changedFiles":1}"""))
    }

    @Test
    fun `reads all file pages preserving renamed added and deleted paths`() {
        val pages = """[[{"filename":"new name.kt","previous_filename":"old name.kt","status":"renamed"}],
          [{"filename":"created.kt","status":"added"},{"filename":"deleted.kt","status":"removed"}]]"""
        val files = ReviewDiff.parseFiles(pages, 3)!!
        assertEquals("old name.kt", files[0].oldPath)
        assertEquals("new name.kt", files[0].newPath)
        assertNull(files[1].oldPath)
        assertNull(files[2].newPath)
        assertNull(ReviewDiff.parseFiles(pages, 4))
        assertNull(ReviewDiff.parseFiles(pages, 3001))
    }

    @Test
    fun `commands select exact PR repository revisions and encode file names`() {
        assertEquals(listOf("pr", "view", "https://ghe.example.com/acme/shop/pull/12", "--json", "baseRefOid,headRefOid,changedFiles"),
            GhCommands.prRevisions("https://ghe.example.com/acme/shop/pull/12"))
        assertTrue(GhCommands.prMergeBase(repo, base, head).contains("repos/acme/shop/compare/$base...$head?per_page=1"))
        assertTrue(GhCommands.prFiles(repo, 12).contains("repos/acme/shop/pulls/12/files?per_page=100"))
        val fileArgs = GhCommands.prFileContents(repo, listOf(ReviewBlob("lib/hello world+#.kt", head), ReviewBlob("a.kt", base)))
        assertTrue(fileArgs.containsAll(listOf("e0=$head:lib/hello world+#.kt", "e1=$base:a.kt")))
        assertTrue(fileArgs.containsAll(listOf("api", "graphql", "--hostname", "ghe.example.com")))
        assertThrows(IllegalArgumentException::class.java) { GhCommands.prFileContents(repo, listOf(ReviewBlob("../secret", head))) }
    }

    @Test
    fun `loads immutable snapshot and rejects PRs changing during read`() = runBlocking {
        val url = "https://ghe.example.com/acme/shop/pull/12"
        var revisionReads = 0
        val result = ReviewDiffReader.read(repo, 12, url) { args ->
            val output = when {
                args.take(2) == listOf("pr", "view") -> {
                    revisionReads++
                    """{"baseRefOid":"$base","headRefOid":"${if (revisionReads == 1) head else mergeBase}","changedFiles":1}"""
                }
                args.any { it.contains("/compare/") } -> """{"merge_base_commit":{"sha":"$mergeBase"}}"""
                args.any { it.contains("/pulls/12/files") } -> """[[{"filename":"changed.kt","status":"modified"}]]"""
                else -> """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]"""
            }
            GhResult(args, 0, output, "")
        }
        assertTrue(result is ReviewDiffRead.Failure)
        assertEquals(2, revisionReads)
    }

    @Test
    fun `successful snapshot retains merge base and review comments`() = runBlocking {
        val url = "https://ghe.example.com/acme/shop/pull/12"
        var revisionReads = 0
        val result = ReviewDiffReader.read(repo, 12, url) { args ->
            val output = when {
                args.take(2) == listOf("pr", "view") -> {
                    revisionReads++
                    """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}"""
                }
                args.any { it.contains("/compare/") } -> """{"merge_base_commit":{"sha":"$mergeBase"}}"""
                args.any { it.contains("/pulls/12/files") } -> """[[{"filename":"changed.kt","status":"modified"}]]"""
                else -> """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[{"id":"T1","path":"changed.kt",
                  "line":5,"diffSide":"RIGHT","isOutdated":false,"isResolved":false,"comments":{"totalCount":1,
                  "nodes":[{"id":"C1","body":"Fix this","url":"https://ghe.example.com/acme/shop/pull/12#discussion_r1","author":{"login":"alice"}}]}}],
                  "pageInfo":{"hasNextPage":false}}}}}}]"""
            }
            GhResult(args, 0, output, "")
        }
        assertTrue(result is ReviewDiffRead.Success)
        val snapshot = (result as ReviewDiffRead.Success).snapshot
        assertEquals(mergeBase, snapshot.mergeBase)
        assertEquals("changed.kt", snapshot.files.single().newPath)
        assertEquals("Fix this", snapshot.threads.single().comments.single().body)
        assertEquals(2, revisionReads)
    }

    @Test
    fun `mismatched host is rejected before making any request`() = runBlocking {
        var calls = 0
        val result = ReviewDiffReader.read(GitHubRepo("alias", "acme", "shop"), 12, "https://github.com/acme/shop/pull/12") { args ->
            calls++
            GhResult(args, 0, "", "")
        }
        assertTrue(result is ReviewDiffRead.Failure)
        assertEquals(0, calls)
    }

    private fun blobs(vararg objects: String) = """{"data":{"repository":{${objects.withIndex().joinToString(",") { (at, it) -> "\"f$at\":$it" }}}}}"""
    private fun text(text: String, truncated: Boolean = false) = """{"__typename":"Blob","isBinary":false,"isTruncated":$truncated,"text":"$text"}"""

    @Test
    fun `many files are read at once, and each one that is not a whole text says so`() = runBlocking {
        val asked = (0..5).map { ReviewBlob("f$it", head) }
        var calls = 0
        suspend fun read(blobs: List<ReviewBlob>, response: String) = ReviewDiffReader.readContents(repo, blobs) { args -> calls++; GhResult(args, 0, response, "") }
        val binary = """{"__typename":"Blob","isBinary":true,"isTruncated":false,"text":null}"""
        val read = read(asked, blobs(text("target/path"), text("�"), text("partial", truncated = true), """{"__typename":"Commit"}""", binary, "null"))
        assertEquals(1, calls)
        assertEquals(listOf(ReviewFileRead.Text("target/path"), ReviewFileRead.Text("�")), asked.take(2).map { read[it] })
        assertTrue(asked.drop(2).all { read[it] is ReviewFileRead.Failure })
        assertTrue(read(asked.take(1), """{"errors":[{"message":"no"}],"data":{"repository":{"f0":${text("a")}}}}""").values.single() is ReviewFileRead.Failure)
        assertEquals(emptyMap<ReviewBlob, ReviewFileRead>(), read(emptyList(), ""))
        assertEquals("nothing to read asks nothing", 2, calls)
    }

    @Test
    fun `GitHub takes comments on the pieces it shows, and one cannot be on two`() {
        val patch = "@@ -7,7 +7,7 @@ fun a() {\n 7\n 8\n 9\n-10\n+ten\n@@ -1 @@ not a head\n@@ -27,7 +27,8 @@\n 27\n@@ -40 +41,0 @@\n-40"
        val files = ReviewDiff.parseFiles("""[[{"filename":"a.kt","status":"modified","patch":${kotlinx.serialization.json.JsonPrimitive(patch)}},{"filename":"b.png","status":"modified"}]]""", 2)!!
        val (file, unknown) = files
        for ((new, lines, can) in listOf(
            Triple(true, 10..10, true), Triple(false, 10..10, true), Triple(true, 7..13, true), Triple(true, 6..6, false),
            Triple(true, 14..14, false), Triple(true, 13..28, false), Triple(true, 27..34, true), Triple(false, 27..33, true),
            Triple(false, 34..34, false), Triple(false, 40..40, true), Triple(true, 41..41, false),
        )) assertEquals("$new $lines", can, file.takes(new, lines.first, lines.last))
        assertTrue("what GitHub does not say is not refused", unknown.takes(true, 900, 900))
    }

    @Test
    fun `only current in-range comments are anchored on their correct side`() {
        fun thread(id: String, path: String, side: ReviewSide, line: Int?, outdated: Boolean = false) =
            ReviewThread(id, path, side, line, null, 4, null, null, false, outdated, emptyList(), 0)
        val file = ReviewFile("old.kt", "new.kt", "renamed")
        val threads = listOf(
            thread("right", "new.kt", ReviewSide.RIGHT, 3),
            thread("left", "new.kt", ReviewSide.LEFT, 2),
            thread("outdated", "old.kt", ReviewSide.RIGHT, null, outdated = true),
            thread("outside", "new.kt", ReviewSide.RIGHT, 99),
            thread("other", "another.kt", ReviewSide.RIGHT, 1),
        )
        val positions = ReviewDiff.positionThreads(file, threads, leftLines = 5, rightLines = 5)
        assertEquals(listOf("right", "left"), positions.anchored.map { it.thread.id })
        assertEquals(listOf(2, 1), positions.anchored.map { it.lineIndex })
        assertEquals(listOf("outdated", "outside"), positions.unplaced.map { it.id })
    }

    @Test
    fun `the viewed marks need every page, and the ones taken away are told apart`() {
        fun page(more: Boolean, vararg files: Pair<String, String>) = """{"data":{"repository":{"pullRequest":{"id":"PR_1","files":{"nodes":[""" +
            files.joinToString(",") { (path, state) -> """{"path":"$path","viewerViewedState":"$state"}""" } + """],"pageInfo":{"hasNextPage":$more}}}}}}"""
        val first = page(true, "a.kt" to "VIEWED", "b.kt" to "UNVIEWED")
        assertEquals(ViewedFiles("PR_1", setOf("a.kt"), setOf("c.kt")), ViewedFiles.parse("[$first,${page(false, "c.kt" to "DISMISSED")}]"))
        assertNull(ViewedFiles.parse("[$first]"))
        assertNull(ViewedFiles.parse("""[{"data":{"repository":{"pullRequest":null}}}]"""))
        assertNull(ViewedFiles.parse("gh: not found"))
    }

    @Test
    fun `a comment on lines says its commit, its side and where it starts`() {
        val line = GhCommands.commentOnLines(repo, 7, head, "a.kt", new = false, from = 9, to = 9, body = "No")
        assertEquals("api --method POST repos/acme/shop/pulls/7/comments --hostname ${repo.host} -f commit_id=$head -f path=a.kt -F line=9 -f side=LEFT -f body=No", line.joinToString(" "))
        val several = GhCommands.commentOnLines(repo, 7, head, "a.kt", new = true, from = 4, to = 6, body = "Why?")
        assertTrue(several.joinToString(" ").contains("-F start_line=4 -f start_side=RIGHT -F line=6 -f side=RIGHT"))
    }

    @Test
    fun `git says how each file changes, with its two names when it moved`() {
        val files = LocalChanges.files("M\u0000a b.kt\u0000R087\u0000old.kt\u0000new.kt\u0000D\u0000gone\u0000A\u0000icon.png\u0000T\u0000link\u0000",
            "2\t1\ta b.kt\u00003\t0\t\u0000old.kt\u0000new.kt\u00000\t4\tgone\u0000-\t-\ticon.png\u00001\t1\tlink\u0000")
        assertEquals(listOf(ReviewFile("a b.kt", "a b.kt", "modified", 2, 1), ReviewFile("old.kt", "new.kt", "renamed", 3, 0), ReviewFile("gone", null, "removed", 0, 4),
            ReviewFile(null, "icon.png", "added"), ReviewFile("link", "link", "modified", 1, 1)), files)
        assertEquals(emptyList<ReviewFile>(), LocalChanges.files("", ""))
        assertNull("cut short", LocalChanges.files("R087\u0000old.kt", ""))
    }

    @Test
    fun `each file is compared with itself as it was reviewed`() {
        val moved = ReviewFile("old.kt", "new.kt", "renamed")
        assertNull("the same", NewerFiles.compared(moved, "1", "1", null))
        assertEquals("it was still in its place", ReviewFile("old.kt", "new.kt", "renamed"), NewerFiles.compared(moved, null, "1", "1"))
        assertEquals(ReviewFile("new.kt", "new.kt", "modified"), NewerFiles.compared(moved, "1", "2", "1"))
        assertEquals("added", NewerFiles.compared(ReviewFile(null, "a", "added"), null, "1", null)?.status)
        assertEquals(ReviewFile("a", null, "removed"), NewerFiles.compared(ReviewFile("a", null, "removed"), "1", null, "1"))
        assertNull("it came and went", NewerFiles.compared(ReviewFile("a", null, "removed"), null, null, null))
    }
}
