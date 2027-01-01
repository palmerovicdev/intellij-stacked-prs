package com.upstack.stack

import com.upstack.UpstackBundle.message
import com.upstack.flow.IssueSamples
import com.upstack.flow.IssueSamples.github
import com.upstack.gh.IssueCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What can be tied to an issue, and what cannot before asking GitHub. */
class IssueRelationsTest {
    private val issue = Issue.parse(IssueSamples.issue())!!
    private fun link(number: Int) = IssueLink(number, "T$number", "https://github.com/acme/shop/issues/$number", null, IssueState(true, null, null, null), "I_$number")
    private fun why(relation: Relation, other: IssueLink, own: List<IssueLink> = emptyList(), others: List<IssueLink> = emptyList(), of: Issue = issue) =
        IssueRelations.problem(of, relation, other, own, others)

    @Test
    fun `a chain goes from the nearest up`() {
        fun one(number: Int, parent: String) = """{"id":"I_$number","number":$number,"title":"T","url":"https://github.com/acme/shop/issues/$number","state":"OPEN","parent":$parent}"""
        val text = """{"data":{"r0":{"issue":{"parent":${one(2, one(1, "null"))}}},"r1":{"issue":{"parent":null}}}}"""
        assertEquals(listOf(listOf(2, 1), emptyList()), IssueRelations.chains(text, 2)?.map { all -> all.map { it.number } })
        assertNull("one of them is not in the answer", IssueRelations.chains(text, 3))
    }

    @Test
    fun `what GitHub would refuse is said before`() {
        assertEquals(message("issue.relate.itself"), why(Relation.RELATED, link(7)))
        assertEquals(message("issue.relate.already", "8"), why(Relation.CHILD, link(8)))
        assertEquals(message("issue.relate.circle", "3", "7"), why(Relation.PARENT, link(3), others = listOf(link(7))))
        assertEquals(message("issue.relate.circle", "7", "3"), why(Relation.CHILD, link(3), own = listOf(link(3))))
        assertEquals(message("issue.relate.both", "4"), why(Relation.BLOCKED_BY, link(4), of = issue.copy(blocking = listOf(link(4)))))
        assertEquals(message("issue.relate.most", 100), why(Relation.CHILD, link(300), of = issue.copy(children = (100..199).map(::link))))
        for (relation in Relation.entries) assertNull(relation.name, why(relation, link(30)))
    }

    @Test
    fun `it is seen as it will be, with its counts`() {
        val more = Relation.CHILD.change(issue, link(9), true)
        assertEquals(listOf(8, 9) to (0 to 2), more.children.map { it.number } to more.row.children)
        assertEquals(listOf(9, 8), Relation.CHILD.swap(more, link(9), more.children.first()).children.map { it.number })
        assertEquals(listOf(8), Relation.CHILD.change(more, link(9), false).children.map { it.number })
        assertTrue(Relation.BLOCKED_BY.change(issue, link(9), true).row.blocked)
        assertNull(Relation.PARENT.change(Relation.PARENT.change(issue, link(9), true), link(9), false).parent)
    }

    @Test
    fun `each relation is written with its own command`() {
        fun args(relation: Relation, add: Boolean, moves: Boolean = false) = IssueCommands.relate(github, "I_7", "U7", relation, "I_9", "U9", add, moves)
        assertEquals(listOf("issue", "edit", "U7", "--parent", "U9"), args(Relation.PARENT, true))
        assertEquals(listOf("issue", "edit", "U7", "--remove-parent"), args(Relation.PARENT, false))
        assertEquals(listOf("issue", "edit", "U7", "--add-sub-issue", "U9"), args(Relation.CHILD, true))
        assertEquals("only this way it leaves the one it is in", listOf("issue", "edit", "U9", "--parent", "U7"), args(Relation.CHILD, true, moves = true))
        assertEquals(listOf("issue", "edit", "U7", "--remove-blocking", "U9"), args(Relation.BLOCKING, false))
        assertTrue(args(Relation.RELATED, true).last().contains("addRelatesTo"))
    }
}
