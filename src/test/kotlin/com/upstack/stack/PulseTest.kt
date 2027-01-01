package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PulseTest {
    private val pull = """{"updatedAt":"1","state":"OPEN","isDraft":false,"baseRefOid":"a","headRefOid":"b","mergeStateStatus":"BLOCKED",
        "reviewDecision":"REVIEW_REQUIRED","autoMergeRequest":null,"comments":{"totalCount":1},"reviewRequests":{"totalCount":2},
        "commits":{"nodes":[{"commit":{"statusCheckRollup":{"state":"PENDING","contexts":{"checkRunCountsByState":[{"state":"SUCCESS","count":3}]}}}}]},
        "reviewThreads":{"nodes":[{"isResolved":false,"comments":{"totalCount":4,"nodes":[{"updatedAt":"5"}]}}]}}"""

    private fun pulse(pull: String) = pulseOf("""{"data":{"repository":{"pullRequest":$pull}}}""")

    @Test
    fun `the same answer is the same pulse`() = assertEquals(pulse(pull), pulse(pull))

    @Test
    fun `each kind of change is another pulse`() {
        val before = pulse(pull)
        listOf(
            "\"updatedAt\":\"1\"" to "\"updatedAt\":\"2\"",
            "\"OPEN\"" to "\"CLOSED\"",
            "\"isDraft\":false" to "\"isDraft\":true",
            "\"baseRefOid\":\"a\"" to "\"baseRefOid\":\"c\"",
            "\"headRefOid\":\"b\"" to "\"headRefOid\":\"c\"",
            "\"BLOCKED\"" to "\"CLEAN\"",
            "\"REVIEW_REQUIRED\"" to "\"APPROVED\"",
            "\"autoMergeRequest\":null" to "\"autoMergeRequest\":{\"enabledAt\":\"1\"}",
            "\"comments\":{\"totalCount\":1}" to "\"comments\":{\"totalCount\":2}",
            "\"reviewRequests\":{\"totalCount\":2}" to "\"reviewRequests\":{\"totalCount\":1}",
            "\"PENDING\"" to "\"FAILURE\"",
            "\"count\":3" to "\"count\":4",
            "\"isResolved\":false" to "\"isResolved\":true",
            "\"comments\":{\"totalCount\":4" to "\"comments\":{\"totalCount\":5",
            "\"updatedAt\":\"5\"" to "\"updatedAt\":\"6\"",
        ).forEach { (from, to) ->
            val changed = pull.replace(from, to)
            assertNotEquals("the test changes something: $from", pull, changed)
            assertNotEquals(from, before, pulse(changed))
        }
    }

    @Test
    fun `what is not an answer is no pulse`() {
        assertNull(pulse("null"))
        assertNull(pulseOf(""))
        assertNull(pulseOf("gh: not found"))
    }
}
