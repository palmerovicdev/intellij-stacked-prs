package com.upstack.stack

import com.upstack.UpstackBundle.message
import com.upstack.flow.IssueSamples
import com.upstack.gh.GhResult
import com.upstack.gh.IssueChange
import com.upstack.gh.IssueCommands
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What GitHub says of the issues, and how they are asked for. */
class IssueTest {
    private val repo = GitHubRepo("github.com", "acme", "shop")

    @Test
    fun `an issue with its status, its sub-issues and what happened`() {
        val issue = requireNotNull(Issue.parse(IssueSamples.issue()))
        assertEquals("In progress" to IssueCategory.STARTED, issue.row.state.text to issue.row.state.category)
        assertEquals("the closed one blocks no more", false, issue.row.blocked)
        assertEquals(listOf("IC1", "IC2"), issue.comments.map { it.id })
        assertEquals(listOf(message("issue.event.labeled"), message("issue.event.closed.by"), message("issue.event.assigned.self")),
            issue.events.all.filter { it.comment == null }.map { it.text })
        assertEquals("#9 Fix", issue.events.all.first { it.main && it.comment == null }.link?.text)
        assertEquals("who only subscribed is not said", 5, issue.events.all.size)
    }

    @Test
    fun `without statuses, it says why it is closed`() {
        fun text(state: String, reason: String?) = IssueState.parse(parseJson("""{"state":"$state","stateReason":${reason?.let { "\"$it\"" }}}""") as kotlinx.serialization.json.JsonObject).text
        assertEquals(listOf("issue.open", "issue.closed", "issue.closed.not.planned", "issue.closed.duplicate").map { message(it) },
            listOf(text("OPEN", null), text("CLOSED", "COMPLETED"), text("CLOSED", "NOT_PLANNED"), text("CLOSED", "DUPLICATE")))
    }

    @Test
    fun `a view and the words that are added to it`() {
        assertEquals("repo:acme/shop is:issue state:open slow sort:created-desc", IssueView.search(repo, IssueView.OPEN, " slow "))
        assertEquals("whoever writes a state wants that one", "repo:acme/shop is:issue is:closed sort:created-desc", IssueView.search(repo, IssueView.OPEN, "is:closed"))
        assertEquals("repo:acme/shop is:issue sort:updated-desc", IssueView.search(repo, IssueView.RECENT, ""))
        assertEquals("repo:acme/shop is:issue state:open sort:comments", IssueView.search(repo, IssueView.OPEN, "sort:comments"))
        assertEquals("without the parentheses GitHub would look in every repository", "repo:acme/shop is:issue state:open (slow OR label:bug) sort:comments",
            IssueView.search(repo, IssueView.OPEN, "slow OR sort:comments label:bug"))
        assertEquals("only a closed one has a reason", "repo:acme/shop is:issue assignee:@me reason:completed sort:created-desc", IssueView.search(repo, IssueView.ASSIGNED, "reason:completed"))
        assertEquals("repo:acme/shop is:issue state:open \"the state:open thing\" sort:created-desc", IssueView.search(repo, IssueView.OPEN, "\"the state:open thing\""))
    }

    @Test
    fun `reading again brings the same pages, and nobody is twice`() = runBlocking {
        val asked = mutableListOf<String?>()
        val reader = IssueReader(repo, Extended()) { args ->
            val after = args.firstOrNull { it.startsWith("after=") }?.removePrefix("after=")
            asked += after
            GhResult(args, 0, when (after) {
                null -> IssueSamples.list(listOf(5, 4), "A")
                "A" -> IssueSamples.list(listOf(4, 3), "B")
                else -> IssueSamples.list(listOf(1), null)
            }, "")
        }
        fun of(read: IssueRead<IssueList>) = (read as IssueRead.Success).value
        val first = of(reader.list(IssueView.OPEN, "", 2))
        val second = of(reader.list(IssueView.OPEN, "", 2, before = first))
        assertEquals(listOf(5, 4, 3) to 2, second.all.map { it.number } to second.pages)
        assertEquals(second, of(reader.list(IssueView.OPEN, "", 2, pages = 2)))
        assertEquals(listOf(null, "A", null, "A"), asked)
    }

    @Test
    fun `a server without the new things is asked once for them`() = runBlocking {
        val extended = Extended()
        val asked = mutableListOf<Boolean>()
        val reader = IssueReader(repo, extended) { args ->
            val new = "category" in args.last()
            asked += new
            if (new) GhResult(args, 1, "", "Field 'status' doesn't exist on type 'Issue'") else GhResult(args, 0, IssueSamples.issue(), "")
        }
        repeat(2) { assertTrue(reader.issue(7) is IssueRead.Success) }
        assertEquals(listOf(true, false, false), asked)
        assertFalse(extended.on)
    }

    @Test
    fun `one that cannot be read does not hide the others`() = runBlocking {
        val asked = listOf(Reference(repo, 7), Reference(repo, 9), Reference(repo, 99))
        val reader = IssueReader(repo, Extended()) { args -> GhResult(args, 1, """{"data":{
            "r0":{"issueOrPullRequest":{"__typename":"Issue","id":"I","number":7,"title":"Prices","url":"https://github.com/acme/shop/issues/7","state":"OPEN"}},
            "r1":{"issueOrPullRequest":{"__typename":"PullRequest","number":9,"title":"Fix","url":"https://github.com/acme/shop/pull/9","state":"MERGED","isDraft":false}},
            "r2":{"issueOrPullRequest":null}},"errors":[{"type":"NOT_FOUND"}]}""", "gh: Could not resolve") }
        val names = requireNotNull(reader.names(asked))
        assertEquals("Prices" to message("issue.open"), names.getValue(asked[0]).said)
        assertEquals("Fix" to message("status.merged"), names.getValue(asked[1]).said)
        assertEquals(Named.Unreadable, names[asked[2]])
        assertNull(Named.Unreadable.said)
    }

    @Test
    fun `what was read before stays over the last hundred, but not what was taken out of them`() {
        fun event(id: String, at: String) = IssueEvent(id, java.time.Instant.parse(at), "ana", "x", true)
        val before = IssueEvents(listOf(event("1", "2026-01-01T00:00:00Z"), event("2", "2026-01-02T00:00:00Z"), event("3", "2026-01-03T00:00:00Z")), 3, null)
        val now = IssueEvents(listOf(event("2", "2026-01-02T00:00:00Z"), event("4", "2026-01-04T00:00:00Z")), 3, "C")
        val all = now.after(before)
        assertEquals(listOf("1", "2", "4") to null, all.all.map { it.id } to all.before)
    }
}

/** What a repository offers for its issues, and what changes them. */
class IssueSetupTest {
    private val repo = GitHubRepo("github.com", "acme", "shop")

    @Test
    fun `what a repository offers`() {
        val setup = requireNotNull(IssueSetup.parse("""{"data":{"repository":{"viewerCanCreateIssues":true,"isBlankIssuesEnabled":false,
            "issueTemplates":[{"name":"Bug","title":"Bug: ","body":"What\r\nhappens","type":{"name":"Bug"},"labels":{"nodes":[{"name":"bug"}]},"assignees":{"nodes":[]}}],
            "contactLinks":[{"name":"Forum","about":"Ask","url":"https://a.b"}],"issueTypes":{"nodes":[{"name":"Bug","color":"RED"},null]},
            "planningStatuses":{"nodes":[{"id":"S1","name":"Done","category":{"key":"completed"}}]},
            "suggestedActors":{"nodes":[{"__typename":"User","login":"ana"},{"__typename":"Bot","login":"copilot-swe-agent"}]},
            "issueFields":{"nodes":[{"__typename":"IssueFieldSingleSelect","id":"F1","name":"Priority","options":[{"id":"O1","name":"High"}]},{"__typename":"IssueFieldNew","id":"F2","name":"X"}]}}}}"""))
        assertEquals(listOf(IssueStatus("S1", "Done", IssueCategory.COMPLETED)), setup.statuses)
        assertEquals("one of a kind that is not known is left out", listOf(IssueField("F1", "Priority", FieldKind.ONE, listOf(FieldOption("O1", "High")))), setup.fields)
        assertEquals(listOf("copilot-swe-agent"), setup.agents)
        assertTrue(setup.hasStarts)
        val draft = IssueDraft.from(setup.templates.single())
        assertEquals(IssueDraft("Bug: ", "What\nhappens", listOf("bug"), emptyList(), null, "Bug"), draft)
        assertEquals("what is kept is read as it was", draft, IssueDraft.read(draft.write()))
        assertNull("a server without them says what it has", IssueSetup.parse("""{"data":{"repository":{"issueTemplates":[]}}}""")?.types?.firstOrNull())
    }

    @Test
    fun `a field takes what its kind allows`() {
        fun takes(kind: FieldKind, text: String) = IssueField("F", "Field", kind, emptyList()).takes(text)
        assertEquals(listOf(true, true, false, false), listOf("3", " 2.5 ", "much", "NaN").map { takes(FieldKind.NUMBER, it) })
        assertEquals(listOf(true, false, false), listOf("2026-12-31", "2026-02-30", "tomorrow").map { takes(FieldKind.DATE, it) })
        fun query(kind: FieldKind, vararg values: String) = IssueCommands.setField(repo, "I", "F", kind, values.toList())
        assertTrue("gh has no way to give a number with decimals as one", "numberValue: 2.5}" in query(FieldKind.NUMBER, "2.5").last())
        assertTrue("v1=B" in query(FieldKind.SEVERAL, "A", "B") && "multiSelectOptionIds: [\$v0, \$v1]" in query(FieldKind.SEVERAL, "A", "B").last())
        assertTrue("delete: true" in query(FieldKind.ONE).last())
    }

    @Test
    fun `a change says only what it changes, and is seen before GitHub says it`() {
        val change = IssueChange(addLabels = listOf("a b"), addPeople = listOf("@me", "copilot-swe-agent"), milestone = "", type = "Bug")
        assertEquals(listOf("issue", "edit", "U", "--add-label", "a b", "--add-assignee", "@me", "--add-assignee", "@copilot", "--remove-milestone", "--type", "Bug"), IssueCommands.edit("U", change))
        val issue = change.on(requireNotNull(Issue.parse(IssueSamples.issue())))
        assertEquals(listOf("ana", "me", "copilot-swe-agent"), issue.row.assignees)
        assertEquals(listOf("bug", "a b"), issue.row.labels.map { it.name })
        assertEquals("Bug", issue.row.type?.name)
    }
}
