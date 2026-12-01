package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** What *Copy* puts on the clipboard: the pull request, the check and the step, then the content. */
class CheckReportTest {

    private val link = "https://github.com/acme/shop/actions/runs/7001/job/9001"
    private val check = PrCheck("pr-body", CheckStatus.FAIL, "PR body", link, "", ActionsRun.fromLink(link))

    private val steps = listOf(
        JobStep(1, "Set up job", StepStatus.SUCCESS),
        JobStep(2, "Run actions/checkout@v4", StepStatus.SUCCESS),
        JobStep(3, "Check the body against the files", StepStatus.FAILURE, Instant.parse("2026-11-27T14:38:38Z"), Instant.parse("2026-11-27T14:38:40Z")),
        JobStep(6, "Post Run actions/checkout@v4", StepStatus.SUCCESS),
        JobStep(7, "Complete job", StepStatus.SUCCESS),
    )
    private val job = ActionsJob(9001, "pr-body", StepStatus.FAILURE, link, steps)

    private val failedLog = StepLog(
        listOf(
            LogLine(LogKind.GROUP, "Run bash .github/scripts/pr-body-check.sh"),
            LogLine(LogKind.TEXT, "shell: /usr/bin/bash -e {0}"),
            LogLine(LogKind.ERROR, "`## Screenshots` needs a golden test"),
            LogLine(LogKind.ERROR, "Process completed with exit code 1."),
        ),
        errors = listOf("`## Screenshots` needs a golden test", "Process completed with exit code 1."),
    )
    private val logs = mapOf(1 to StepLog(listOf(LogLine(LogKind.TEXT, "Current runner version: '2.338.2'"))), 3 to failedLog)

    @Test
    fun `a step goes with its pull request, check, number, errors and log`() {
        assertEquals(
            """
            PR #1459 · feat(websites): draw icons by asset id
            Check: PR body / pr-body · failed · GitHub Actions
            Step 3 of 5: Check the body against the files · failed
            Job: $link

            Errors:
            - `## Screenshots` needs a golden test
            - Process completed with exit code 1.

            Log:
            Run bash .github/scripts/pr-body-check.sh
            shell: /usr/bin/bash -e {0}
            Error: `## Screenshots` needs a golden test
            Error: Process completed with exit code 1.
            """.trimIndent(),
            CheckReport.step(1459, "feat(websites): draw icons by asset id", check, job, steps[2], failedLog),
        )
    }

    @Test
    fun `a step that passed has no errors, and a long one says what was left out`() {
        val log = StepLog(listOf(LogLine(LogKind.TEXT, "Current runner version: '2.338.2'")), omitted = 40)
        assertEquals(
            """
            PR #1459
            Check: PR body / pr-body · failed · GitHub Actions
            Step 1 of 5: Set up job · passed
            Job: $link

            Log (the last 1 of 41 lines):
            Current runner version: '2.338.2'
            """.trimIndent(),
            CheckReport.step(1459, null, check, job, steps[0], log),
        )
    }

    @Test
    fun `the failure is the failed step with every error of the job`() {
        assertEquals(
            """
            PR #1459 · feat(websites): draw icons by asset id
            Check: PR body / pr-body · failed · GitHub Actions
            Failed step: Check the body against the files (3 of 5)
            Job: $link

            Errors:
            - `## Screenshots` needs a golden test
            - Process completed with exit code 1.

            Log of "Check the body against the files":
            Run bash .github/scripts/pr-body-check.sh
            shell: /usr/bin/bash -e {0}
            Error: `## Screenshots` needs a golden test
            Error: Process completed with exit code 1.
            """.trimIndent(),
            CheckReport.failure(1459, "feat(websites): draw icons by asset id", check, job, logs),
        )
    }

    @Test
    fun `a cancelled job counts only the steps that ran as failed`() {
        val cancelled = ActionsJob(
            9001, "pr-body", StepStatus.CANCELLED, link,
            listOf(
                JobStep(1, "Set up job", StepStatus.SUCCESS, Instant.parse("2026-11-27T14:38:36Z"), Instant.parse("2026-11-27T14:38:37Z")),
                JobStep(2, "Run tests", StepStatus.CANCELLED, Instant.parse("2026-11-27T14:38:37Z"), Instant.parse("2026-11-27T14:40:00Z")),
                // Cancelled before it started: it did not run, so it did not fail.
                JobStep(3, "Upload the report", StepStatus.CANCELLED),
            ),
        )
        assertEquals(listOf("Run tests"), CheckReport.failedSteps(cancelled, emptyMap()).map { it.name })
    }

    @Test
    fun `a check of another app goes with what the app published`() {
        val vercel = PrCheck("Vercel", CheckStatus.FAIL, "", "https://vercel.com/acme/shop/AbC123", "Deployment has failed", null)
        assertEquals(
            """
            PR #12 · Add the cart
            Check: Vercel · failed · Vercel
            Link: https://vercel.com/acme/shop/AbC123

            Deployment has failed
            """.trimIndent(),
            CheckReport.app(12, "Add the cart", vercel),
        )
    }
}
