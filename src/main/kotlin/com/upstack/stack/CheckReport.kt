package com.upstack.stack

/**
 * What *Copy* puts on the clipboard in the checks window: first where it comes from (the pull
 * request, the check, the step and its page), then what it says (the errors and the log). Plain
 * text, to paste into an issue, a chat or an assistant that has not seen the window.
 */
object CheckReport {

    /** One step of [job]: its errors and its log. */
    fun step(number: Int, title: String?, check: PrCheck, job: ActionsJob, step: JobStep, log: StepLog): String = buildList {
        addAll(header(number, title, check))
        add("Step ${positionOf(job, step)}: ${step.name} · ${word(step.status)}")
        add("Job: ${job.url.ifBlank { check.link }}")
        addErrors(log.errors)
        add("")
        add(if (log.omitted > 0) "Log (the last ${log.lines.size} of ${log.omitted + log.lines.size} lines):" else "Log:")
        log.lines.forEach { add(it.shown) }
    }.joinToString("\n")

    /**
     * Why [job] failed: its failed steps, every error of the job and the log of each failed step.
     * [logs]: by [JobStep.number], as JobLogs.split gives them.
     */
    fun failure(number: Int, title: String?, check: PrCheck, job: ActionsJob, logs: Map<Int, StepLog>): String = buildList {
        addAll(header(number, title, check))
        val failed = failedSteps(job, logs)
        if (failed.isNotEmpty()) {
            val label = if (failed.size == 1) "Failed step" else "Failed steps"
            add("$label: " + failed.joinToString(", ") { "${it.name} (${positionOf(job, it)})" })
        }
        add("Job: ${job.url.ifBlank { check.link }}")
        addErrors(job.steps.flatMap { logs[it.number]?.errors.orEmpty() })
        failed.forEach { step ->
            val log = logs[step.number] ?: return@forEach
            add("")
            add(if (log.omitted > 0) "Log of \"${step.name}\" (the last ${log.lines.size} of ${log.omitted + log.lines.size} lines):" else "Log of \"${step.name}\":")
            log.lines.forEach { add(it.shown) }
        }
    }.joinToString("\n")

    /** A check of another app: what it published about itself. */
    fun app(number: Int, title: String?, check: PrCheck): String = buildList {
        addAll(header(number, title, check))
        if (check.link.isNotBlank()) add("Link: ${check.link}")
        if (check.description.isNotBlank()) {
            add("")
            add(check.description)
        }
    }.joinToString("\n")

    /** The steps that failed or were cancelled while running; if none, the ones that printed an error. */
    fun failedSteps(job: ActionsJob, logs: Map<Int, StepLog>): List<JobStep> =
        job.steps.filter { (it.status == StepStatus.FAILURE || it.status == StepStatus.CANCELLED) && it.ran }
            .ifEmpty { job.steps.filter { logs[it.number]?.errors.orEmpty().isNotEmpty() } }

    private fun header(number: Int, title: String?, check: PrCheck): List<String> = listOf(
        "PR #$number" + (title?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
        "Check: ${check.title} · ${word(check.status)}" + (check.app?.let { " · $it" } ?: ""),
    )

    private fun MutableList<String>.addErrors(errors: List<String>) {
        if (errors.isEmpty()) return
        add("")
        add("Errors:")
        errors.forEach { add("- $it") }
    }

    /** `3 of 5`: where [step] is among the steps GitHub lists, not GitHub's own number, which has gaps. */
    private fun positionOf(job: ActionsJob, step: JobStep): String = "${job.steps.indexOf(step) + 1} of ${job.steps.size}"

    private fun word(status: CheckStatus): String = when (status) {
        CheckStatus.FAIL -> "failed"
        CheckStatus.CANCELLED -> "cancelled"
        CheckStatus.PENDING -> "running"
        CheckStatus.PASS -> "passed"
        CheckStatus.SKIPPED -> "skipped"
    }

    private fun word(status: StepStatus): String = when (status) {
        StepStatus.SUCCESS -> "passed"
        StepStatus.FAILURE -> "failed"
        StepStatus.CANCELLED -> "cancelled"
        StepStatus.SKIPPED -> "skipped"
        StepStatus.IN_PROGRESS -> "running"
        StepStatus.QUEUED -> "queued"
    }
}
