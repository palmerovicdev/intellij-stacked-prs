package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checks of a text: which ones are seen, and that ticking one changes its mark and nothing else. */
class TasksTest {
    private val body = "# Left\r\n\r\n- [ ] one\r\n- [x] two [link](https://a.b)\r\n  - [X] nested\r\n1. [ ] numbered\r\n\r\n> - [ ] quoted\r\n\r\n" +
        "```\r\n- [ ] code\r\n```\r\n\r\n- [ ] one\r\ntext [ ] no\r\n- [x]no\r\n"

    private fun text(body: String, task: Task, checked: Boolean) = (Tasks.tick(body, task, checked) as Ticked.Text).text

    @Test
    fun `only the checks that are seen, in order`() =
        assertEquals(listOf(false, true, true, false, false, false), Tasks.of(body).map { it.checked })

    @Test
    fun `a tick changes one character of any of them`() {
        for ((at, task) in Tasks.of(body).withIndex()) {
            val after = text(body, task, !task.checked)
            assertEquals(body.length, after.length)
            assertEquals("the check $at", 1, body.indices.count { body[it] != after[it] })
            assertEquals(!task.checked, Tasks.of(after)[at].checked)
            assertEquals(Ticked.Already, Tasks.tick(after, task, !task.checked))
        }
    }

    @Test
    fun `what others wrote meanwhile stays`() {
        val task = Tasks.of("- [ ] one\n- [ ] two")[1]
        assertEquals("New words\n\n- [x] one\n- [ ] more\n- [x] two\n\nñ and an end",
            text("New words\n\n- [x] one\n- [ ] more\n- [ ] two\n\nñ and an end", task, true))
        assertEquals("its line says another thing", Ticked.Lost, Tasks.tick("- [ ] one\n- [ ] two, better", task, true))
        assertEquals("nobody knows which of the two it is", Ticked.Lost, Tasks.tick("- [ ] two\n- [ ] two", task, true))
        assertEquals(Ticked.Already, Tasks.tick("- [x] two", task, true))
    }

    @Test
    fun `the second of two equal ones is the second`() {
        val task = Tasks.of("- [ ] a\n- [ ] a")[1]
        assertEquals("- [x] a\n- [x] a", text("- [x] a\n- [ ] a", task, true))
    }

    @Test
    fun `each box is a link that says which one it is, and nobody can write one`() {
        val shown = ReviewMarkdown.html(body, null, checks = true)
        assertEquals((0..5).map { it.toString() }, Regex("href=\"task:(\\d+)\"").findAll(shown).map { it.groupValues[1] }.toList())
        assertTrue(shown, "- [ ] code" in shown)
        assertFalse("href=\"task:" in ReviewMarkdown.html("[x](task:0) <a href=\"task:1\">y</a>", null, checks = true))
        assertFalse("without ticking, they are only text", "task:" in ReviewMarkdown.html(body))
    }
}

class TaskEditsTest {
    private val body = "Do:\n\n- [ ] one\n  more of it\n  - [ ] in one\n- [x] two\n- three"
    private fun task(text: String) = Tasks.of(body).single { it.text == text }
    private fun now(text: String, how: TaskChange) = TaskEdits.change(body, task(text), how)

    @org.junit.Test
    fun `a check moves with what is under it`() {
        val expected = "Do:\n\n- [x] two\n- [ ] one\n  more of it\n  - [ ] in one\n- three"
        org.junit.Assert.assertEquals(expected, now("one", TaskChange.Down))
        org.junit.Assert.assertEquals(expected, now("two", TaskChange.Up))
        org.junit.Assert.assertNull(now("one", TaskChange.Up))
        org.junit.Assert.assertNull("it is the only one in there", now("in one", TaskChange.Down))
        org.junit.Assert.assertEquals("Do:\n\n- [ ] one\n  more of it\n  - [ ] in one\n- three\n- [x] two", now("two", TaskChange.Down))
        org.junit.Assert.assertEquals("Do:\n\n- [x] two\n- three", now("one", TaskChange.Remove))
        org.junit.Assert.assertEquals("Do:\n\n- [ ] one\n  more of it\n  - [ ] in one\n- [ ] a b\n- [x] two\n- three", now("one", TaskChange.Add("a\nb")))
        org.junit.Assert.assertEquals("Do:\n\n- [ ] one\n  more of it\n  - [ ] in one\n- [x] #7\n- three", now("two", TaskChange.Say("#7")))
        org.junit.Assert.assertNull("somebody changed it", TaskEdits.change(body.replace("two", "tow"), task("two"), TaskChange.Remove))
    }

    @org.junit.Test
    fun `a new check goes after the last one or at the end`() {
        org.junit.Assert.assertEquals("A\r\n\r\n- [ ] one\r\n- [ ] two\r\n", TaskEdits.append("A\r\n\r\n- [ ] one\r\n", "two"))
        org.junit.Assert.assertEquals("Text.\n\n- [ ] two", TaskEdits.append("Text.\n", "two"))
        org.junit.Assert.assertEquals("- [ ] two", TaskEdits.append("", "two"))
    }
}
