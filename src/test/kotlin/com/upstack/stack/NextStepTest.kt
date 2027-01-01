package com.upstack.stack

import com.upstack.flow.OverviewSamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextStepTest {
    private fun pr(text: String = OverviewSamples.overview()) = requireNotNull(PullRequestOverview.parse(text))

    private fun step(status: MergeStatus, pr: PullRequestOverview = pr(), threads: List<ReviewThread>? = emptyList()) = NextStep.of(status, pr, threads)

    @Test
    fun `each state has its step`() {
        assertEquals(NextStep.MERGE, step(MergeStatus.READY))
        assertEquals("the merge window reads it again", NextStep.MERGE, step(MergeStatus.UNKNOWN))
        assertEquals(NextStep.MARK_READY, step(MergeStatus.DRAFT))
        assertEquals(NextStep.SEE_CHECKS, step(MergeStatus.CHECKS_FAILED))
        assertEquals(NextStep.SEE_THREADS, step(MergeStatus.UNRESOLVED))
        assertEquals(NextStep.CHECK_OUT, step(MergeStatus.CONFLICTS))
        listOf(MergeStatus.BLOCKED, MergeStatus.MERGED, MergeStatus.CLOSED).forEach { assertNull(step(it)) }
    }

    @Test
    fun `who did not write it reviews it, and its author asks for a review`() {
        assertEquals(NextStep.REVIEW, step(MergeStatus.APPROVAL_REQUIRED, pr().copy(author = "carol", viewer = "me")))
        assertEquals(NextStep.ASK_REVIEW, step(MergeStatus.APPROVAL_REQUIRED, pr().copy(author = "me", viewer = "me")))
        assertNull("without permission there is nothing to offer", step(MergeStatus.APPROVAL_REQUIRED, pr().copy(author = "me", viewer = "me", canEdit = false)))
    }

    @Test
    fun `the branch of a layer is not updated alone`() {
        assertNull(step(MergeStatus.BEHIND, pr()))
        assertEquals(NextStep.UPDATE_BRANCH, step(MergeStatus.BEHIND, pr().copy(stack = null)))
    }
}
