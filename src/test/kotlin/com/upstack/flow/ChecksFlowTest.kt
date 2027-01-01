package com.upstack.flow

import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.testFramework.TestActionEvent
import com.intellij.ui.UiInterceptors
import com.upstack.actions.LayerSelection
import com.upstack.actions.PrTarget
import com.upstack.actions.StackDataKeys
import com.upstack.stack.GitHubRepo
import com.upstack.stack.StackState
import com.upstack.ui.ChecksPanel
import com.upstack.ui.PrWindow
import java.awt.datatransfer.DataFlavor
import java.util.concurrent.atomic.AtomicReference

/**
 * *Checks…* on a layer: the window with every check of its pull request on the left, read when it
 * opens, and the selected one on the right. A GitHub Actions check shows the steps of its job, each
 * opening to its own lines of the log, the failed one open, its errors at the top, and copies with
 * its context; *Re-run* (GitHub Actions only) and *Open on GitHub* on the failed ones.
 */
class ChecksFlowTest : FlowTestCase() {

    private val checks = listOf("pr", "checks", "12", "--repo", "acme/shop", "--json", "name,state,bucket,link,workflow,description,startedAt,completedAt")
    private val run7001 = listOf("run", "view", "7001", "--repo", "acme/shop", "--json", "jobs")
    private val run7002 = listOf("run", "view", "7002", "--repo", "acme/shop", "--json", "jobs")
    private val log9001 = listOf("run", "view", "--job", "9001", "--repo", "acme/shop", "--log")
    private val log9003 = listOf("run", "view", "--job", "9003", "--repo", "acme/shop", "--log")
    private val rerun = listOf("run", "rerun", "7001", "--failed", "--repo", "acme/shop")

    private val actions = "build / test"
    private val lint = "build / lint"
    private val vercel = "Vercel"
    private val job = "https://github.com/acme/shop/actions/runs/7001/job/9001"

    private val steps = listOf("Set up job", "Run actions/checkout@v4", "Run tests", "Post Run actions/checkout@v4", "Complete job")

    private var window: PrWindow? = null

    override fun tearDown() {
        try {
            window?.let { shown -> onEdt { if (!shown.isDisposed) shown.close(DialogWrapper.CANCEL_EXIT_CODE) } }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** As plugin.xml registers it in the layer menu: with its text and description. */
    private fun action(): AnAction {
        val action = ActionManager.getInstance().getAction("Upstack.Checks")
        assertNotNull("Upstack.Checks is not registered", action)
        return action!!
    }

    private fun loadStack(): StackState.Loaded {
        gh.respond(VIEW, stdout = Samples.VIEW_TWO_LAYERS)
        gh.respond(listOf("api", "graphql"), prefix = true, stdout = Samples.DETAILS_FAILING_CHECKS)
        return awaitState { !it.detailsLoading }
    }

    /** The menu event on the layer of #12, as the Stacks list gives it. */
    private fun event(action: AnAction, loaded: StackState.Loaded): AnActionEvent {
        val layer = loaded.snapshot.layers.first { it.pr?.number == 12 }
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(StackDataKeys.LAYER, LayerSelection(loaded, layer))
            .build()
        return TestActionEvent.createTestEvent(action, context)
    }

    /** gh answers the checks of #12, the jobs of run 7001 and the log of the failed job. */
    private fun respondChecks() {
        gh.respond(checks, stdout = Samples.CHECKS_FAILING)
        gh.respond(run7001, stdout = Samples.RUN_7001_JOBS)
        gh.respond(log9001, stdout = Samples.JOB_9001_LOG)
    }

    /** *Checks…* from the menu of #12; the window, without a screen, once it shows the checks. */
    private fun openChecks(): ChecksPanel {
        val loaded = loadStack()
        val shown = interceptDialog()
        val action = action()
        val event = event(action, loaded)
        onEdt { action.update(event) }
        assertTrue(event.presentation.isVisible)
        assertTrue(event.presentation.isEnabled)

        onEdt { action.actionPerformed(event) }
        return awaitOpened(shown)
    }

    private fun interceptDialog(): AtomicReference<PrWindow> {
        val shown = AtomicReference<PrWindow>()
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<PrWindow>(PrWindow::class.java) {
            override fun doIntercept(component: PrWindow) = shown.set(component)
        })
        return shown
    }

    private fun awaitOpened(shown: AtomicReference<PrWindow>): ChecksPanel {
        waitUntil("the checks window opens") { shown.get() != null }
        window = shown.get()
        val opened = shown.get().view as ChecksPanel
        waitUntil({ "the checks are shown, status: ${onEdt { opened.shownStatus }}" }) { onEdt { opened.isLoaded } }
        return opened
    }

    /** Opens the window and waits for the failed step of `build / test` to show its log. */
    private fun openFailedStep(): ChecksPanel {
        respondChecks()
        val dialog = openChecks()
        awaitLog(dialog, "Run tests")
        return dialog
    }

    private fun awaitLog(dialog: ChecksPanel, step: String): String {
        waitUntil({ "the log of $step is shown: ${texts(dialog)}" }) { onEdt { dialog.logOf(step) } != null }
        return onEdt { dialog.logOf(step) }!!
    }

    private fun links(dialog: ChecksPanel): List<String> = onEdt { dialog.detailLinks().map { it.text } }

    private fun click(dialog: ChecksPanel, link: String) = onEdt {
        val found = dialog.detailLinks().firstOrNull { it.text == link }
        assertNotNull("no link “$link”: ${dialog.detailLinks().map { it.text }}", found)
        found!!.doClick()
    }

    private fun texts(dialog: ChecksPanel): String = onEdt { dialog.detailTexts().joinToString("\n") }

    private fun clipboard(): String = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor).orEmpty()

    /** FakeGh only knows the reads of the stack: `gh pr checks` and `gh run view` also only read. */
    private fun writes(): List<List<String>> = gh.writes().filterNot { it.take(2) == listOf("pr", "checks") || it.take(2) == listOf("run", "view") }

    fun `test opening the window lists the checks failed first and opens the failed step of the first one`() {
        respondChecks()
        val event = event(action(), loadStack())
        onEdt { action().update(event) }
        assertEquals(msg("action.Upstack.Checks.text"), event.presentation.text)
        assertTrue(
            event.presentation.description,
            event.presentation.description.contains("gh pr checks 12 --repo acme/shop --json name,state,bucket,link,workflow,description,startedAt,completedAt"),
        )
        assertNotNull(event.presentation.getClientProperty(ActionUtil.TOOLTIP_TEXT))

        val dialog = openChecks()
        val log = awaitLog(dialog, "Run tests")

        assertEquals("Checks of #12", onEdt { window!!.title })
        assertEquals(listOf(actions, vercel, "preview / deploy-preview", lint), onEdt { dialog.shownChecks() })
        assertEquals(actions, onEdt { dialog.selected })
        assertEquals(steps, onEdt { dialog.shownSteps() })
        assertEquals(listOf("Run tests"), onEdt { dialog.openSteps() })
        // Only the lines of the failed step, as GitHub shows them.
        assertEquals("Run npm test\nnpm test\nFAIL src/cart.test.ts\n  expected 3 items, got 2\nError: Process completed with exit code 1.", log)
        // Its error at the top, with the step that printed it.
        val shown = texts(dialog)
        assertTrue(shown, shown.contains(msg("checks.errors", 1)))
        assertTrue(shown, shown.contains("Process completed with exit code 1.\n"))
        assertEquals(
            listOf(msg("checks.copy.failure"), msg("checks.rerun"), msg("checks.rerun.job"), msg("checks.open"), msg("checks.error.step", 3, "Run tests")),
            links(dialog),
        )
        // Read once each, and nothing written.
        assertEquals(1, gh.calls().count { it == checks })
        assertEquals(1, gh.calls().count { it == run7001 })
        assertEquals(1, gh.calls().count { it == log9001 })
        assertEquals(emptyList<List<String>>(), writes())
    }

    fun `test opening the checks of the same pull request again brings back its window`() {
        respondChecks()
        val first = openChecks()

        val action = action()
        val event = event(action, service.state.value as StackState.Loaded)
        onEdt { action.actionPerformed(event) }
        awaitQuiet()

        // The same window, not a second one reading the checks again.
        assertFalse(first.isDisposed)
        assertEquals(1, gh.calls().count { it == checks })
    }

    fun `test a step opens to its own lines and closes again, reading the log once`() {
        val dialog = openFailedStep()

        onEdt { dialog.clickStep("Set up job") }
        assertEquals(listOf("Set up job", "Run tests"), onEdt { dialog.openSteps() })
        assertEquals("Current runner version: '2.320.0'\nComplete job name: test", awaitLog(dialog, "Set up job"))
        onEdt { dialog.clickStep("Post Run actions/checkout@v4") }
        assertEquals("Post job cleanup.\n/usr/bin/git version", awaitLog(dialog, "Post Run actions/checkout@v4"))

        onEdt { dialog.clickStep("Set up job") }
        assertEquals(listOf("Run tests", "Post Run actions/checkout@v4"), onEdt { dialog.openSteps() })
        assertNull(onEdt { dialog.logOf("Set up job") })
        assertEquals(1, gh.calls().count { it == log9001 })
    }

    fun `test copy failure puts the pull request, the check, the failed step, its errors and its log on the clipboard`() {
        val dialog = openFailedStep()

        click(dialog, msg("checks.copy.failure"))

        assertEquals(
            """
            PR #12 · API
            Check: build / test · failed · GitHub Actions
            Failed step: Run tests (3 of 5)
            Job: $job

            Errors:
            - Process completed with exit code 1.

            Log of "Run tests":
            Run npm test
            npm test
            FAIL src/cart.test.ts
              expected 3 items, got 2
            Error: Process completed with exit code 1.
            """.trimIndent(),
            onEdt { clipboard() },
        )
        // The link says so for a moment.
        assertTrue(links(dialog).toString(), msg("checks.copied") in links(dialog))
        assertEquals(1, gh.calls().count { it == log9001 })
        assertEquals(emptyList<List<String>>(), writes())
    }

    fun `test copying a step copies it with its pull request, check and number`() {
        val dialog = openFailedStep()

        onEdt { dialog.copyStep("Set up job") }

        assertEquals(
            """
            PR #12 · API
            Check: build / test · failed · GitHub Actions
            Step 1 of 5: Set up job · passed
            Job: $job

            Log:
            Current runner version: '2.320.0'
            Complete job name: test
            """.trimIndent(),
            onEdt { clipboard() },
        )
        // Copied without opening it.
        assertEquals(listOf("Run tests"), onEdt { dialog.openSteps() })
    }

    fun `test an error at the top opens the step that printed it`() {
        val dialog = openFailedStep()
        onEdt { dialog.clickStep("Run tests") }
        assertEquals(emptyList<String>(), onEdt { dialog.openSteps() })

        click(dialog, msg("checks.error.step", 3, "Run tests"))

        assertEquals(listOf("Run tests"), onEdt { dialog.openSteps() })
        assertTrue(awaitLog(dialog, "Run tests").endsWith("Error: Process completed with exit code 1."))
    }

    fun `test a job that passed shows its steps closed and reads its log only when one opens`() {
        val dialog = openFailedStep()
        gh.respond(log9003, stdout = Samples.JOB_9003_LOG)

        onEdt { dialog.select(lint) }

        assertEquals(lint, onEdt { dialog.selected })
        assertEquals(listOf("Set up job", "Run lint", "Complete job"), onEdt { dialog.shownSteps() })
        assertEquals(emptyList<String>(), onEdt { dialog.openSteps() })
        assertEquals(listOf(msg("checks.rerun.job"), msg("checks.open")), links(dialog))
        // Same run: its jobs are not read again; and no log until a step opens.
        assertEquals(1, gh.calls().count { it == run7001 })
        assertEquals(0, gh.calls().count { it == log9003 })

        onEdt { dialog.clickStep("Run lint") }

        assertEquals("Run npm run lint\nnpm run lint\nNo problems found.", awaitLog(dialog, "Run lint"))
        assertEquals(1, gh.calls().count { it == log9003 })
    }

    fun `test a job still running lists its steps and says its log comes when it ends`() {
        val dialog = openFailedStep()
        gh.respond(run7002, stdout = Samples.RUN_7002_JOBS)

        onEdt { dialog.select("preview / deploy-preview") }
        waitUntil({ "the steps are shown: ${texts(dialog)}" }) { onEdt { dialog.shownSteps() } == listOf("Set up job", "Deploy") }

        assertTrue(texts(dialog), texts(dialog).contains(msg("checks.log.pending")))
        onEdt { dialog.clickStep("Set up job") }
        assertTrue(texts(dialog), texts(dialog).contains(msg("checks.log.pending")))
        assertFalse(gh.calls().any { it.take(3) == listOf("run", "view", "--job") && it[3] == "9002" })
    }

    fun `test a check of another app shows what it published, offers no re-run and copies it`() {
        val dialog = openFailedStep()
        val before = gh.calls().size

        onEdt { dialog.select(vercel) }

        assertEquals(listOf(msg("checks.copy"), msg("checks.open")), links(dialog))
        val shown = texts(dialog)
        assertTrue(shown, shown.contains("Deployment has failed"))
        assertTrue(shown, shown.contains(msg("checks.why.app", "Vercel")))
        assertTrue(shown, shown.contains(msg("checks.rerun.other", "Vercel")))

        click(dialog, msg("checks.copy"))
        assertEquals("PR #12 · API\nCheck: Vercel · failed · Vercel\nLink: https://vercel.com/acme/shop/AbC123\n\nDeployment has failed", onEdt { clipboard() })
        // What the app published, without asking gh for a log it does not have.
        assertEquals(before, gh.calls().size)
    }

    fun `test re-run on a GitHub Actions check runs gh run rerun --failed and reads the checks again`() {
        respondChecks()
        gh.respond(rerun)
        val dialog = openChecks()
        awaitLog(dialog, "Run tests")

        click(dialog, msg("checks.rerun"))
        awaitNotificationWith(msg("op.rerun.done", "build", 12))
        awaitIdle()
        waitUntil("the checks are read again") { gh.calls().count { it == checks } == 2 }
        waitUntil({ "the window says it was requested: ${texts(dialog)}" }) { texts(dialog).contains(msg("checks.rerun.requested")) }
        awaitQuiet()

        // Still on the same check, with its steps read again.
        assertEquals(actions, onEdt { dialog.selected })
        waitUntil("the jobs are read again") { gh.calls().count { it == run7001 } == 2 }
        assertEquals(listOf(rerun), writes())
    }

    fun `test one job that passed is run again on its own`() {
        respondChecks()
        gh.respond(log9003, stdout = "")
        val rerunLint = listOf("run", "rerun", "--job", "9003", "--repo", "acme/shop")
        gh.respond(rerunLint)
        val dialog = openChecks()
        awaitLog(dialog, "Run tests")
        onEdt { dialog.select(lint) }

        click(dialog, msg("checks.rerun.job"))
        awaitNotificationWith(msg("op.rerun.job.done", "lint", 12))
        awaitIdle()
        waitUntil({ "the window says it was requested: ${texts(dialog)}" }) { texts(dialog).contains(msg("checks.rerun.job.requested", "lint")) }
        awaitQuiet()

        assertEquals(listOf(rerunLint), writes())
    }

    fun `test a run that goes on can be stopped, after asking, and not run again`() {
        respondChecks()
        gh.respond(run7002, stdout = Samples.RUN_7002_JOBS)
        val cancel = listOf("run", "cancel", "7002", "--repo", "acme/shop")
        gh.respond(cancel)
        val dialog = openChecks()
        awaitLog(dialog, "Run tests")
        onEdt { dialog.select("preview / deploy-preview") }
        waitUntil("the jobs of the run are read") { onEdt { dialog.shownSteps() }.isNotEmpty() }
        assertEquals(listOf(msg("checks.stop"), msg("checks.open")), links(dialog))

        answerMessages(Messages.CANCEL)
        click(dialog, msg("checks.stop"))
        assertEquals(emptyList<List<String>>(), writes())

        answerMessages(Messages.OK)
        click(dialog, msg("checks.stop"))
        awaitNotificationWith(msg("op.run.stop.done", "preview", 12))
        awaitIdle()
        waitUntil({ "the window says it was requested: ${texts(dialog)}" }) { texts(dialog).contains(msg("checks.stop.requested")) }
        awaitQuiet()

        assertEquals(listOf(cancel), writes())
    }

    fun `test while a job of its run goes on, the failed ones are not run again`() {
        gh.respond(checks, stdout = Samples.CHECKS_FAILING.replace("runs/7002/job/9002", "runs/7001/job/9002"))
        gh.respond(run7001, stdout = Samples.RUN_7001_JOBS)
        gh.respond(log9001, stdout = Samples.JOB_9001_LOG)
        val dialog = openChecks()
        awaitLog(dialog, "Run tests")

        val off = onEdt { dialog.detailLinks().filter { !it.isEnabled }.map { it.text } }
        assertEquals(listOf(msg("checks.rerun"), msg("checks.rerun.job")), off)
        assertTrue(links(dialog).contains(msg("checks.stop")))
    }

    fun `test a refused re-run shows the error of gh in the window`() {
        respondChecks()
        val refusal = "HTTP 403: Must have admin rights to Repository. (https://api.github.com/repos/acme/shop/actions/runs/7001/rerun-failed-jobs)"
        gh.respond(rerun, exit = 1, stderr = "$refusal\n")
        val dialog = openChecks()
        awaitLog(dialog, "Run tests")

        click(dialog, msg("checks.rerun"))
        waitUntil({ "the error is shown: ${texts(dialog)}" }) { texts(dialog).contains(refusal) }
        awaitIdle()
        awaitQuiet()

        assertEquals(listOf(rerun), writes())
        // Said in the window, where the button was pressed: no second, generic error.
        assertFalse(describeNotifications(), notifications.any { it.type == NotificationType.ERROR })
    }

    fun `test a refresh that fails keeps the steps and the log shown`() {
        gh.respond(checks, stdout = Samples.CHECKS_FAILING, times = 1)
        gh.respond(checks, exit = 1, stderr = "HTTP 502: Bad Gateway\n")
        gh.respond(run7001, stdout = Samples.RUN_7001_JOBS)
        gh.respond(log9001, stdout = Samples.JOB_9001_LOG)
        val dialog = openChecks()
        val log = awaitLog(dialog, "Run tests")

        onEdt { dialog.refresh() }
        waitUntil({ "the error is said: ${onEdt { dialog.shownStatus }}" }) { onEdt { dialog.shownStatus }.contains("HTTP 502: Bad Gateway") }
        awaitQuiet()

        assertEquals(steps, onEdt { dialog.shownSteps() })
        assertEquals(log, onEdt { dialog.logOf("Run tests") })
        assertFalse(texts(dialog), texts(dialog).contains(msg("checks.steps.reading")))
    }

    fun `test the log of a job that ended is not read again by a refresh`() {
        val dialog = openFailedStep()
        onEdt { dialog.refresh() }
        waitUntil("the checks are read again") { gh.calls().count { it == checks } == 2 }
        waitUntil("the log is there again") { onEdt { dialog.isLoaded && dialog.logOf("Run tests") != null } }
        awaitQuiet()
        assertEquals(1, gh.calls().count { it == log9001 })
    }

    fun `test a copy asked while the log is read still happens after a refresh`() {
        onEdt { CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection("before")) }
        gh.respond(checks, stdout = Samples.CHECKS_FAILING)
        gh.respond(run7001, stdout = Samples.RUN_7001_JOBS)
        val held = gh.respond(log9001, stdout = Samples.JOB_9001_LOG, hold = true)
        val dialog = openChecks()
        waitUntil({ "the steps are shown: ${texts(dialog)}" }) { onEdt { dialog.shownSteps() } == steps }

        click(dialog, msg("checks.copy.failure"))
        onEdt { dialog.refresh() }
        waitUntil("the checks are read again") { gh.calls().count { it == checks } == 2 }
        waitUntil("the steps are shown again") { onEdt { dialog.isLoaded && dialog.shownSteps() == steps } }
        held.release()

        waitUntil({ "the failure is copied: ${onEdt { clipboard() }}" }) { onEdt { clipboard() }.startsWith("PR #12 · API\nCheck: build / test · failed") }
        assertTrue(onEdt { clipboard() }, onEdt { clipboard() }.endsWith("Error: Process completed with exit code 1."))
    }

    fun `test the title says the number of the pull request without grouping its digits`() {
        gh.respond(listOf("pr", "checks", "1459", "--repo", "acme/shop", "--json", "name,state,bucket,link,workflow,description,startedAt,completedAt"), stdout = "[]")
        val shown = interceptDialog()
        val target = PrTarget("https://github.com/acme/shop/pull/1459", 1459, GitHubRepo("github.com", "acme", "shop"), null, null)

        onEdt { ChecksPanel.show(project, target) }
        val dialog = awaitOpened(shown)

        assertEquals("Checks of #1459", onEdt { window!!.title })
        assertEquals("No checks on the last commit of #1459.", onEdt { dialog.shownStatus })
    }
}
