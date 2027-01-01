package com.upstack.flow

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.TestActionEvent
import com.intellij.ui.UiInterceptors
import com.intellij.ui.components.ActionLink
import com.upstack.UpstackBundle.message
import com.upstack.actions.ListPrFlows
import com.upstack.gh.GhCommands
import com.upstack.gh.ReviewVerdict
import com.upstack.stack.GitHubRepo
import com.upstack.stack.LineNote
import com.upstack.stack.NewerFiles
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrTarget
import com.upstack.stack.PullRequestDataKeys
import com.upstack.stack.PullRequestOverview
import com.upstack.stack.ReviewBlob
import com.upstack.stack.ReviewFile
import com.upstack.stack.ReviewNotes
import com.upstack.ui.kit.componentsOf
import com.upstack.ui.review.LayerChangesPanel
import com.upstack.ui.review.LineCommentDialog
import com.upstack.ui.review.ReviewChangesPanel
import com.upstack.ui.review.ReviewInlayRenderer
import com.upstack.ui.review.SubmitReviewDialog
import java.awt.event.ActionEvent
import java.nio.file.Files

class ReviewChangesFlowTest : FlowTestCase() {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val mergeBase = "c".repeat(40)
    private val github = GitHubRepo("github.com", "acme", "shop")

    override fun tearDown() {
        try { waiting().let { left -> notes.forget(Samples.URL_B, left.map { it.id }) } } finally { super.tearDown() }
    }

    fun `test opens PR changes with all review comments without modifying the stack`() {
        val revisions = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}"""
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = revisions)
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[
          {"id":"T1","path":"a.kt","line":2,"diffSide":"RIGHT","isOutdated":false,"isResolved":false,
           "comments":{"totalCount":1,"nodes":[{"id":"C1","body":"Please fix","url":"https://github.com/acme/shop/pull/12#discussion_r1","author":{"login":"alice"}}]}}
        ],"pageInfo":{"hasNextPage":false}}}}}}]""")
        gh.respond(contents("a.kt"), stdout = blobs("first\\nold\\n", "first\\nnew\\n"))
        val pr = OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false)
        val target = offList(pr)
        val action = ActionManager.getInstance().getAction("Upstack.ReviewChanges")
        assertNotNull(action)
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PullRequestDataKeys.TARGET, target).build()
        val event = TestActionEvent.createTestEvent(action, context)
        onEdt {
            action.update(event)
            assertTrue(event.presentation.description.contains("gh pr view"))
        }
        val opened = view(target)
        waitUntil("files and comments load") { onEdt { opened.loadedFile == "a.kt" } }
        assertEquals(listOf("Please fix"), onEdt { opened.threadsHere.flatMap { it.comments }.map { it.body } })
        assertEquals("both sides in one question", 1, gh.calls().count { it == contents("a.kt") })
        assertFalse(gh.calls().any { it.take(2) == listOf("stack", "merge") })
    }

    fun `test failed read can be retried without losing the requested pull request`() {
        val revisionsArgs = GhCommands.prRevisions(Samples.URL_B)
        gh.respond(revisionsArgs, exit = 1, stderr = "Access denied", times = 1)
        gh.respond(revisionsArgs, stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        gh.respond(contents("a.kt"), stdout = blobs("old\\n", "new\\n"))
        val target = offList(OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false))
        val opened = view(target)
        waitUntil("error is shown") { onEdt { opened.statusText.contains("Access denied") } }
        onEdt { opened.refreshAction.actionPerformed(ActionEvent(opened, ActionEvent.ACTION_PERFORMED, "refresh")) }
        waitUntil("retry loads the file") { onEdt { opened.loadedFile == "a.kt" } }
        assertTrue(gh.calls().count { it == revisionsArgs } >= 3)
    }

    fun `test refresh cancels old file request without replacing the newer error`() {
        val revisionsArgs = GhCommands.prRevisions(Samples.URL_B)
        gh.respond(revisionsArgs, stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":1}""", times = 2)
        gh.respond(revisionsArgs, exit = 1, stderr = "New refresh failure")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"a.kt","status":"modified"}]]""")
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}}]""")
        val held = gh.respond(contents("a.kt"), stdout = blobs("old\\n", "new\\n"), hold = true)
        val target = offList(OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false))
        val opened = view(target)
        try {
            waitUntil("the file is being read") { contents("a.kt") in gh.calls() }
            onEdt { opened.refreshAction.actionPerformed(ActionEvent(opened, ActionEvent.ACTION_PERFORMED, "refresh")) }
            waitUntil("new refresh error") { onEdt { opened.statusText.contains("New refresh failure") } }
            waitUntil("previous file read cancels") { onEdt { opened.fileLoadCompleted } }
            held.release()
            assertNull(onEdt { opened.loadedFile })
            assertTrue(onEdt { opened.statusText.contains("New refresh failure") })
        } finally { held.release() }
    }

    private fun view(target: com.upstack.stack.PrTarget): ReviewChangesPanel =
        onEdt { ReviewChangesPanel(project, target).also { Disposer.register(testRootDisposable, it) } }

    /** The two sides of a file that was there and is, asked at once. */
    private fun contents(path: String) = GhCommands.prFileContents(github, listOf(ReviewBlob(path, mergeBase), ReviewBlob(path, head)))
    /** The files of [threeFiles] after the first one. */
    private val ahead get() = GhCommands.prFileContents(github, listOf(ReviewBlob("src/b.kt", head), ReviewBlob("docs/c.md", mergeBase)))
    private lateinit var threadsRule: FakeGh.Rule

    private fun threads(vararg nodes: String) =
        """[{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[${nodes.joinToString(",")}],"pageInfo":{"hasNextPage":false}}}}}}]"""

    private fun thread(resolved: Boolean = false, vararg bodies: String, id: String = "T1", path: String = "src/a.kt", line: Int = 2) =
        """{"id":"$id","path":"$path","line":$line,"diffSide":"RIGHT","isOutdated":false,"isResolved":$resolved,"comments":{"totalCount":${bodies.size},"nodes":[${
            bodies.withIndex().joinToString(",") { (at, it) -> """{"id":"C$at","body":"$it","url":"https://github.com/acme/shop/pull/12#discussion_r$at","author":{"login":"alice"}}""" }}]}}"""

    /** The changes of #12: three files, none viewed yet. */
    private fun threeFiles(threads: String = threads()): ReviewChangesPanel {
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":3}""")
        gh.respond(GhCommands.prMergeBase(github, base, head), stdout = """{"merge_base_commit":{"sha":"$mergeBase"}}""")
        gh.respond(GhCommands.prFiles(github, 12), stdout = """[[{"filename":"src/a.kt","status":"modified","additions":2,"deletions":1,"patch":"@@ -1,2 +1,3 @@\\n one"},
          {"filename":"src/b.kt","status":"added","additions":4,"deletions":0,"patch":"@@ -0,0 +1 @@\\n+b"},{"filename":"docs/c.md","status":"removed","additions":0,"deletions":3,"patch":"@@ -1 +0,0 @@\\n-c"}]]""")
        threadsRule = gh.respond(GhCommands.reviewThreads(github, 12), stdout = threads)
        gh.respond(GhCommands.viewedFiles(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"id":"PR_12","files":{"nodes":[
          {"path":"src/a.kt","viewerViewedState":"UNVIEWED"},{"path":"src/b.kt","viewerViewedState":"UNVIEWED"},{"path":"docs/c.md","viewerViewedState":"UNVIEWED"}
        ],"pageInfo":{"hasNextPage":false}}}}}}]""")
        gh.respond(contents("src/a.kt"), stdout = blobs("one\\ntwo\\n", "one\\nTWO\\nthree\\n"))
        gh.respond(ahead, stdout = blobs("b\\n", "c\\n"))
        // Opened before the others were asked for.
        gh.respond(GhCommands.prFileContents(github, listOf(ReviewBlob("src/b.kt", head))), stdout = blobs("b\\n"))
        val pr = OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false)
        val panel = onEdt { ReviewChangesPanel(project, offList(pr)).also { Disposer.register(testRootDisposable, it) } }
        waitUntil({ "the first file and the marks are read: ${onEdt { panel.statusText }}" }) { onEdt { panel.loadedFile == "src/a.kt" && panel.canMark } }
        return panel
    }

    fun `test marking a file as viewed tells GitHub and goes to the next one`() {
        val panel = threeFiles()
        assertEquals("Files 3", onEdt { panel.headText })
        assertEquals("Next: src/b.kt", onEdt { panel.nextText })
        val mark = GhCommands.markViewed(github, "PR_12", "src/a.kt", true)
        gh.respond(mark, stdout = "{}")
        onEdt { panel.toggleViewed() }
        waitUntil("the next file is shown") { onEdt { panel.loadedFile } == "src/b.kt" }
        waitUntil("GitHub is told") { mark in gh.calls() }
        awaitIdle()
        assertEquals("Files 3 · 1 viewed", onEdt { panel.headText })
        assertEquals(listOf(mark), gh.calls().filter { call -> call.any { "mutation(" in it } })
        awaitQuiet()
    }

    fun `test two files marked one after the other are both told to GitHub`() {
        val panel = threeFiles()
        val marks = listOf("src/a.kt", "src/b.kt").map { GhCommands.markViewed(github, "PR_12", it, true) }
        marks.forEach { gh.respond(it, stdout = "{}") }
        onEdt { panel.toggleViewed() }
        waitUntil("the next file is shown") { onEdt { panel.loadedFile } == "src/b.kt" }
        onEdt { panel.toggleViewed() }
        waitUntil("GitHub is told of both") { gh.writes() == marks }
        awaitIdle()
        assertEquals("Files 3 · 2 viewed", onEdt { panel.headText })
        awaitQuiet()
    }

    fun `test a push that changes as many lines is read again`() {
        val panel = threeFiles()
        waitUntil("the other files are read") { onEdt { panel.filesInMemory } }
        val size = com.upstack.stack.PrSize(3, 0, 3)
        val reads = { gh.calls().count { it == GhCommands.prRevisions(Samples.URL_B) } }
        val before = reads()
        onEdt { panel.feed(emptyList(), size to head) }
        onEdt { panel.feed(emptyList(), size to head) }
        assertEquals(before, reads())
        onEdt { panel.feed(emptyList(), size to "9".repeat(40)) }
        waitUntil("they are read again") { reads() > before }
        awaitQuiet()
    }

    fun `test a comment on lines is sent by itself and the changes are read again`() {
        val panel = threeFiles()
        val lines = ReviewChangesPanel.LineRange("src/a.kt", new = true, from = 1, to = 1)
        val sent = GhCommands.commentOnLines(github, 12, head, "src/a.kt", true, 1, 1, "Why?")
        gh.respond(sent, stdout = "{}")
        onEdt { panel.send(lines, head, "Why?") }
        waitUntil("the comment is sent and the conversations are read again") {
            sent in gh.calls() && gh.calls().count { it == GhCommands.reviewThreads(github, 12) } == 2
        }
        waitUntil("the file stays") { onEdt { panel.statusText.isEmpty() && panel.loadedFile == "src/a.kt" } }
        awaitQuiet()
    }

    fun `test a mark that GitHub refuses is taken back`() {
        val panel = threeFiles()
        gh.respond(GhCommands.markViewed(github, "PR_12", "src/a.kt", true), exit = 1, stderr = "HTTP 403: Forbidden")
        onEdt { panel.toggleViewed() }
        awaitNotificationWith("HTTP 403: Forbidden")
        waitUntil("the mark is taken back") { onEdt { panel.viewedFiles.isEmpty() } }
        assertEquals("Files 3", onEdt { panel.headText })
        awaitQuiet()
    }

    fun `test the files are filtered by their path, and one asked for is shown anyway`() {
        val panel = threeFiles()
        waitUntil("the other files are read") { onEdt { panel.filesInMemory } }
        onEdt { panel.filterBy("SRC b") }
        assertEquals(listOf("src/b.kt"), onEdt { panel.shownFiles })
        waitUntil("the one left is shown") { onEdt { panel.loadedFile } == "src/b.kt" }
        onEdt { panel.showFile("docs/c.md") }
        assertEquals(3, onEdt { panel.shownFiles.size })
        waitUntil("the one asked for is shown") { onEdt { panel.loadedFile } == "docs/c.md" }
        assertEquals("the files were read before they were opened, in one question", listOf(contents("src/a.kt"), ahead),
            gh.calls().filter { call -> call.any { it.startsWith("e0=") } })
        awaitQuiet()
    }

    // ---------------------------------------------------------------- conversations and comments that wait

    private val notes get() = ReviewNotes.getInstance(project)
    private fun waiting() = notes.of(Samples.URL_B)

    /** *Comment…* on the line [line] of the file as it is, and what is done in its dialog. */
    private fun comment(panel: ReviewChangesPanel, line: Int, act: (LineCommentDialog) -> Unit) {
        waitUntil("the two columns are there") { onEdt { panel.sides != null } }
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<LineCommentDialog>(LineCommentDialog::class.java) {
            override fun doIntercept(component: LineCommentDialog) = act(component)
        })
        onEdt {
            panel.sides!!.second.caretModel.moveToLogicalPosition(LogicalPosition(line - 1, 0))
            componentsOf(panel).filterIsInstance<ActionLink>().single { it.text == "Comment…" }.doClick()
        }
    }

    fun `test a conversation is answered and resolved under its line, and the file stays as it was`() {
        val panel = threeFiles(threads(thread(false, "Please fix")))
        waitUntil("the two columns are there") { onEdt { panel.sides != null } }
        val editor = onEdt { panel.sides!!.second }
        val reply = GhCommands.replyToThread(github, "T1", "Done")
        gh.respond(reply)
        threadsRule.remove()
        val answered = gh.respond(GhCommands.reviewThreads(github, 12), stdout = threads(thread(false, "Please fix", "Done")))
        onEdt { panel.replyArea("T1").text = "Done" ; panel.sendReply("T1") }
        waitUntil("the answer is under the line") { onEdt { panel.threadsHere.single().comments.size } == 2 }
        assertEquals(1, gh.calls().count { it == reply })
        assertEquals("", onEdt { panel.replyArea("T1").text })
        assertSame("the same editor: nothing was put again", editor, onEdt { panel.sides!!.second })
        fun inlay() = onEdt { (editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength).single().renderer as ReviewInlayRenderer).annotation.text }
        assertTrue(inlay(), "Done" in inlay())

        val resolve = GhCommands.setThreadResolved(github, "T1", true)
        gh.respond(resolve)
        answered.remove()
        gh.respond(GhCommands.reviewThreads(github, 12), stdout = threads(thread(true, "Please fix", "Done")))
        onEdt { panel.resolve(panel.threadsHere.single()) }
        waitUntil("it is resolved") { onEdt { panel.threadsHere.single().resolved } }
        assertTrue(inlay(), inlay().startsWith("Resolved"))
        assertSame(editor, onEdt { panel.sides!!.second })
        awaitQuiet()
    }

    fun `test a reply GitHub refuses is still in its box`() {
        val panel = threeFiles(threads(thread(false, "Please fix")))
        gh.respond(GhCommands.replyToThread(github, "T1", "Done"), exit = 1, stderr = "HTTP 403: Forbidden")
        onEdt { panel.replyArea("T1").text = "Done"; panel.sendReply("T1") }
        awaitNotificationWith("HTTP 403: Forbidden")
        waitUntil("it can be sent again") { onEdt { panel.replyArea("T1").isEditable } }
        assertEquals("Done", onEdt { panel.replyArea("T1").text })
        awaitQuiet()
    }

    fun `test a comment waits for the review, is under its line and can be changed or taken away`() {
        val panel = threeFiles()
        comment(panel, 2) { it.composer.text = "Why?"; it.close(DialogWrapper.OK_EXIT_CODE) }
        waitUntil("it is under its line") { onEdt { panel.notesHere.map { it.body } } == listOf("Why?") }
        val note = waiting().single()
        assertEquals(LineNote(note.id, "src/a.kt", true, 2, 2, listOf("TWO"), "Why?", head), note)
        assertEquals("1 comment waits to go with your review.", onEdt { panel.waitingText })
        assertEquals("nothing was sent", emptyList<List<String>>(), gh.writes())
        onEdt { notes.rewrite(Samples.URL_B, note.id, "Why not?") }
        waitUntil("what it says now") { onEdt { panel.notesHere.map { it.body } } == listOf("Why not?") }
        onEdt { notes.forget(Samples.URL_B, listOf(note.id)) }
        waitUntil("it is gone") { onEdt { panel.notesHere.isEmpty() && panel.waitingText.isEmpty() } }
        awaitQuiet()
    }

    fun `test a line far from any change is not commented, and a suggestion starts with the line`() {
        val panel = threeFiles()
        comment(panel, 2) { dialog ->
            dialog.composer.text = "Like this:"
            dialog.suggest.doClick()
            assertEquals("Like this:\n\n```suggestion\nTWO\n```", dialog.text)
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
        }
        assertEquals(emptyList<LineNote>(), waiting())
        // Line 4 is the empty one after the last: GitHub does not have it.
        onEdt {
            panel.sides!!.second.caretModel.moveToLogicalPosition(LogicalPosition(3, 0))
            componentsOf(panel).filterIsInstance<ActionLink>().single { it.text == "Comment…" }.doClick()
        }
        assertEquals(emptyList<LineNote>(), waiting())
        UiInterceptors.clear()
        awaitQuiet()
    }

    fun `test the gutter offers a comment only on the lines GitHub takes, and on the selected ones`() {
        val panel = threeFiles()
        waitUntil("the two columns are there") { onEdt { panel.sides != null } }
        onEdt {
            val (old, new) = panel.gutters
            val editor = panel.sides!!.second
            new.show(2)
            assertTrue(new.mark!!.tooltipText!!, "Comment on line 2." in new.mark!!.tooltipText!!)
            // Lines 1 to 3, with the end of the last one.
            editor.selectionModel.setSelection(0, editor.document.getLineStartOffset(3))
            new.show(2)
            assertTrue(new.mark!!.tooltipText!!, "Comment on lines 1 to 3." in new.mark!!.tooltipText!!)
            new.show(4)
            assertNull("the empty line after the last one is not in the file", new.mark)
            old.show(2)
            assertNotNull(old.mark)
            old.show(null)
            assertNull(old.mark)
        }
        awaitQuiet()
    }

    fun `test the next conversation is the unresolved one below, also in other files`() {
        val panel = threeFiles(threads(thread(false, "Last", id = "T3", path = "src/b.kt", line = 1), thread(false, "Second", line = 3, id = "T2"),
            thread(false, "First", line = 1), thread(true, "Done", id = "T4")))
        waitUntil("the two columns are there") { onEdt { panel.sides != null } }
        fun place() = onEdt { panel.loadedFile to panel.sides?.second?.caretModel?.logicalPosition?.line }
        for (expected in listOf("src/a.kt" to 0, "src/a.kt" to 2, "src/b.kt" to 0, "src/a.kt" to 0)) {
            onEdt { panel.nextConversation() }
            waitUntil({ "$expected, and it is at ${place()}" }) { place() == expected }
        }
        awaitQuiet()
    }

    fun `test a comment of other commits goes to where its lines are, or says they are gone`() {
        notes.add(Samples.URL_B, "src/a.kt", true, 1, 1, listOf("three"), "Here?", "d".repeat(40))
        notes.add(Samples.URL_B, "src/a.kt", true, 1, 1, listOf("nowhere"), "Lost", "d".repeat(40))
        val panel = threeFiles()
        waitUntil({ "they are looked for: ${waiting()}" }) { waiting().map { it.from to it.lost } == listOf(3 to false, 1 to true) }
        assertEquals(head, waiting().first().commit)
        waitUntil("only the one with lines is in the file") { onEdt { panel.notesHere.map { it.body } } == listOf("Here?") }
        waitUntil("it says so") { onEdt { panel.waitingText } == "2 comments wait to go with your review. 1 is about lines that are gone: discard it to send the others." }
        awaitQuiet()
    }

    /** *Submit Review…* of #12 from the list. */
    private fun submitReview(act: (SubmitReviewDialog) -> Unit) {
        gh.respond(GhCommands.pullRequestOverview(github, 12), stdout = OverviewSamples.overview())
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<SubmitReviewDialog>(SubmitReviewDialog::class.java) {
            override fun doIntercept(component: SubmitReviewDialog) = act(component)
        })
        onEdt { ListPrFlows.submitReview(project, offList(OpenPullRequest(12, "API", Samples.URL_B, "feat/b", "feat/a", false))) }
    }

    fun `test a comment written while the review is open goes with it, and closing it keeps its text`() {
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":3}""")
        val opened = mutableListOf<SubmitReviewDialog>()
        submitReview { opened += it }
        waitUntil("it is open") { onEdt { opened.size } == 1 }
        val dialog = opened.single()
        assertFalse("the code can be read behind it", onEdt { dialog.isModal })
        assertFalse("there is nothing to send", onEdt { dialog.isOKActionEnabled })
        notes.add(Samples.URL_B, "src/a.kt", true, 2, 2, listOf("TWO"), "Why?", head)
        waitUntil("it takes it") { onEdt { dialog.notes.map { it.body } == listOf("Why?") && dialog.isOKActionEnabled } }
        onEdt { dialog.composer.text = "Almost"; dialog.close(DialogWrapper.CANCEL_EXIT_CODE) }
        awaitIdle()
        val said = mutableListOf<String>()
        submitReview { said += it.text; it.close(DialogWrapper.CANCEL_EXIT_CODE) }
        waitUntil("it opens again") { onEdt { said.toList() } == listOf("Almost") }
        assertEquals("nothing was sent", 1, waiting().size)
        awaitQuiet()
    }

    fun `test the review takes the comments that wait, and refused none is lost`() {
        gh.respond(GhCommands.prRevisions(Samples.URL_B), stdout = """{"baseRefOid":"$base","headRefOid":"$head","changedFiles":3}""")
        notes.add(Samples.URL_B, "src/a.kt", true, 2, 2, listOf("TWO"), "Why?", head)
        notes.add(Samples.URL_B, "src/b.kt", true, 1, 1, listOf("b"), "And this?", head)
        val id = requireNotNull((PullRequestOverview.parse(OverviewSamples.overview()))).id
        val command = GhCommands.reviewLines(github, id, ReviewVerdict.COMMENT, "", waiting())
        gh.respond(command, exit = 1, stderr = "HTTP 422: no", times = 1)
        gh.respond(command)
        val said = mutableListOf<String>()
        submitReview { said += it.notesText; assertTrue("it can go without a text", it.isOKActionEnabled); it.close(DialogWrapper.OK_EXIT_CODE) }
        awaitNotificationWith("HTTP 422: no")
        assertEquals(listOf("2 comments on the code go with it: a.kt:2, b.kt:1"), said)
        assertEquals(2, waiting().size)
        awaitIdle()
        submitReview { it.close(DialogWrapper.OK_EXIT_CODE) }
        waitUntil("they are on GitHub") { waiting().isEmpty() }
        assertEquals(listOf(command, command), gh.writes())
    }

    fun `test a review does not go with a comment whose lines are gone`() {
        threeFiles()
        notes.add(Samples.URL_B, "src/a.kt", true, 1, 1, listOf("nowhere"), "Lost", "d".repeat(40))
        var said = ""
        submitReview { dialog ->
            said = dialog.notesText
            dialog.composer.text = "All good"
            assertFalse(dialog.isOKActionEnabled)
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
        }
        waitUntil("it says why") { said == "The lines of a.kt:1 are gone. Discard that comment in Changes to submit the review." }
        assertEquals(emptyList<List<String>>(), gh.writes())
        awaitQuiet()
    }

    // ---------------------------------------------------------------- only what is new, and a layer without GitHub

    private val reviewed = "d".repeat(40)

    private fun reviewedBefore(blobs: String): ReviewChangesPanel {
        gh.respond(GhCommands.viewedFiles(github, 12), stdout = """[{"data":{"repository":{"pullRequest":{"id":"PR_12","files":{"nodes":[],"pageInfo":{"hasNextPage":false}},
          "reviews":{"nodes":[{"viewerDidAuthor":true,"state":"APPROVED","body":"","submittedAt":"2026-12-20T10:00:00Z","commit":{"oid":"$reviewed"},"comments":{"nodes":[]}},
            {"viewerDidAuthor":true,"state":"COMMENTED","body":"","submittedAt":"2026-12-21T10:00:00Z","commit":{"oid":"$head"},"comments":{"nodes":[{"replyTo":{"id":"C0"}}]}}]}}}}}]""", times = 1)
        val three = listOf(ReviewFile("src/a.kt", "src/a.kt", "modified"), ReviewFile(null, "src/b.kt", "added"), ReviewFile("docs/c.md", null, "removed"))
        gh.respond(GhCommands.blobIds(github, reviewed, NewerFiles.objects(three, reviewed, head)), stdout = blobs)
        gh.respond(GhCommands.prFileContents(github, listOf(ReviewBlob("src/a.kt", reviewed))), stdout = blobs("one\nTWO\n"))
        gh.respond(GhCommands.prFileContents(github, listOf(ReviewBlob("src/a.kt", reviewed), ReviewBlob("src/a.kt", head))), stdout = blobs("one\nTWO\n", "one\nTWO\nthree\n"))
        return threeFiles()
    }

    fun `test only what changed since the last review is seen, against what was reviewed`() {
        fun id(value: String?) = if (value == null) "null" else """{"oid":"$value"}"""
        val ids = listOf("1", "2", "1", "3", "3", "3", null, null, null).withIndex().joinToString(",") { (at, it) -> """"f$at":${id(it)}""" }
        val panel = reviewedBefore("""{"data":{"repository":{"reviewed":{"oid":"$reviewed"},$ids}}}""")
        waitUntil({ "it is offered: ${onEdt { panel.newsText }}" }) { onEdt { panel.newsText }.startsWith("1 file changed since your review") }
        assertEquals("an answer is not a review", 3, onEdt { panel.shownFiles.size })
        onEdt { panel.seeNew(true) }
        waitUntil({ "the new ones: ${onEdt { panel.shownFiles to panel.statusText }}" }) { onEdt { panel.shownFiles == listOf("src/a.kt") && panel.loadedFile == "src/a.kt" } }
        waitUntil("it is against what was reviewed") { onEdt { panel.sides?.first?.document?.text } == "one\nTWO\n" }
        assertTrue("no comments there", onEdt { panel.gutters.isEmpty() })
        onEdt { panel.seeNew(false) }
        waitUntil("everything again") { onEdt { panel.shownFiles.size == 3 && panel.loadedFile == "src/a.kt" && panel.sides?.first?.document?.text == "one\ntwo\n" } }
        awaitQuiet()
    }

    fun `test a review whose commit is gone is said, and everything is seen`() {
        val panel = reviewedBefore("""{"data":{"repository":{"reviewed":null}}}""")
        waitUntil({ "it is said: ${onEdt { panel.newsText }}" }) { message("changes.new.gone") in onEdt { panel.newsText } }
        onEdt { panel.seeNew(true) }
        assertEquals(3, onEdt { panel.shownFiles.size })
        awaitQuiet()
    }

    fun `test the changes of a layer are read with git, and again after a commit`() {
        git("switch", "-c", "feat/a")
        Files.writeString(repoDir.resolve("one.txt"), "one\n"); git("add", "one.txt"); git("commit", "-m", "One")
        git("switch", "-c", "feat/b")
        git("mv", "one.txt", "moved file.txt")
        Files.writeString(repoDir.resolve("two.txt"), "two\n"); git("add", "two.txt"); git("commit", "-m", "Two")
        // What is below moved on: it is not of this layer.
        git("switch", "feat/a"); git("commit", "--allow-empty", "-m", "More"); git("switch", "feat/b")
        repository.update()
        // The stack itself is read when git moves, and that is not this view.
        fun asked() = gh.calls().count { it.first() != "stack" }
        val before = asked()
        val panel = onEdt { LayerChangesPanel(project, repository, LayerChangesPanel.LocalLayer("feat/b", "feat/a", "feat/b", "feat/a")).also { Disposer.register(testRootDisposable, it) } }
        waitUntil({ "its files: ${onEdt { panel.shownFiles to panel.statusText }}" }) { onEdt { panel.shownFiles == listOf("moved file.txt", "two.txt") && panel.loadedFile == "moved file.txt" } }
        onEdt { panel.showFile("two.txt") }
        waitUntil("the other one") { onEdt { panel.loadedFile } == "two.txt" }
        Files.writeString(repoDir.resolve("three.txt"), "three\n"); git("add", "three.txt"); git("commit", "-m", "Three")
        onEdt { panel.reload() }
        waitUntil("it follows the branch, in the same file") { onEdt { panel.shownFiles.size == 3 && panel.loadedFile == "two.txt" } }
        assertEquals("GitHub is not asked", before, asked())
        awaitQuiet()
    }
}
