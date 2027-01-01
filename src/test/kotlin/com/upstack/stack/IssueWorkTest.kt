package com.upstack.stack

import com.upstack.flow.IssueSamples
import com.upstack.flow.IssueSamples.github
import com.upstack.gh.GhCommands
import com.upstack.gh.IssueCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What ties an issue to its branches and its pull requests, and what of it is proposed. */
class IssueWorkTest {
    private val ties = IssueTies(github)
    private val seven = Reference(github, 7)
    private val api = Reference(GitHubRepo("github.com", "acme", "api"), 2)
    private fun link(number: Int, open: Boolean = true, id: String = "I_$number") =
        IssueLink(number, "Issue $number", "https://github.com/acme/shop/issues/$number", null, IssueState(open, null, null, null), id)
    private fun tied(fate: Fate, vararg branches: String, number: Int = 7) =
        TiedIssue("I_$number", link(number).url, "Issue $number", Reference(github, number), fate, branches.toList())

    @Test
    fun `a description closes an issue in any of the ways of GitHub, and not by its look`() {
        for (text in listOf("Closes #7", "x\nfixes: #7.", "resolved acme/shop#7", "Close https://github.com/acme/shop/issues/7")) assertTrue(text, ties.closes(text, seven))
        for (text in listOf("#7", "Closes #70", "Encloses #7", "closes acme/api#7", "Part of #7")) assertFalse(text, ties.closes(text, seven))
        assertTrue(ties.closes("Closes acme/api#2", api))
        assertFalse("without its repository it is one of here", ties.closes("Closes #2", api))
        assertEquals(listOf("#7", "acme/api#2"), listOf(ties.name(seven), ties.name(api)))
    }

    @Test
    fun `a tie is written once, and what was said before goes`() {
        assertEquals("What it does\n\nCloses #7", ties.tied("What it does\n", seven, Tie.CLOSES))
        assertEquals("What it does\n\nPart of #7", ties.tied("What it does\n\nCloses #7\n", seven, Tie.PART_OF))
        assertEquals("What it does\n\nCloses #3\nCloses #7", ties.tied("What it does\n\nCloses #3", seven, Tie.CLOSES))
        assertEquals("Closes #7", ties.tied("", seven, Tie.CLOSES))
        assertEquals("a sentence stays, and no longer closes it", "This change #7 by caching.", ties.tied("This change fixes #7 by caching.", seven, null))
        assertEquals("Closes #70", ties.tied("Closes #70\nCloses #7", seven, null))
    }

    @Test
    fun `with the whole stack the last layer closes it and the others name it`() {
        val whole = tied(Fate.WithStack, "a", "b")
        assertEquals(listOf(Tie.PART_OF, Tie.CLOSES), listOf("a", "b").map { whole.tie(it, "b") })
        val layer = tied(Fate.WithLayer("a"), "a", "b")
        assertEquals(listOf(Tie.CLOSES, Tie.PART_OF, null), listOf("a", "b", "c").map { layer.tie(it, "c") })
        assertEquals(listOf(Tie.PART_OF, null), listOf("a", "b").map { tied(Fate.PartOf, "a").tie(it, "b") })
        assertNull(tied(Fate.Nothing, "a").tie("a", "a"))
        assertEquals("a template that closes it by itself is right", "Closes #7", ties.written("Closes #7", listOf(tied(Fate.PartOf, "a")), "a", "a"))
        assertEquals("Text\n\nPart of #7", ties.written("Text", listOf(whole), "a", "b"))
    }

    @Test
    fun `what is proposed comes from what the pull requests close and from what was started`() {
        val started = listOf(StartedIssue(link(7).url, "Started", listOf("a", "b")), StartedIssue(link(8).url, "Other", listOf("z")), StartedIssue(link(9).url, "Whole", listOf("b"), CloseWith.STACK))
        val all = KnownIssues.of(listOf("a" to link(3), "b" to link(7)), started, listOf("a", "b"))
        assertEquals(listOf(3 to Fate.WithLayer("a"), 7 to Fate.WithLayer("b"), 9 to Fate.WithStack), all.map { it.reference.number to it.fate })
        assertEquals(listOf(listOf("a"), listOf("a", "b"), listOf("b")), all.map { it.branches })
        assertEquals("one that nothing closes stays open until it is chosen", listOf(Fate.PartOf), KnownIssues.of(emptyList(), started.take(1), listOf("a")).map { it.fate })
    }

    @Test
    fun `only the pull requests that do something else of their issues are rewritten`() {
        val a = PublishedLayer("a", 11, "https://github.com/acme/shop/pull/11", listOf(link(7).url))
        val b = PublishedLayer("b", 12, "https://github.com/acme/shop/pull/12", emptyList())
        assertEquals(emptyList<Rewrite>(), Rewrite.of(listOf(a, b), listOf(tied(Fate.WithLayer("a"), "a")), "b"))
        val (first, second) = Rewrite.of(listOf(a, b), listOf(tied(Fate.WithStack, "a", "b")), "b")
        assertEquals(listOf(GhCall(GhCommands.editBody(a.url, "Text\n\nPart of #7"))), first.calls(github, "PR_11", "Text\n\nCloses #7"))
        assertEquals("tied by hand, its text does not say it", listOf(GhCall(IssueCommands.tie(github, "I_7", "PR_11", false))), first.calls(github, "PR_11", "Text"))
        assertEquals(listOf(GhCall(GhCommands.editBody(b.url, "Closes #7"))), second.calls(github, "PR_12", ""))
        val answer = """{"data":{"repository":{"pr11":{"id":"PR_11","body":"One"},"pr12":{"id":"PR_12","body":null}}}}"""
        assertEquals(mapOf(11 to ("PR_11" to "One"), 12 to ("PR_12" to "")), Rewrite.bodies(answer, listOf(11, 12)))
        assertNull(Rewrite.bodies(answer, listOf(11, 13)))
    }

    @Test
    fun `a merge closes the issues of what gets in, and the others wait`() {
        fun pr(number: Int, vararg issues: IssueLink, state: PrState = PrState.OPEN) = PrDetails(
            number, "PR $number", "", state, isDraft = false, review = null, checks = null, labels = emptyList(), baseRef = "main", issues = issues.toList())
        val all = listOf(pr(10, link(1), state = PrState.MERGED), pr(11, link(2), link(3, open = false)), pr(12, link(2), link(4)))
        val some = OnMerge.of(all, setOf(11))
        assertEquals(listOf(2) to listOf(4 to 12), some.closes.map { it.number } to some.stay.map { (issue, pull) -> issue.number to pull })
        assertEquals(listOf(2, 4), OnMerge.of(all, setOf(11, 12)).closes.map { it.number })
    }

    @Test
    fun `a branch is called as the issue, without what git does not take`() {
        assertEquals("fix/prices-round-up-7", IssueBranches.propose("Prices: round up!", 7, IssueBranches.prefix("Bug")))
        assertEquals("feat/accion-rapida-7", IssueBranches.propose("Acción rápida", 7, IssueBranches.prefix(null)))
        assertEquals("feat/issue-7", IssueBranches.propose("日本語", 7, "feat/"))
        val long = IssueBranches.propose("a long title that goes on and on and never seems to end at all", 7, "feat/")
        assertTrue(long, long.length <= 50 && !long.contains("--"))
        assertNull(GhCommands.branchNameProblem(long))
        assertEquals(listOf(2506), IssueBranches.numbers("feat/stale-data-2506"))
        assertEquals(emptyList<Int>(), IssueBranches.numbers("feat/v2x-0-99999999999"))
    }

    @Test
    fun `the work of an issue is each thing once, in its stack and with its best reason`() {
        val text = IssueSamples.issue().replace("\"participants\"", "\"linkedBranches\":{\"nodes\":[{\"ref\":{\"name\":\"linked\"}}]},\"participants\"")
        val issue = Issue.parse(text)!!
        val here = WorkHere(github, setOf("main", "feat/a", "feat/b", "try-7", "other-7"), listOf(LocalStack("main", listOf("feat/a", "feat/b"))),
            listOf(StartedIssue(issue.row.url, "x", listOf("feat/a", "gone")), StartedIssue(link(8).url, "y", listOf("other-7"))))
        val groups = IssueWork.of(issue, here)
        val stack = groups.first()
        assertEquals(listOf("main", 2, 0), listOf(stack.base, stack.layers, stack.merged))
        assertEquals(listOf("feat/a" to WorkSource.STARTED, "feat/b" to WorkSource.CLOSES), stack.pieces.map { it.branch to it.source })
        assertEquals(12, stack.closer?.pull?.number)
        assertEquals(setOf("linked" to WorkSource.LINKED, "try-7" to WorkSource.GUESS), groups.drop(1).flatMap { it.pieces }.map { it.branch to it.source }.toSet())
        assertEquals("its repository is not open: only what GitHub says", listOf("feat/b", "linked"), IssueWork.of(issue, null).flatMap { it.pieces }.map { it.branch }.sorted())
    }

    @Test
    fun `what was started survives, and goes with its branch`() {
        val one = StartedIssues()
        one.start("/r", link(7).url, "Title", "a")
        one.start("/r", link(7).url, "Title", "b")
        one.closeWith("/r", link(7).url, CloseWith.STACK)
        val version = one.version.value
        one.start("/r", link(7).url, "Title", "b")
        assertEquals("the same is no change", version, one.version.value)
        one.rename("/r", "a", "c")
        val other = StartedIssues().apply { loadState(one.state) }
        assertEquals(listOf(StartedIssue(link(7).url, "Title", listOf("c", "b"), CloseWith.STACK)), other.of("/r"))
        assertEquals(emptyList<StartedIssue>(), other.of("/other"))
        other.rename("/r", "b", null)
        other.stop("/r", link(7).url, "c")
        assertEquals(emptyList<StartedIssue>(), other.of("/r"))
    }
}
