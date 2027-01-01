package com.upstack.stack

import com.upstack.flow.IssueSamples
import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import com.upstack.gh.IssueCommands
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The language of the search of issues: reading it, writing it and completing it. */
class IssueSearchTest {
    private val repo = GitHubRepo("github.com", "acme", "shop")
    private val known: (String) -> List<FilterValue> = { name ->
        when (name) {
            "label" -> listOf(FilterValue("good first", "To start with"), FilterValue("bug", color = "ff0000"))
            IssueSearch.FIELD -> listOf(FilterValue("Priority"), FilterValue("Target date"))
            "field.priority" -> listOf(FilterValue("High"), FilterValue("Low"))
            in IssueSearch.DATES -> IssueSearch.dates(LocalDate.of(2027, 1, 1))
            else -> emptyList()
        }
    }

    private fun all(text: String) = IssueSearch.completions(text, known = known).map { it.text }

    @Test
    fun `what is in quotes or in parentheses is one word`() {
        assertEquals(listOf("slow", "label:\"a b\"", "(x OR (y z))", "\"(\"", "end"), IssueSearch.words("  slow label:\"a b\" (x OR (y z)) \"(\"  end"))
        assertEquals(listOf("(half one"), IssueSearch.words("(half one"))
    }

    @Test
    fun `a word goes in the place of the one there was`() {
        val text = "slow label:\"good first\" no:label -label:old \"a b\""
        assertEquals("slow -label:old \"a b\" label:\"big one\"", IssueSearch.with(text, "label", IssueSearch.word("label", "big one")))
        assertEquals("slow -label:old \"a b\"", IssueSearch.with(text, "label", null))
        assertEquals(listOf("label:\"good first\"", "no:label"), IssueSearch.wordsOf(text, "label"))
        assertEquals("good first", IssueSearch.valueOf("label:\"good first\""))
        assertEquals("slow has:type", IssueSearch.toggled("slow", "has:type"))
        assertEquals("slow", IssueSearch.toggled("slow has:type", "has:type"))
        assertEquals("field.\"target date\":>=2027-01-01", IssueSearch.word("field.target date", ">=2027-01-01"))
    }

    @Test
    fun `what is being written is completed with what there is`() {
        assertEquals(listOf("slow -label:"), all("slow -lab"))
        assertEquals(listOf("slow label:\"good first\" "), all("slow label:go"))
        assertEquals(listOf("label:\"good first\" "), all("label:\"good f"))
        assertEquals("also by what it says", listOf("label:\"good first\" "), all("label:start"))
        assertEquals("with commas, the ones before stay", listOf("label:bug,\"good first\" "), all("label:bug,g"))
        assertEquals("inside parentheses too", listOf("(slow OR label:bug "), all("(slow OR label:b"))
        assertEquals(listOf("is:closed "), all("is:clo"))
        assertEquals(listOf("field.Priority:"), all("field.pri"))
        assertEquals(listOf("field.\"Target date\":"), all("field.ta"))
        assertEquals(listOf("field.Priority:High "), all("field.Priority:hi"))
        assertEquals(listOf("created:>=2026-12-25 "), all("created:week"))
        assertEquals(listOf("slow NOT "), all("slow NO").filter { "NOT" in it })
        for (nothing in listOf("label:bug", "label:bug ", "\"lab", "l", "slow (a b)")) assertEquals(nothing, emptyList<String>(), all(nothing))
        assertEquals("everything there is, when it is asked for", IssueSearch.FILTERS.size + 2, IssueSearch.completions("slow ", all = true, known = known).size)
    }

    @Test
    fun `knows what is half written and what GitHub does not have`() {
        assertEquals("label", IssueSearch.asksFor("a -label:"))
        assertNull(IssueSearch.asksFor("label:bug "))
        for (half in listOf("label:", "slow -label:\"", "created:>=", "(a OR type:")) assertTrue(half, IssueSearch.isHalf(half))
        for (whole in listOf("label:bug", "error:", "label: slow", "")) assertFalse(whole, IssueSearch.isHalf(whole))
        val text = "lable:bug -author:me field.Priority:High \"why: this\" https://a.b error: 12:30 (blah:foo OR x)"
        assertEquals(listOf("lable"), IssueSearch.unknown(text))
        assertEquals("slow \"lable:bug\" label:bug", IssueSearch.quoted("slow -lable:bug label:bug"))
        assertEquals("every one that is offered is known", emptyList<String>(), IssueSearch.unknown(IssueSearch.FILTERS.joinToString(" ") { "$it:x" }))
    }

    @Test
    fun `what stays in sight while GitHub answers`() {
        assertTrue(IssueSearch.keeps("label:bug the prices", 7, "The new prices"))
        assertTrue(IssueSearch.keeps("#7", 7, "x"))
        assertFalse(IssueSearch.keeps("other", 7, "The new prices"))
        assertTrue(IssueSearch.narrows("label:bug author:ana", "label:bug slow sort:updated-desc"))
        assertFalse("the ones there are may not have the new one", IssueSearch.narrows("slow", "slow label:bug"))
    }

    @Test
    fun `the groups go in order, and the one without a value is the last`() {
        val rows = requireNotNull(IssueList.parse(IssueSamples.list(emptyList(), null, rows = listOf(
            IssueSamples.row(1), IssueSamples.row(2, ""","status":{"id":"B","name":"Backlog","category":{"key":"backlog"}},"assignees":{"nodes":[{"login":"ana"},{"login":"bob"}]}"""),
            IssueSamples.row(3, ""","status":{"id":"S","name":"In progress","category":{"key":"started"}},"parent":{"number":9,"title":"All","url":"https://github.com/acme/shop/issues/9","state":"OPEN"},
                "issueFieldValues":{"nodes":[{"text":"High","field":{"name":"Priority"}},{"number":5,"field":{"name":"Points"}},{"options":[{"name":"a"},{"name":"b"}],"field":{"name":"Areas"}},{}]}"""),
        )))).all
        fun by(name: String) = IssueGroup.of(name).group(rows).map { (said, some) -> said to some.map { it.number } }
        assertEquals(listOf(3, 1, 2), by("status").flatMap { it.second })
        val planned = requireNotNull(IssueList.parse(IssueSamples.list(emptyList(), null, rows = listOf(IssueSamples.row(1), IssueSamples.row(2, ""","status":{"name":"Todo","category":{"key":"planned"}}"""))))).all
        assertEquals("one without a status goes after the planned ones", listOf(2, 1), IssueGroup.STATUS.group(planned).flatMap { it.second }.map { it.number })
        assertEquals(listOf("ana, bob" to listOf(2), IssueGroup.ASSIGNEE.group(rows).last().first to listOf(1, 3)), by("assignee"))
        assertEquals("#9 All", by("parent").first().first)
        assertEquals("High" to listOf(3), by("field.Priority").first())
        assertEquals(mapOf("Priority" to "High", "Points" to "5", "Areas" to "a, b"), rows[2].fields)
        assertEquals(listOf("Areas", "Points", "Priority"), IssueGroup.all(rows).takeLast(3).map { it.text })
        assertEquals(IssueGroup.OFF, IssueGroup.of("what"))
    }

    @Test
    fun `the views are kept, and one that cannot be read is left out`() {
        val all = listOf(SavedView("Mine \"now\"", IssueView.ASSIGNED, "label:\"a b\"", IssueGroup.STATUS), SavedView("Ñ", IssueView.OPEN, "", IssueGroup.OFF))
        assertEquals(all, SavedView.read(SavedView.write(all)))
        assertEquals(listOf("b"), SavedView.read("""[{"name":"a","view":"GONE"},{"view":"OPEN"},{"name":"b","view":"OPEN"},3]""").map { it.name })
        assertEquals(emptyList<Any>(), SavedView.read(null) + SavedView.read("what"))
    }

    @Test
    fun `each filter reads its values where they are`() = runBlocking {
        val setup = """{"data":{"repository":{"issueTypes":{"nodes":[{"name":"Bug","color":"RED"}]},"planningStatuses":{"nodes":[{"id":"S","name":"Todo"}]},
            "issueFields":{"nodes":[{"__typename":"IssueFieldSingleSelect","id":"F1","name":"Priority","options":[{"id":"O","name":"High"}]},{"__typename":"IssueFieldNumber","id":"F2","name":"Points"}]}}}}"""
        val answers = mapOf(
            GhCommands.repoLabels(repo) to """[{"name":"bug","color":"ff0000","description":"It fails"}]""",
            IssueCommands.setup(repo) to setup,
            IssueCommands.projects(repo) to """{"data":{"repository":{"projectsV2":{"nodes":[{"title":"Roadmap","number":4,"owner":{"login":"acme"}}]}}}}""",
            IssueCommands.teams(repo) to """{"data":{"repository":{"owner":{"teams":{"nodes":[{"combinedSlug":"acme/web","name":"Web"}]}}}}}""",
        )
        val reader = IssueReader(repo, Extended()) { args -> GhResult(args, if (args in answers) 0 else 1, answers[args].orEmpty(), "what: $args") }
        suspend fun of(name: String) = (reader.choices(name) as IssueRead.Success).value
        assertEquals(listOf(FilterValue("bug", "It fails", "ff0000")), of("label"))
        assertEquals(listOf(FilterValue("acme/4", "Roadmap")), of("project"))
        assertEquals(listOf(FilterValue("acme/web", "Web")), of("team"))
        assertEquals(listOf("Bug", "Todo", "Priority", "Points", "High"), listOf("type", "status", IssueSearch.FIELD, "field.priority").flatMap { of(it) }.map { it.value })
        assertEquals(emptyList<Any>(), of("field.points") + of("comments"))
        assertTrue(reader.choices("milestone") is IssueRead.Failure)
        val old = IssueReader(repo, Extended()) { args ->
            if (args == IssueCommands.setup(repo, false)) GhResult(args, 0, """{"data":{"repository":{"issueTemplates":[]}}}""", "")
            else GhResult(args, 1, "", "Field 'issueTypes' doesn't exist on type 'Repository'")
        }
        assertEquals("a server without them has none", emptyList<Any>(), (old.choices("type") as IssueRead.Success).value)
    }
}
