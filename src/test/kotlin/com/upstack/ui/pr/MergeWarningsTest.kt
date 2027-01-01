package com.upstack.ui.pr

import com.upstack.UpstackBundle.message
import com.upstack.stack.ChecksState
import com.upstack.stack.PrDetails
import com.upstack.stack.PrState
import com.upstack.stack.ReviewDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeWarningsTest {
    private fun details(review: ReviewDecision? = null, checks: ChecksState? = null, conflicts: Boolean = false, behind: Boolean = false) =
        PrDetails(1, "Cart", "https://github.com/a/b/pull/1", PrState.OPEN, false, review, checks, emptyList(), "main", hasConflicts = conflicts, isBehind = behind)

    @Test
    fun `nothing is said of what goes well, nor of what is not known`() {
        assertEquals("", mergeWarnings(listOf(1 to details(ReviewDecision.APPROVED, ChecksState.SUCCESS), 2 to details(), 3 to null), "main"))
    }

    @Test
    fun `each problem names its pull requests`() {
        val said = mergeWarnings(
            listOf(1 to details(checks = ChecksState.FAILURE), 2 to details(ReviewDecision.CHANGES_REQUESTED, ChecksState.PENDING), 3 to details(conflicts = true), 4 to details(behind = true)), "main",
        )
        listOf(message("merge.warning.review", "#2"), message("merge.warning.checks", "#1, #2"), message("merge.warning.conflicts", "#3"), message("merge.warning.behind", "#4", "main"))
            .forEach { assertTrue("$it in $said", it in said) }
    }
}
