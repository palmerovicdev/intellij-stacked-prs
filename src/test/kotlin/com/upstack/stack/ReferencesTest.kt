package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a text names: `#12`, `GH-12`, `owner/name#12` and addresses. */
class ReferencesTest {
    private val web = "https://github.com/acme/app"
    private fun of(body: String) = References.of(body, web).map { "${it.repo.owner}/${it.repo.name}#${it.number}" }

    @Test
    fun `each one once, and nothing of the code`() {
        assertEquals(listOf("acme/app#7", "acme/api#2", "acme/app#9", "acme/app#8"), of("#7 and #7, acme/api#2, GH-9\n\n`#5` $web/pull/8"))
        assertEquals(emptyList<String>(), of("a/b/c#1 word#2 \$#x and $web/pull/8/files"))
    }

    @Test
    fun `an address with something after the number`() {
        assertEquals(7, References.parse("$web/issues/7#issuecomment-9")?.number)
        assertNull(References.parse("$web/pull/7/files"))
        assertNull(References.parse("$web/issues/0"))
    }

    @Test
    fun `the address of another repository says which one`() {
        val shown = ReviewMarkdown.html("$web/issues/3 https://github.com/acme/api/issues/4", web)
        assertTrue(shown, ">#3</a>" in shown && ">acme/api#4</a>" in shown)
    }
}
