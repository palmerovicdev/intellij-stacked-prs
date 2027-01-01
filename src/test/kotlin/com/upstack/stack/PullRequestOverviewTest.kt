package com.upstack.stack

import com.upstack.flow.OverviewSamples
import com.upstack.flow.OverviewSamples.STATUS
import com.upstack.flow.OverviewSamples.checks
import com.upstack.flow.OverviewSamples.checksPage
import com.upstack.flow.OverviewSamples.overview
import com.upstack.flow.OverviewSamples.run
import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PullRequestOverviewTest {
    private fun parse(text: String = overview()) = requireNotNull(PullRequestOverview.parse(text))

    @Test
    fun `reads what the page shows`() {
        val pr = parse()
        assertEquals("API changes", pr.title)
        assertEquals("me", pr.viewer)
        assertEquals(StackPosition(3, 4, 1), pr.stack)
        assertEquals(listOf("#5 Slow API" to "https://github.com/acme/shop/issues/5"), pr.issues.map { it.named to it.url })
        assertEquals(listOf(Reaction("HEART", 2, true)), pr.reactions)
        assertEquals("only the last deployment of an environment", listOf("slack" to "SUCCESS"), pr.deployments.map { it.environment to it.state })
    }

    @Test
    fun `lists comments and reviews by date without the reviews that say nothing`() {
        val comments = parse().comments
        assertEquals(listOf("IC1", "R1", "R2", "IC2"), comments.map { it.id })
        assertEquals(listOf(false, true, false, false), comments.map { it.bot })
        assertEquals(ReviewState.APPROVED, comments[2].review)
    }

    @Test
    fun `the reviewers are who was asked and who answered, not the author`() {
        val pr = parse()
        assertEquals(listOf(PrReviewer("Maintainers", null, "acme/maintainers"), PrReviewer("bob", ReviewState.APPROVED)), pr.reviewers)
        assertEquals(1, pr.approvals)
        assertEquals("two are required and one is there", 1, pr.missingApprovals)
    }

    @Test
    fun `an approval GitHub still wants counts even with enough of them`() {
        val pr = parse().copy(requiredApprovals = 1)
        assertEquals(1, pr.missingApprovals)
        assertEquals(0, pr.copy(decision = ReviewDecision.APPROVED).missingApprovals)
        assertNull(pr.copy(requiredApprovals = null).missingApprovals)
    }

    @Test
    fun `the review of a code owner is missing even when the rule asks for no number of approvals`() {
        // GitHub leaves reviewDecision empty with zero required approvals, although the pull request is blocked.
        fun read(rule: Boolean, owner: Boolean) = PullRequestOverview.parse(
            OverviewSamples.overview(decision = null)
                .replace(""""requiredApprovingReviewCount":2""", """"requiredApprovingReviewCount":0,"requireCodeOwnerReview":$rule""")
                .replace("""{"requestedReviewer":""", """{"asCodeOwner":$owner,"requestedReviewer":"""),
        )!!
        val pr = read(rule = true, owner = true)
        assertEquals(ReviewDecision.REVIEW_REQUIRED, pr.decision)
        assertEquals(1, pr.missingApprovals)
        assertTrue(pr.reviewers.first().required)
        assertEquals(MergeStatus.APPROVAL_REQUIRED, MergeStatus.of(pr, emptyList(), emptyList()))
        for (other in listOf(read(rule = false, owner = true), read(rule = true, owner = false))) {
            assertNull(other.decision)
            assertEquals(0, other.missingApprovals)
        }
    }

    @Test
    fun `an approved pull request misses no approval, whoever is asked again`() {
        val pr = parse().copy(reviewers = emptyList())
        assertEquals(2, pr.missingApprovals)
        assertEquals(0, pr.copy(decision = ReviewDecision.APPROVED).missingApprovals)
    }

    @Test
    fun `counts the older comments it did not read`() = assertEquals(7, parse(overview(olderComments = 7)).olderComments)

    @Test
    fun `an answer without the pull request is not one`() {
        assertNull(PullRequestOverview.parse(""))
        assertNull(PullRequestOverview.parse("""{"data":{"repository":{"pullRequest":null}}}"""))
    }

    @Test
    fun `checks keep their event, whether they are required and the last run of each`() {
        val read = requireNotNull(OverviewChecks.parse(checks(
            run("test", "FAILURE", startedAt = "2026-12-21T09:00:00Z"), run("test", "SUCCESS", required = true), run("lint", null), STATUS,
        )))
        assertEquals(listOf("CI / test (pull_request)", "CI / lint (pull_request)", "review/verdict"), read.map { it.title })
        assertEquals(listOf(CheckStatus.PASS, CheckStatus.PENDING, CheckStatus.PASS), read.map { it.check.status })
        assertEquals(listOf(true, false, true), read.map { it.required })
        assertEquals("13s", read[0].check.duration)
    }

    @Test
    fun `checks need every page, and none is an empty list`() {
        assertEquals(2, OverviewChecks.parse("[${checksPage(listOf(run("a", "SUCCESS")), true)},${checksPage(listOf(run("b", "SUCCESS")), false)}]")?.size)
        assertNull(OverviewChecks.parse("[${checksPage(listOf(run("a", "SUCCESS")), true)}]"))
        assertEquals(emptyList<OverviewCheck>(), OverviewChecks.parse(OverviewSamples.NO_CHECKS))
        assertNull(OverviewChecks.parse("nope"))
    }

    @Test
    fun `says what stops the merge`() {
        fun status(text: String, checks: List<OverviewCheck>? = emptyList(), threads: List<ReviewThread>? = emptyList()) = MergeStatus.of(parse(text), checks, threads)
        val failed = OverviewChecks.parse(checks(run("test", "FAILURE", required = true)))
        val optional = OverviewChecks.parse(checks(run("test", "FAILURE")))
        val running = OverviewChecks.parse(checks(run("test", null, required = true)))
        assertEquals(MergeStatus.APPROVAL_REQUIRED, status(overview()))
        assertEquals(MergeStatus.DRAFT, status(overview(draft = true)))
        assertEquals(MergeStatus.MERGED, status(overview(state = "MERGED")))
        assertEquals(MergeStatus.CONFLICTS, status(overview(mergeable = "CONFLICTING")))
        assertEquals(MergeStatus.CHECKS_FAILED, status(overview(), failed))
        assertEquals(MergeStatus.CHANGES_REQUESTED, status(overview(decision = "CHANGES_REQUESTED")))
        assertEquals(MergeStatus.READY, status(overview(decision = "APPROVED", mergeState = "UNSTABLE"), optional))
        assertEquals(MergeStatus.CHECKS_RUNNING, status(overview(decision = "APPROVED"), running))
        assertEquals(MergeStatus.BLOCKED, status(overview(decision = null)))
        assertEquals(MergeStatus.BEHIND, status(overview(decision = null, mergeState = "BEHIND")))
        val open = ReviewThreads.parse(OverviewSamples.threads())
        assertEquals(MergeStatus.UNRESOLVED, MergeStatus.of(parse(overview(decision = "APPROVED")).copy(requiresResolution = true), emptyList(), open))
    }

    @Test
    fun `a server without stacks is asked again without them, once`() = runBlocking {
        val asked = mutableListOf<List<String>>()
        val full = GhCommands.pullRequestOverview(OverviewSamples.github, 12)
        val reader = PullRequestOverviewReader(OverviewSamples.github, 12) { args ->
            asked += args
            if (args == full) GhResult(args, 1, "{}", "gh: Field 'stack' doesn't exist on type 'PullRequest'") else GhResult(args, 0, overview(), "")
        }
        assertTrue(reader.read() is OverviewRead.Success)
        assertTrue(reader.read() is OverviewRead.Success)
        assertEquals(listOf(true, false, false), asked.map { it == full })
        assertTrue("stack" !in asked.last().last())
    }

    @Test
    fun `what gh got is used even when a field was refused`() = runBlocking {
        val reader = PullRequestOverviewReader(OverviewSamples.github, 12) { GhResult(it, 1, overview(), "gh: Resource not accessible") }
        assertTrue(reader.read() is OverviewRead.Success)
    }
}
