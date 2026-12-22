package com.upstack.stack

import com.upstack.gh.GhCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * The steps of a GitHub Actions job and its log split by step. gh prints every line of
 * `gh run view --job --log` as `UNKNOWN STEP` (GitHub no longer gives the log per step), so the
 * log is split by its own markers within the times of each step. Shaped as a real `pr-body` job.
 */
class JobLogsTest {

    private val jobs = """
        {"jobs":[{"completedAt":"2026-11-27T14:38:41Z","conclusion":"failure","databaseId":140569155334,"name":"pr-body",
          "startedAt":"2026-11-27T14:38:33Z","status":"completed","url":"https://github.com/acme/shop/actions/runs/46017757043/job/140569155334",
          "steps":[
            {"completedAt":"2026-11-27T14:38:37Z","conclusion":"success","name":"Set up job","number":1,"startedAt":"2026-11-27T14:38:36Z","status":"completed"},
            {"completedAt":"2026-11-27T14:38:38Z","conclusion":"success","name":"Run actions/checkout@d23441a","number":2,"startedAt":"2026-11-27T14:38:37Z","status":"completed"},
            {"completedAt":"2026-11-27T14:38:40Z","conclusion":"failure","name":"Check the body against the files","number":3,"startedAt":"2026-11-27T14:38:38Z","status":"completed"},
            {"completedAt":"2026-11-27T14:38:40Z","conclusion":"success","name":"Post Run actions/checkout@d23441a","number":6,"startedAt":"2026-11-27T14:38:40Z","status":"completed"},
            {"completedAt":"2026-11-27T14:38:40Z","conclusion":"success","name":"Complete job","number":7,"startedAt":"2026-11-27T14:38:40Z","status":"completed"}
          ]},
         {"completedAt":"0001-01-01T00:00:00Z","conclusion":"","databaseId":140569155399,"name":"lint","startedAt":"2026-11-27T14:38:35Z",
          "status":"in_progress","url":"https://github.com/acme/shop/actions/runs/46017757043/job/140569155399",
          "steps":[{"completedAt":"0001-01-01T00:00:00Z","conclusion":"","name":"Set up job","number":1,"startedAt":"2026-11-27T14:38:36Z","status":"in_progress"}]}
        ]}
    """.trimIndent()

    private val steps get() = requireNotNull(StackJson.parseRunJobs(jobs)).first().steps

    // `gh run view --job 140569155334 --log`: JOB, the step gh could not name, and the line.
    private fun log(vararg lines: String) = lines.joinToString("\n", postfix = "\n") { "pr-body\tUNKNOWN STEP\t$it" }

    private val output = log(
        "﻿2026-11-27T14:38:36.9749348Z Current runner version: '2.338.2'",
        "2026-11-27T14:38:36.9773204Z ##[group]Runner Image Provisioner",
        "2026-11-27T14:38:36.9774082Z Hosted Compute Agent",
        "2026-11-27T14:38:36.9778527Z ##[endgroup]",
        "2026-11-27T14:38:37.4831383Z Complete job name: pr-body",
        "2026-11-27T14:38:37.5357742Z ##[group]Run actions/checkout@d23441a",
        "2026-11-27T14:38:37.5358524Z with:",
        "2026-11-27T14:38:37.5358790Z   fetch-depth: 1",
        "2026-11-27T14:38:37.5364907Z ##[endgroup]",
        "2026-11-27T14:38:37.7319089Z [command]/usr/bin/git version",
        "2026-11-27T14:38:38.6742344Z HEAD is now at 8d8154f Merge pull request #1453",
        "2026-11-27T14:38:38.8191258Z ##[group]Run if [ ! -f .github/scripts/pr-body-check.sh ]; then",
        "2026-11-27T14:38:38.8192464Z \u001B[36;1mif [ ! -f .github/scripts/pr-body-check.sh ]; then\u001B[0m",
        "2026-11-27T14:38:38.8196615Z \u001B[36;1mbash .github/scripts/pr-body-check.sh\u001B[0m",
        "2026-11-27T14:38:38.8237933Z shell: /usr/bin/bash -e {0}",
        "2026-11-27T14:38:38.8246031Z ##[endgroup]",
        "2026-11-27T14:38:40.1671455Z ##[error]`## Screenshots` needs a golden test of the changed widget",
        "2026-11-27T14:38:40.1680816Z ##[error]Process completed with exit code 1.",
        "2026-11-27T14:38:40.1838693Z Post job cleanup.",
        "2026-11-27T14:38:40.2550115Z [command]/usr/bin/git version",
        "2026-11-27T14:38:40.2618594Z git version 2.56.1",
        "2026-11-27T14:38:40.3835642Z Cleaning up orphan processes",
    )

    private fun texts(log: StepLog?): List<String> = log?.lines.orEmpty().map { it.shown }

    @Test
    fun `the jobs of a run, with their steps, states and times`() {
        val parsed = requireNotNull(StackJson.parseRunJobs(jobs))
        val job = parsed.first()
        assertEquals(140569155334L, job.id)
        assertEquals("pr-body", job.name)
        assertEquals(StepStatus.FAILURE, job.status)
        assertEquals("https://github.com/acme/shop/actions/runs/46017757043/job/140569155334", job.url)
        assertEquals(listOf(1, 2, 3, 6, 7), job.steps.map { it.number })
        assertEquals(
            listOf(StepStatus.SUCCESS, StepStatus.SUCCESS, StepStatus.FAILURE, StepStatus.SUCCESS, StepStatus.SUCCESS),
            job.steps.map { it.status },
        )
        assertEquals(Instant.parse("2026-11-27T14:38:38Z"), job.steps[2].startedAt)
        assertEquals("2s", job.steps[2].duration)

        // Still running: no end yet (GitHub says 0001-01-01), so no duration.
        val running = parsed[1]
        assertEquals(StepStatus.IN_PROGRESS, running.status)
        assertEquals(StepStatus.IN_PROGRESS, running.steps.single().status)
        assertNull(running.steps.single().completedAt)
        assertNull(running.steps.single().duration)
    }

    @Test
    fun `what is not the jobs of a run is not read as jobs`() {
        assertNull(StackJson.parseRunJobs("run 7001 not found"))
        assertEquals(emptyList<ActionsJob>(), StackJson.parseRunJobs("{\"jobs\":[]}"))
    }

    @Test
    fun `durations read as GitHub shows them`() {
        val start = Instant.parse("2026-11-27T14:00:00Z")
        assertEquals("0s", Durations.between(start, start))
        assertEquals("59s", Durations.between(start, start.plusSeconds(59)))
        assertEquals("3m 12s", Durations.between(start, start.plusSeconds(192)))
        assertEquals("1h 5m", Durations.between(start, start.plusSeconds(3900)))
        assertNull(Durations.between(start, null))
        assertNull(Durations.between(null, start))
    }

    @Test
    fun `each step gets its own lines, even steps that start in the same second`() {
        val split = JobLogs.split(output, steps)

        assertEquals(
            listOf("Current runner version: '2.338.2'", "Runner Image Provisioner", "Hosted Compute Agent", "Complete job name: pr-body"),
            texts(split[1]),
        )
        assertEquals(
            listOf("Run actions/checkout@d23441a", "with:", "  fetch-depth: 1", "/usr/bin/git version", "HEAD is now at 8d8154f Merge pull request #1453"),
            texts(split[2]),
        )
        assertEquals(
            listOf(
                "Run if [ ! -f .github/scripts/pr-body-check.sh ]; then",
                "if [ ! -f .github/scripts/pr-body-check.sh ]; then",
                "bash .github/scripts/pr-body-check.sh",
                "shell: /usr/bin/bash -e {0}",
                "Error: `## Screenshots` needs a golden test of the changed widget",
                "Error: Process completed with exit code 1.",
            ),
            texts(split[3]),
        )
        assertEquals(listOf("Post job cleanup.", "/usr/bin/git version", "git version 2.56.1"), texts(split[6]))
        assertEquals(listOf("Cleaning up orphan processes"), texts(split[7]))
    }

    @Test
    fun `the lines say what they are, and the errors of a step are listed`() {
        val failed = requireNotNull(JobLogs.split(output, steps)[3])
        assertEquals(
            listOf(LogKind.GROUP, LogKind.TEXT, LogKind.TEXT, LogKind.TEXT, LogKind.ERROR, LogKind.ERROR),
            failed.lines.map { it.kind },
        )
        assertEquals("Process completed with exit code 1.", failed.lines.last().text)
        assertEquals(
            listOf("`## Screenshots` needs a golden test of the changed widget", "Process completed with exit code 1."),
            failed.errors,
        )
        assertEquals(LogKind.COMMAND, JobLogs.split(output, steps)[2]!!.lines[3].kind)
        assertEquals(emptyList<String>(), JobLogs.split(output, steps)[2]!!.errors)
    }

    @Test
    fun `a long step keeps its last lines, numbered as in the whole step`() {
        val failed = requireNotNull(JobLogs.split(output, steps, max = 2)[3])
        assertEquals(listOf("Error: `## Screenshots` needs a golden test of the changed widget", "Error: Process completed with exit code 1."), texts(failed))
        assertEquals(4, failed.omitted)
        assertEquals(5, failed.firstNumber)
        // The errors are those of the whole step, also the ones left out.
        assertEquals(2, failed.errors.size)
    }

    @Test
    fun `a skipped step has no lines and does not take its neighbours'`() {
        val withSkipped = steps.toMutableList().apply {
            add(2, JobStep(4, "Upload the report", StepStatus.SKIPPED))
        }
        val split = JobLogs.split(output, withSkipped)
        assertEquals(emptyList<String>(), texts(split[4]))
        assertEquals("Run if [ ! -f .github/scripts/pr-body-check.sh ]; then", texts(split[3]).first())
        assertEquals(3, texts(split[6]).size)
    }

    @Test
    fun `a step whose start is not in the log stays empty instead of taking the lines of another`() {
        // Ran in the same second as the end of the failed step, with no `Run` line of its own.
        val missing = steps.toMutableList().apply {
            add(3, JobStep(4, "Save the cache", StepStatus.SUCCESS, Instant.parse("2026-11-27T14:38:40Z"), Instant.parse("2026-11-27T14:38:40Z")))
        }
        val split = JobLogs.split(output, missing)
        assertEquals(emptyList<String>(), texts(split[4]))
        assertEquals(2, split[3]!!.errors.size)
        assertEquals(listOf("Post job cleanup.", "/usr/bin/git version", "git version 2.56.1"), texts(split[6]))
        assertEquals(listOf("Cleaning up orphan processes"), texts(split[7]))
    }

    @Test
    fun `a step of the workflow named Post is not taken for the runner's post step of an action`() {
        // `name: Post coverage comment`: a step of the workflow, not the clean-up of an action.
        val named = steps.map { if (it.number == 3) it.copy(name = "Post coverage comment") else it }
        val split = JobLogs.split(output, named)
        assertEquals("Run if [ ! -f .github/scripts/pr-body-check.sh ]; then", texts(split[3]).first())
        assertEquals(2, split[3]!!.errors.size)
        assertEquals(emptyList<String>(), split[2]!!.errors)
        assertEquals(listOf("Post job cleanup.", "/usr/bin/git version", "git version 2.56.1"), texts(split[6]))
    }

    @Test
    fun `colours are left out also when gh prints their escape as two characters`() {
        // `gh run view --log` prints ESC as `^[`; the log GitHub serves has the real character.
        val printed = output.replace("\u001B", "^[")
        assertEquals(texts(JobLogs.split(output, steps)[3]), texts(JobLogs.split(printed, steps)[3]))
        assertEquals("bash .github/scripts/pr-body-check.sh", texts(JobLogs.split(printed, steps)[3])[2])
    }

    @Test
    fun `the job log as GitHub serves it, without gh's columns, splits the same`() {
        val raw = output.lines().joinToString("\n") { it.substringAfter("UNKNOWN STEP\t") }
        assertEquals(texts(JobLogs.split(output, steps)[3]), texts(JobLogs.split(raw, steps)[3]))
    }

    @Test
    fun `the commands that read the steps and the log of a job`() {
        val run = requireNotNull(ActionsRun.fromLink("https://github.com/acme/shop/actions/runs/7001/job/9001"))
        assertEquals("gh run view 7001 --repo acme/shop --json jobs", GhCommands.display(GhCommands.runJobs(run)))
        assertEquals("gh run view --job 9001 --repo acme/shop --log", GhCommands.display(GhCommands.jobLog(run, 9001)))
    }
}
