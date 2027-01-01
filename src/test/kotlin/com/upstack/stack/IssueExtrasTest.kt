package com.upstack.stack

import com.upstack.UpstackBundle.message
import com.upstack.flow.IssueSamples
import com.upstack.flow.IssueSamples.github
import com.upstack.gh.IssueCommands
import com.upstack.gh.RepositoryCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Forms, projects, suggestions, the history of a text, several at once, and the labels and milestones of a repository. */
class IssueExtrasTest {
    private val form = """
        name: Bug report
        description: Something fails
        title: "Bug: "
        labels: ["bug", "to look at"]
        assignees: ana, bob
        type: Bug
        body:
          - type: markdown
            attributes:
              value: |
                Thanks for writing.
          - type: input
            id: contact
            attributes: { label: Contact, placeholder: "ex. email" }
            validations: { required: false }
          - type: textarea
            attributes:
              label: Logs
              render: shell
          - type: dropdown
            attributes:
              label: Version
              multiple: true
              options: [1.0, 2.10]
            validations:
              required: true
          - type: checkboxes
            attributes:
              label: Before sending
              options:
                - label: I looked for it
                  required: true
                - label: I can help
    """.trimIndent()

    @Test
    fun `the answers of a form make the text that GitHub makes`() {
        val read = requireNotNull(IssueForm.parse(form))
        assertEquals(listOf("Bug: ", "Bug", listOf("bug", "to look at"), listOf("ana", "bob")), listOf(read.title, read.type, read.labels, read.people))
        assertEquals(FormPart.Text("Thanks for writing.\n"), read.parts.first())
        val answers = mutableListOf<FormAnswer>(listOf(""), listOf("it broke"), emptyList(), emptyList())
        assertEquals("Version", read.missing(answers)?.label)
        answers[2] = listOf("1.0", "2.10")
        assertEquals("Before sending", read.missing(answers)?.label)
        answers[3] = listOf("I looked for it")
        assertNull(read.missing(answers))
        assertEquals("### Contact\n\n_No response_\n\n### Logs\n\n```shell\nit broke\n```\n\n### Version\n\n1.0, 2.10\n\n### Before sending\n\n- [x] I looked for it\n- [ ] I can help",
            read.draft(answers).body)
    }

    @Test
    fun `what is not a form is left out`() {
        for (text in listOf("blank_issues_enabled: false", "a: [b", "", "name: X\nbody:\n  - type: markdown\n    attributes: { value: Hi }")) assertNull(text, IssueForm.parse(text))
    }

    @Test
    fun `gh names the ones it could not change`() {
        val urls = (1..10).map { "https://github.com/acme/shop/issues/$it" }
        assertEquals(mapOf(urls[3] to "'nope' not found"), Refusals.of("failed to update ${urls[3]}: 'nope' not found\nfailed to update 1 issue", urls))
        assertEquals("without names, none changed", 10, Refusals.of("GraphQL: Could not resolve to an issue", urls).size)
    }

    @Test
    fun `what an agent proposes is said in words, and answered with its id`() {
        val some = """"pendingSuggestions":[{"__typename":"PendingLabelSuggestion","rationale":"It says so","actor":{"login":"copilot","id":"A1"},"label":{"id":"L1","name":"bug"}},
            {"__typename":"PendingCloseSuggestion","actor":{"login":"copilot","id":"A1"},"reason":"NOT_PLANNED"},{"__typename":"SomethingNew","actor":{"login":"copilot","id":"A1"}}],"locked":false"""
        val (label, close) = Issue.parse(IssueSamples.issue().replace("\"locked\":false", some))!!.suggestions.also { assertEquals(2, it.size) }
        assertEquals(listOf(message("issue.suggest.label", "bug"), "It says so", "copilot"), listOf(label.text, label.why, label.who))
        val args = IssueCommands.answer(github, "I_7", label, accept = true)
        assertTrue(args.toString(), "of=L1" in args && "applyPendingIssueSuggestions" in args.last() && "{kind: LABEL, labelId: \$of}" in args.last())
        assertTrue("rejectPendingIssueSuggestions" in IssueCommands.answer(github, "I_7", close, accept = false).last())
    }

    @Test
    fun `a version that was deleted has no text`() {
        val text = """{"data":{"node":{"userContentEdits":{"nodes":[{"editedAt":"2026-12-21T10:00:00Z","diff":"two","deletedAt":null,"editor":{"login":"ana"}},
            {"editedAt":"2026-12-20T10:00:00Z","diff":"gone","deletedAt":"2026-12-22T10:00:00Z","editor":null}]}}}}"""
        assertEquals(listOf("ana" to "two", null to null), TextVersion.parse(text)?.map { it.who to it.text })
    }

    @Test
    fun `the projects of the repository and of its owner, each one once`() {
        fun one(id: String, more: String = "") = """{"id":"$id","title":"$id","url":"https://github.com/$id","viewerCanUpdate":true$more}"""
        val board = one("P1", ""","field":{"id":"F","options":[{"id":"o1","name":"Todo"}]}""")
        val all = IssueProject.all("""{"data":{"repository":{"projectsV2":{"nodes":[$board]},"owner":{"projectsV2":{"nodes":[$board,${one("P2")}]}}}}}""")
        assertEquals(listOf("P1" to "Todo", "P2" to null), all?.map { it.id to it.columns?.second?.single()?.name })
        assertTrue(IssueProject.needsScope("Your token has not been granted the required scopes: ['read:project']"))
        assertTrue("clearProjectV2ItemFieldValue" in RepositoryCommands.setColumn(github, "P1", "I", "F", null).last())
    }

    @Test
    fun `the labels and the milestones are read with how much they are used`() {
        fun answer(permission: String, rest: String) = """{"data":{"repository":{"viewerPermission":"$permission",$rest}}}"""
        val labels = ManagedLabel.all(answer("TRIAGE", """"labels":{"nodes":[{"name":"bug","color":"d73a4a","description":null,"issues":{"totalCount":2},"pullRequests":{"totalCount":1},"all":{"totalCount":9}}]}"""))!!
        assertEquals(listOf(ManagedLabel("bug", "d73a4a", "", 2, 1, 9)) to false, labels.all to labels.canChange)
        val milestones = ManagedMilestone.all(answer("WRITE", """"milestones":{"nodes":[{"number":1,"title":"Old","state":"CLOSED","openIssueCount":0,"closedIssueCount":0},
            {"number":2,"title":"Next","state":"OPEN","dueOn":"2027-02-01T12:00:00Z","openIssueCount":1,"closedIssueCount":2}]}"""))!!
        assertEquals(listOf("Next" to 66, "Old" to null), milestones.all.map { it.title to it.done })
        assertEquals("2027-02-01", milestones.all.first().due)
        assertNull("an answer without them is not that there are none", ManagedLabel.all(answer("ADMIN", "\"other\":{}")))
        assertTrue(ManagedLabel.all(answer("ADMIN", "\"labels\":{\"pageInfo\":{\"hasNextPage\":true},\"nodes\":[]}"))!!.isCut)
        assertEquals(listOf("0e8a16", null, null), listOf("#0E8A16", "red", "12345").map(ManagedLabel::color))
        assertEquals(listOf("label", "edit", "bug", "--repo", "acme/shop", "--name", "defect", "--color", "ff0000", "--description", ""), RepositoryCommands.saveLabel(github, "bug", ManagedLabel("defect", "ff0000", "")))
        assertTrue("taken away", "due_on=null" in RepositoryCommands.saveMilestone(github, 2, ManagedMilestone(2, "Next", "", "")))
        assertTrue("it never had one", RepositoryCommands.saveMilestone(github, null, ManagedMilestone(0, "New", "", "")).none { "due_on" in it })
    }

    @Test
    fun `a new issue about a comment quotes it and says where it comes from`() {
        val draft = IssueStarts.about("ana", "\r\n## It **fails**\r\nwith GBP\r\n", "https://github.com/acme/shop/issues/7#c1")
        assertEquals("It **fails**", draft.title)
        assertEquals("> \n> ## It **fails**\n> with GBP\n\n_Originally posted by @ana in https://github.com/acme/shop/issues/7#c1_", draft.body)
        assertEquals(listOf("acme/api"), siblingsOf(github, """[{"nameWithOwner":"Acme/Shop","hasIssuesEnabled":true},{"nameWithOwner":"acme/api","hasIssuesEnabled":true},{"nameWithOwner":"acme/docs","hasIssuesEnabled":false}]"""))
    }
}
