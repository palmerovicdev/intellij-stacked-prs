package com.upstack.ui

import com.intellij.CommonBundle
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColorUtil
import com.intellij.ui.IdeBorderFactory
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import com.upstack.UpstackBundle.message
import com.upstack.actions.PrTarget
import com.upstack.actions.StackFlows
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.stack.ActionsJob
import com.upstack.stack.ActionsRun
import com.upstack.stack.CheckReport
import com.upstack.stack.CheckStatus
import com.upstack.stack.ChecksRead
import com.upstack.stack.JobLogs
import com.upstack.stack.JobStep
import com.upstack.stack.LogKind
import com.upstack.stack.PrCheck
import com.upstack.stack.RerunOutcome
import com.upstack.stack.StackJson
import com.upstack.stack.StackService
import com.upstack.stack.StepLog
import com.upstack.stack.StepStatus
import kotlinx.coroutines.Job
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Action
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTextPane
import javax.swing.KeyStroke
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.text.AttributeSet
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

/**
 * *Checks…*: every check of a pull request, read with `gh pr checks` when the window opens (not on
 * every refresh of the stack), as GitHub shows a run: the checks on the left, failed first, and
 * the selected one on the right.
 *
 * A check of GitHub Actions shows the steps of its job (`gh run view --json jobs`), each one
 * opening to its own lines of the job's log (`gh run view --job --log`, split by JobLogs), the
 * errors of the job at the top and *Copy* with its context (CheckReport): the failure, or any one
 * step. The failed steps open by themselves. A check of another app shows what it published. On
 * the failed ones, *Re-run* (GitHub Actions only, `gh run rerun --failed`) and *Open on GitHub*; on
 * any job that ended, *Re-run this job*, and while something of its run goes on, *Stop the run*.
 * Every option says on hover what it does and the command it runs, and the line at the bottom
 * shows the last command, to repeat it in the terminal.
 */
internal class ChecksDialog(private val project: Project, private val target: PrTarget) : DialogWrapper(project) {

    private val service = StackService.getInstance(project)
    private val readCommand = StackFlows.checksCommand(target)

    // The number as text: MessageFormat would group its digits (#1,459).
    private val number = target.number.toString()
    private val prTitle = target.details?.title?.takeIf { it.isNotBlank() }

    private val header = WrappingText(listOfNotNull("#$number", prTitle).joinToString(" · "))
    private val statusIcon = JLabel().apply { verticalAlignment = SwingConstants.TOP }
    private val statusText = WrappingText(textFont = JBFont.small(), textColor = NamedColorUtil.getInactiveTextColor())
    private val model = CollectionListModel<PrCheck>()
    private val list = JBList(model)
    private val detail = Column()
    private var detailScroll: JBScrollPane? = null
    private val preview = CommandPreview()
    private val running = AnimatedIcon.Default()

    /** The checks last read, failed first; null until the first read succeeds. */
    private var checks: List<PrCheck>? = null
    private var reading = false
    private var reads = 0

    /** The check shown on the right, by [keyOf]; it stays selected when the checks are read again. */
    private var selectedKey: String? = null
    private var builtKey: String? = null
    private var resetting = false

    /**
     * Counts the times what was read of the runs was dropped, which happens when the checks are read
     * again. A run or log read before then is from an older state: it is not shown.
     */
    private var generation = 0

    /** The jobs of each run read, by run. A refresh that reads the checks reads them again. */
    private val runs = HashMap<Long, Read<List<ActionsJob>>>()

    /** The log of each job, split by step, by job. */
    private val logs = HashMap<Long, Read<Map<Int, StepLog>>>()

    /** The open steps, by [stepKey]. */
    private val open = HashSet<String>()

    /** The jobs whose failed steps were opened by themselves: once closed, they stay closed. */
    private val opened = HashSet<Long>()

    /** What to copy once the log of its job is read, by job. */
    private val pendingCopies = HashMap<Long, () -> Unit>()

    /** What was last asked of each run from this window. */
    private val asked = HashMap<Long, Asked>()
    private val jobs = mutableListOf<Job>()

    /** The steps of the selected job as last built, by [stepKey], in order; and the log of each open one. */
    private val stepRows = LinkedHashMap<String, StepRow>()
    private val logPanes = HashMap<String, JTextPane>()

    // For the tests, which see no window without a screen: what it shows and its options.
    internal val isLoaded: Boolean get() = checks != null && !reading
    internal val shownStatus: String get() = statusText.text
    internal val selected: String? get() = selectedCheck()?.title

    internal fun shownChecks(): List<String> = model.items.map { it.title }

    /** Selects [title] in the list, as a click on it does. */
    internal fun select(title: String) {
        val check = model.items.firstOrNull { it.title == title } ?: error("no check $title in ${shownChecks()}")
        list.setSelectedValue(check, true)
    }

    /** Every text on the right: the check, its notes, errors, steps and the logs shown, not the options. */
    internal fun detailTexts(): List<String> = texts(detail)

    internal fun detailLinks(): List<ActionLink> = links(detail).filter { it.text.isNotEmpty() }

    internal fun shownSteps(): List<String> = stepRows.values.map { it.step.name }

    internal fun openSteps(): List<String> = stepRows.values.filter { it.isOpen }.map { it.step.name }

    /** A click on the step [name]: opens or closes it. */
    internal fun clickStep(name: String) = rowNamed(name).toggle()

    /** Its copy button. */
    internal fun copyStep(name: String) = rowNamed(name).copyLink.doClick()

    /** The log shown under the step [name]; null while it is closed or not read. */
    internal fun logOf(name: String): String? = stepRows.entries.firstOrNull { it.value.step.name == name }?.key?.let { logPanes[it]?.text }

    /** *Refresh*, as its button does. */
    internal fun refresh() = refreshAction.actionPerformed(ActionEvent(list, ActionEvent.ACTION_PERFORMED, null))

    private fun rowNamed(name: String): StepRow =
        stepRows.values.firstOrNull { it.step.name == name } ?: error("no step $name in ${shownSteps()}")

    private val refreshAction = object : DialogWrapperAction(message("checks.refresh")) {
        init {
            putValue(Action.SHORT_DESCRIPTION, Help(message("help.checks.refresh", number), listOf(Help.gh(readCommand))).html)
        }

        override fun doAction(e: ActionEvent) {
            service.requestRefresh()
            reload()
        }
    }

    init {
        title = message("checks.title", number)
        // Not modal: Dispatchers.EDT without a modality waits for modal dialogs to close, and a
        // re-run goes through StackService.execute, which saves the documents on the EDT first.
        isModal = false
        setCancelButtonText(message("checks.close"))
        init()
        reload()
    }

    override fun createActions(): Array<Action> = arrayOf(cancelAction)

    override fun createLeftSideActions(): Array<Action> = arrayOf(refreshAction)

    // Not the key of the narrow window it replaced, so it does not open that small.
    override fun getDimensionServiceKey(): String = "Upstack.Checks.Steps"

    override fun getPreferredFocusedComponent(): JComponent = list

    override fun createCenterPanel(): JComponent {
        val status = JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
            isOpaque = false
            add(statusIcon, BorderLayout.WEST)
            add(statusText, BorderLayout.CENTER)
        }
        val top = JPanel(VerticalLayout(JBUI.scale(4))).apply {
            isOpaque = false
            add(header)
            add(status)
        }
        list.apply {
            cellRenderer = CheckRenderer()
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            emptyText.clear()
            putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true)
            addListSelectionListener { event -> if (!event.valueIsAdjusting && !resetting) selectedValue?.let(::select) }
        }
        val scroll = JBScrollPane(detail).apply {
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            border = JBUI.Borders.empty()
        }.also { detailScroll = it }
        val splitter = OnePixelSplitter(false, "Upstack.Checks.Splitter", LIST_PROPORTION).apply {
            firstComponent = JBScrollPane(list).apply { border = JBUI.Borders.empty() }
            secondComponent = scroll
            preferredSize = JBUI.size(WIDTH, HEIGHT)
            border = IdeBorderFactory.createBorder()
        }
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(top, BorderLayout.NORTH)
            add(splitter, BorderLayout.CENTER)
            add(preview, BorderLayout.SOUTH)
        }
    }

    override fun dispose() {
        jobs.forEach { it.cancel(null) }
        super.dispose()
    }

    // ---------------------------------------------------------------- reading

    private fun reload() {
        val read = ++reads
        reading = true
        refreshAction.isEnabled = false
        showStatus(AnimatedIcon.Default(), message("checks.loading", number))
        preview.show(listOf(readCommand))
        jobs += service.launch {
            val result = StackFlows.readChecks(project, target)
            onEdt { if (read == reads) loaded(result) }
        }
    }

    private fun loaded(result: ChecksRead) {
        reading = false
        refreshAction.isEnabled = true
        when (result) {
            is ChecksRead.Failed -> showStatus(AllIcons.General.Error, message("checks.read.failed", result.error))
            is ChecksRead.Loaded -> {
                val sorted = result.checks.sortedWith(compareBy<PrCheck> { it.status.ordinal }.thenBy { it.title.lowercase() })
                // What was read of the runs may have changed (a re-run, a job that ended): read it
                // again. Only now: if the checks could not be read, what was shown stays.
                generation++
                runs.clear()
                logs.clear()
                val previous = selectedCheck()
                checks = sorted
                if (sorted.isEmpty()) showStatus(null, message("checks.none", number))
                else showStatus(null, summary(sorted))
                val keep = sorted.firstOrNull { keyOf(it) == selectedKey }
                    ?: sorted.firstOrNull { it.title == previous?.title }
                    ?: sorted.firstOrNull()
                resetting = true
                try {
                    model.replaceAll(sorted)
                    if (keep != null) list.setSelectedValue(keep, true) else list.clearSelection()
                } finally {
                    resetting = false
                }
                if (keep != null) return select(keep)
                selectedKey = null
            }
        }
        rebuild()
    }

    private fun summary(checks: List<PrCheck>): String = CheckStatus.entries.mapNotNull { status ->
        val count = checks.count { it.status == status }
        if (count == 0) null else message("checks.summary.${key(status)}", count)
    }.joinToString(" · ")

    private fun showStatus(icon: Icon?, text: String) {
        statusIcon.icon = icon
        statusText.text = text
    }

    /** Shows [check] on the right; for GitHub Actions, reads the steps of its run if they are not read yet. */
    private fun select(check: PrCheck) {
        selectedKey = keyOf(check)
        val run = check.run
        if (run != null) {
            readRun(run)
            jobOf(check)?.let { prepare(run, it) }
        }
        rebuild()
    }

    private fun readRun(run: ActionsRun) {
        if (runs[run.id] != null) return
        runs[run.id] = Read.Reading
        preview.show(listOf(GhCommands.runJobs(run)))
        val read = generation
        jobs += service.launch {
            val result: Read<List<ActionsJob>> = try {
                val output = StackFlows.readRunJobs(project, target, run)
                StackJson.parseRunJobs(output.stdout)?.let { Read.Done(it) }
                    ?: Read.Failed(output.errorText.ifEmpty { "exit code ${output.exitCode}" })
            } catch (_: GhNotFoundException) {
                Read.Failed(message("state.gh.missing"))
            }
            onEdt {
                // The checks were read again since: that reading is the one that counts.
                if (read != generation) return@onEdt
                runs[run.id] = result
                selectedCheck()?.let { check -> if (check.run?.id == run.id) jobOf(check)?.let { prepare(run, it) } }
                rebuild()
            }
        }
    }

    /** The first time a job that failed is shown, its failed steps open and its log is read. */
    private fun prepare(run: ActionsRun, job: ActionsJob) {
        if (job.status.finished && opened.add(job.id)) {
            CheckReport.failedSteps(job, emptyMap()).forEach { open += stepKey(job, it) }
        }
        if (job.status == StepStatus.FAILURE || job.steps.any { stepKey(job, it) in open }) readLog(run, job)
    }

    private fun readLog(run: ActionsRun, job: ActionsJob) {
        // A job that has not ended has no log yet.
        if (!job.status.finished || logs[job.id] != null) return
        logs[job.id] = Read.Reading
        preview.show(listOf(GhCommands.jobLog(run, job.id)))
        val read = generation
        jobs += service.launch {
            val result: Read<Map<Int, StepLog>> = try {
                val output = StackFlows.readJobLog(project, target, run, job.id)
                if (output.ok) Read.Done(JobLogs.split(output.stdout, job.steps))
                else Read.Failed(output.errorText.ifEmpty { "exit code ${output.exitCode}" })
            } catch (_: GhNotFoundException) {
                Read.Failed(message("state.gh.missing"))
            }
            onEdt {
                if (read != generation) return@onEdt
                logs[job.id] = result
                rebuild()
                pendingCopies.remove(job.id)?.invoke()
            }
        }
    }

    // ---------------------------------------------------------------- what each option does

    private fun toggleStep(run: ActionsRun, job: ActionsJob, step: JobStep) {
        val key = stepKey(job, step)
        if (!open.remove(key)) {
            open += key
            readLog(run, job)
        }
        rebuild()
    }

    /** Opens the step [step] and brings it into view: where an error at the top was printed. */
    private fun reveal(run: ActionsRun, job: ActionsJob, step: JobStep) {
        open += stepKey(job, step)
        readLog(run, job)
        rebuild(reveal = stepKey(job, step))
    }

    private fun copyFailure(check: PrCheck, link: ActionLink) {
        val run = check.run ?: return copy(CheckReport.app(target.number, prTitle, check), link)
        val job = jobOf(check) ?: return
        when (val log = logs[job.id]) {
            is Read.Done -> copy(CheckReport.failure(target.number, prTitle, check, job, log.value), link)
            Read.Reading, null -> {
                if (!job.status.finished) return copy(CheckReport.failure(target.number, prTitle, check, job, emptyMap()), link)
                // Once read; the link is a new one by then.
                pendingCopies[job.id] = { copyFailure(check, currentLink(message("checks.copy.failure")) ?: link) }
                readLog(run, job)
            }
            is Read.Failed -> copy(CheckReport.failure(target.number, prTitle, check, job, emptyMap()), link)
        }
    }

    private fun copyStep(check: PrCheck, run: ActionsRun, job: ActionsJob, step: JobStep) {
        val key = stepKey(job, step)
        when (val log = logs[job.id]) {
            is Read.Done -> copy(CheckReport.step(target.number, prTitle, check, job, step, log.value[step.number] ?: StepLog.EMPTY), stepRows[key]?.copyLink)
            Read.Reading, null -> {
                if (!job.status.finished) return copy(CheckReport.step(target.number, prTitle, check, job, step, StepLog.EMPTY), stepRows[key]?.copyLink)
                pendingCopies[job.id] = { copyStep(check, run, job, step) }
                readLog(run, job)
            }
            is Read.Failed -> copy(CheckReport.step(target.number, prTitle, check, job, step, StepLog.EMPTY), stepRows[key]?.copyLink)
        }
    }

    /** Puts [text] on the clipboard; [link] says so for a moment (a text link "Copied", an icon a tick). */
    private fun copy(text: String, link: ActionLink?) {
        CopyPasteManager.getInstance().setContents(StringSelection(text))
        if (link == null) return
        // What it said before the first copy: a second click while it says "Copied" keeps it.
        val before = (link.getClientProperty(BEFORE_COPY) as? Pair<*, *>) ?: (link.text to link.icon).also { link.putClientProperty(BEFORE_COPY, it) }
        val (text, icon) = before
        if ((text as String).isEmpty()) link.icon = AllIcons.Actions.Checked else link.text = message("checks.copied")
        val copies = ((link.getClientProperty(COPIES) as? Int) ?: 0) + 1
        link.putClientProperty(COPIES, copies)
        javax.swing.Timer(COPIED_MILLIS) {
            onEdt {
                // Only the last copy puts it back.
                if (link.getClientProperty(COPIES) != copies) return@onEdt
                if (text.isEmpty()) link.icon = icon as Icon? else link.text = text
            }
        }.apply { isRepeats = false; start() }
    }

    private fun currentLink(text: String): ActionLink? = links(detail).firstOrNull { it.text == text }

    private fun rerun(check: PrCheck) {
        val run = check.run ?: return
        ask(run, Ask.RerunFailed, GhCommands.rerunFailed(run)) { StackFlows.rerunFailed(project, target, check, it) }
    }

    private fun rerunJob(check: PrCheck, job: ActionsJob) {
        val run = check.run ?: return
        ask(run, Ask.RerunJob(check.name), GhCommands.rerunJob(run, job.id)) { StackFlows.rerunJob(project, target, check, job.id, it) }
    }

    /** Asks first: what the jobs had done is lost. */
    private fun stop(check: PrCheck) {
        val run = check.run ?: return
        val running = runningIn(run)
        val confirmed = MessageDialogBuilder.okCancel(
            message("checks.stop.title", workflowOf(check)),
            message("checks.stop.text", running.size, running.joinToString(", ") { it.name }),
        )
            .yesText(message("checks.stop"))
            .noText(CommonBundle.getCancelButtonText())
            .icon(Messages.getWarningIcon())
            .ask(project)
        if (confirmed) ask(run, Ask.Stop, GhCommands.cancelRun(run)) { StackFlows.stopRun(project, target, check, it) }
    }

    private fun ask(run: ActionsRun, what: Ask, command: List<String>, start: ((RerunOutcome) -> Unit) -> Unit) {
        if (isAsking(run)) return
        asked[run.id] = Asked(what, null)
        preview.show(listOf(command))
        rebuild()
        start { outcome ->
            onEdt {
                if (outcome == RerunOutcome.NotRun) asked.remove(run.id) else asked[run.id] = Asked(what, outcome)
                if (outcome == RerunOutcome.Requested) reload()
                rebuild()
            }
        }
    }

    private fun isAsking(run: ActionsRun): Boolean = asked[run.id]?.let { it.outcome == null } == true

    /** The checks of [run] that have not ended, as they were last read. */
    private fun runningIn(run: ActionsRun): List<PrCheck> = checks.orEmpty().filter { it.run?.id == run.id && it.status == CheckStatus.PENDING }

    /** Why nothing of [run] can be run again now: GitHub waits for all of it to end. */
    private fun rerunBlock(run: ActionsRun): String? {
        val running = runningIn(run).size
        return when {
            isAsking(run) -> message("checks.asking")
            running > 0 -> message("checks.rerun.running", running)
            else -> null
        }
    }

    private fun workflowOf(check: PrCheck): String = check.workflow.ifEmpty { check.name }

    // ---------------------------------------------------------------- the right side

    /**
     * Rebuilds the right side. It stays where it was while the same check is shown: rebuilding drops
     * the option that was clicked, so the focus moves on and the view used to follow it to the end.
     */
    private fun rebuild(reveal: String? = null) {
        val check = selectedCheck()
        val key = check?.let(::keyOf)
        val viewport = detailScroll?.viewport
        val position = viewport?.viewPosition?.takeIf { key != null && key == builtKey }
        stepRows.clear()
        logPanes.clear()
        detail.removeAll()
        if (check != null) detailOf(check).forEach(detail::add)
        builtKey = key
        detail.revalidate()
        detail.repaint()
        if (viewport != null) {
            val y = position?.y ?: 0
            fun restore() {
                val most = (viewport.view?.height ?: 0) - viewport.height
                viewport.viewPosition = Point(0, y.coerceIn(0, maxOf(0, most)))
            }
            // Once laid out, and again after whatever the focus change scrolls; then, the step to show.
            onEdt {
                restore()
                onEdt {
                    restore()
                    reveal?.let(stepRows::get)?.let { row -> row.scrollRectToVisible(Rectangle(0, 0, row.width, row.height)) }
                }
            }
        }
    }

    private fun detailOf(check: PrCheck): List<JComponent> = buildList {
        add(headerOf(check))
        add(linkRow(optionsOf(check)))
        check.run?.let { asked[it.id] }?.let { add(askedNote(it)) }
        val run = check.run
        if (run == null) {
            add(appView(check))
            if (check.needsAttention) add(small(message("checks.rerun.other", appOf(check))))
            return@buildList
        }
        when (val read = runs[run.id]) {
            null, Read.Reading -> add(loading(message("checks.steps.reading")))
            is Read.Failed -> add(WrappingText(message("checks.steps.failed", read.error), AllIcons.General.Error, JBFont.small()))
            is Read.Done -> {
                val job = jobOf(check)
                if (job == null) add(small(message("checks.job.missing", check.name, run.id.toString())))
                else addAll(jobView(check, run, job))
            }
        }
    }

    /** The state as an icon, the name, and what it is: workflow, state, app and how long it took. */
    private fun headerOf(check: PrCheck): JComponent {
        val name = JBLabel(check.name).apply { font = JBFont.h4() }
        val about = listOfNotNull(
            check.workflow.takeIf { it.isNotEmpty() },
            message("checks.status.${key(check.status)}"),
            check.app,
            check.duration,
        ).joinToString(" · ")
        val lines = JPanel(VerticalLayout(JBUI.scale(2))).apply {
            isOpaque = false
            add(name)
            add(small(about))
        }
        return JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(4)
            add(JBLabel(iconOf(check.status)).apply { verticalAlignment = SwingConstants.TOP }, BorderLayout.WEST)
            add(lines, BorderLayout.CENTER)
        }
    }

    private fun optionsOf(check: PrCheck): List<ActionLink> = buildList {
        val run = check.run
        if (check.needsAttention) {
            if (run != null) {
                val job = jobOf(check)
                add(
                    ActionLink(message("checks.copy.failure")) { event -> copyFailure(check, event.source as ActionLink) }.apply {
                        icon = AllIcons.Actions.Copy
                        isEnabled = job != null
                        showHelp(Help(message("help.checks.copy.failure", check.name), listOfNotNull(job?.let { Help.gh(GhCommands.jobLog(run, it.id)) })))
                    }
                )
                add(
                    ActionLink(message("checks.rerun")) { rerun(check) }.apply {
                        icon = AllIcons.Actions.Restart
                        val block = rerunBlock(run)
                        isEnabled = block == null
                        // The run id as text: MessageFormat would group its digits (7,001).
                        showHelp(Help(block ?: message("help.checks.rerun", workflowOf(check), run.id.toString()), listOf(Help.gh(GhCommands.rerunFailed(run)))))
                    }
                )
            } else {
                add(
                    ActionLink(message("checks.copy")) { event -> copyFailure(check, event.source as ActionLink) }.apply {
                        icon = AllIcons.Actions.Copy
                        showHelp(Help(message("help.checks.copy.app", appOf(check))))
                    }
                )
            }
        }
        if (run != null) {
            val job = jobOf(check)
            if (job != null && check.status != CheckStatus.PENDING && check.status != CheckStatus.SKIPPED) {
                add(
                    ActionLink(message("checks.rerun.job")) { rerunJob(check, job) }.apply {
                        icon = AllIcons.Actions.Restart
                        val block = rerunBlock(run)
                        isEnabled = block == null
                        showHelp(Help(block ?: message("help.checks.rerun.job", check.name), listOf(Help.gh(GhCommands.rerunJob(run, job.id)))))
                    }
                )
            }
            if (runningIn(run).isNotEmpty()) {
                add(
                    ActionLink(message("checks.stop")) { stop(check) }.apply {
                        icon = AllIcons.Actions.Suspend
                        isEnabled = !isAsking(run)
                        val text = if (isEnabled) message("help.checks.stop", workflowOf(check), run.id.toString()) else message("checks.asking")
                        showHelp(Help(text, listOf(Help.gh(GhCommands.cancelRun(run)))))
                    }
                )
            }
        }
        if (check.link.isNotBlank()) {
            add(
                ActionLink(message("checks.open")) { BrowserUtil.browse(check.link) }.apply {
                    icon = AllIcons.Ide.External_link_arrow
                    showHelp(Help(message("help.checks.open", check.link)))
                }
            )
        }
    }

    /** What an app that is not GitHub Actions published about the check: all there is to show here. */
    private fun appView(check: PrCheck): JComponent = JPanel(VerticalLayout(JBUI.scale(3))).apply {
        isOpaque = false
        add(WrappingText(check.description.ifBlank { message("checks.why.none", appOf(check)) }))
        add(small(message("checks.why.app", appOf(check))))
    }

    private fun jobView(check: PrCheck, run: ActionsRun, job: ActionsJob): List<JComponent> = buildList {
        val log = logs[job.id]
        if (log is Read.Done) errorsView(run, job, log.value)?.let(::add)
        if (log is Read.Failed) add(WrappingText(message("checks.log.failed", log.error), AllIcons.General.Error, JBFont.small()))
        if (!job.status.finished) add(small(message("checks.log.pending")))
        val failed = job.steps.count { it.status == StepStatus.FAILURE }
        val about = listOfNotNull(
            message("checks.steps.count", job.steps.size),
            if (failed > 0) message("checks.steps.failed.count", failed) else null,
        ).joinToString(" · ")
        add(section(message("checks.steps"), about, StackColors.DRAFT))
        if (job.steps.isEmpty()) {
            add(small(message("checks.steps.none")))
            return@buildList
        }
        val box = JPanel(VerticalLayout(0)).apply {
            isOpaque = false
            border = IdeBorderFactory.createBorder()
        }
        job.steps.forEachIndexed { index, step ->
            val key = stepKey(job, step)
            val row = StepRow(check, run, job, step, isOpen = key in open, first = index == 0)
            stepRows[key] = row
            box.add(row)
            if (row.isOpen) box.add(stepBody(job, step, key))
        }
        add(box)
    }

    /** The errors of the job, at the top as GitHub lists its annotations, each with the step that printed it. */
    private fun errorsView(run: ActionsRun, job: ActionsJob, logs: Map<Int, StepLog>): JComponent? {
        val errors = job.steps.flatMap { step -> logs[step.number]?.errors.orEmpty().map { step to it } }
        if (errors.isEmpty()) return null
        return JPanel(VerticalLayout(JBUI.scale(6))).apply {
            isOpaque = false
            add(section(message("checks.errors.title"), message("checks.errors", errors.size), StackColors.CLOSED))
            errors.forEach { (step, error) ->
                val where = ActionLink(message("checks.error.step", job.steps.indexOf(step) + 1, step.name)) { reveal(run, job, step) }.apply {
                    font = JBFont.small()
                    showHelp(Help(message("help.checks.error", step.name)))
                }
                val lines = JPanel(VerticalLayout(JBUI.scale(2))).apply {
                    isOpaque = false
                    add(WrappingText(error))
                    add(JPanel(HorizontalLayout(0)).apply { isOpaque = false; add(where) })
                }
                add(JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                    isOpaque = false
                    add(JBLabel(AllIcons.General.Error).apply { verticalAlignment = SwingConstants.TOP }, BorderLayout.WEST)
                    add(lines, BorderLayout.CENTER)
                })
            }
        }
    }

    /** Under an open step: its lines of the log, or why there are none. */
    private fun stepBody(job: ActionsJob, step: JobStep, key: String): JComponent {
        val body = when {
            !step.ran -> small(message("checks.log.skipped"))
            !job.status.finished -> small(message("checks.log.pending"))
            else -> when (val read = logs[job.id]) {
                null, Read.Reading -> loading(message("checks.log.reading"))
                is Read.Failed -> WrappingText(message("checks.log.failed", read.error), AllIcons.General.Error, JBFont.small())
                is Read.Done -> {
                    val log = read.value[step.number] ?: StepLog.EMPTY
                    if (log.lines.isEmpty()) small(message("checks.log.empty"))
                    else logView(log, key, toEnd = step.status == StepStatus.FAILURE)
                }
            }
        }
        return JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 8, 8, 8)
            add(body, BorderLayout.CENTER)
        }
    }

    /**
     * The lines of a step, numbered as on GitHub, errors in red and groups in bold; selectable, in a
     * box of its own that scrolls both ways: long lines do not widen the window.
     */
    private fun logView(log: StepLog, key: String, toEnd: Boolean): JComponent {
        val font = Font(Font.MONOSPACED, Font.PLAIN, JBFont.small().size)
        val pane = object : JTextPane() {
            // No wrapping: as wide as its longest line, which the box scrolls to.
            override fun getScrollableTracksViewportWidth(): Boolean = parent == null || ui.getPreferredSize(this).width <= parent.width
        }.apply {
            isEditable = false
            this.font = font
            border = JBUI.Borders.empty(0, 6)
        }
        val document = pane.styledDocument
        log.lines.forEachIndexed { index, line ->
            document.insertString(document.length, if (index == 0) line.shown else "\n" + line.shown, styleOf(line.kind, font))
        }
        pane.caretPosition = if (toEnd) document.length else 0
        logPanes[key] = pane
        val numbers = LineNumbers(log.lines.indices.joinToString("\n") { (log.firstNumber + it).toString() }, font, pane.background)
        val scroll = object : JBScrollPane(pane) {
            // No width of its own: as wide as the step lets it, never wider.
            override fun getPreferredSize(): Dimension = Dimension(
                JBUI.scale(LOG_MIN_WIDTH),
                minOf(pane.preferredSize.height + horizontalScrollBar.preferredSize.height + JBUI.scale(4), JBUI.scale(LOG_HEIGHT)),
            )
        }.apply { setRowHeaderView(numbers) }
        // The end first, once laid out, where a failed step says why.
        if (toEnd) onEdt { scroll.verticalScrollBar.let { it.value = it.maximum } }
        if (log.omitted == 0) return scroll
        return JPanel(VerticalLayout(JBUI.scale(3))).apply {
            isOpaque = false
            add(small(message("checks.log.omitted", log.lines.size.toString())))
            add(scroll)
        }
    }

    private fun styleOf(kind: LogKind, font: Font): AttributeSet = SimpleAttributeSet().apply {
        StyleConstants.setFontFamily(this, font.family)
        StyleConstants.setFontSize(this, font.size)
        when (kind) {
            LogKind.ERROR -> {
                StyleConstants.setForeground(this, StackColors.CLOSED)
                StyleConstants.setBackground(this, ColorUtil.withAlpha(StackColors.CLOSED, 0.12))
            }
            LogKind.WARNING -> StyleConstants.setForeground(this, StackColors.WARNING)
            LogKind.NOTICE, LogKind.COMMAND -> StyleConstants.setForeground(this, StackColors.CURRENT)
            LogKind.GROUP -> StyleConstants.setBold(this, true)
            LogKind.TEXT -> Unit
        }
    }

    private fun section(title: String, about: String, color: JBColor): JComponent = JPanel(HorizontalLayout(JBUI.scale(8))).apply {
        isOpaque = false
        border = JBUI.Borders.emptyTop(6)
        add(JBLabel(title).apply { font = JBFont.label().asBold() })
        add(JBLabel(about).apply { font = JBFont.small(); foreground = if (color == StackColors.CLOSED) color else NamedColorUtil.getInactiveTextColor() })
    }

    private fun linkRow(links: List<ActionLink>): JComponent = JPanel(HorizontalLayout(JBUI.scale(LINK_GAP))).apply {
        isOpaque = false
        links.forEach(::add)
    }

    private fun askedNote(asked: Asked): JComponent = when (val outcome = asked.outcome) {
        is RerunOutcome.Refused ->
            WrappingText(message(if (asked.what == Ask.Stop) "checks.stop.failed" else "checks.rerun.failed", outcome.error), AllIcons.General.Error, JBFont.small())
        RerunOutcome.Requested -> WrappingText(
            when (val what = asked.what) {
                Ask.RerunFailed -> message("checks.rerun.requested")
                is Ask.RerunJob -> message("checks.rerun.job.requested", what.name)
                Ask.Stop -> message("checks.stop.requested")
            },
            AllIcons.General.Information, JBFont.small(),
        )
        RerunOutcome.NotRun, null -> loading(
            when (val what = asked.what) {
                Ask.RerunFailed -> message("checks.rerun.asking")
                is Ask.RerunJob -> message("checks.rerun.job.asking", what.name)
                Ask.Stop -> message("checks.stop.asking")
            },
        )
    }

    private fun loading(text: String): JComponent = JBLabel(text, AnimatedIcon.Default(), SwingConstants.LEADING).apply { font = JBFont.small() }

    private fun small(text: String): WrappingText = WrappingText(text, textFont = JBFont.small(), textColor = NamedColorUtil.getInactiveTextColor())

    // ---------------------------------------------------------------- helpers

    private fun selectedCheck(): PrCheck? = checks?.firstOrNull { keyOf(it) == selectedKey }

    /** The job of [check] in its run, once read: by the job in its link, else by its name. */
    private fun jobOf(check: PrCheck): ActionsJob? {
        val run = check.run ?: return null
        val jobs = (runs[run.id] as? Read.Done)?.value ?: return null
        return jobs.firstOrNull { run.job != null && it.id == run.job } ?: jobs.firstOrNull { it.name == check.name }
    }

    private fun iconOf(status: CheckStatus): Icon = when (status) {
        CheckStatus.FAIL -> AllIcons.RunConfigurations.TestFailed
        CheckStatus.CANCELLED -> AllIcons.RunConfigurations.TestTerminated
        CheckStatus.PENDING -> running
        CheckStatus.PASS -> AllIcons.RunConfigurations.TestPassed
        CheckStatus.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
    }

    private fun iconOf(status: StepStatus): Icon = when (status) {
        StepStatus.SUCCESS -> AllIcons.RunConfigurations.TestPassed
        StepStatus.FAILURE -> AllIcons.RunConfigurations.TestFailed
        StepStatus.CANCELLED -> AllIcons.RunConfigurations.TestTerminated
        StepStatus.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
        StepStatus.IN_PROGRESS -> running
        StepStatus.QUEUED -> AllIcons.RunConfigurations.TestNotRan
    }

    private fun appOf(check: PrCheck): String = check.app ?: message("checks.app.unknown")

    private fun key(status: CheckStatus): String = status.name.lowercase()

    private fun keyOf(check: PrCheck): String = check.title + "\u0000" + check.link

    private fun stepKey(job: ActionsJob, step: JobStep): String = "${job.id}:${step.number}"

    private fun texts(component: Component): List<String> = when (component) {
        is LineNumbers, is ActionLink -> emptyList()
        is WrappingText -> listOf(component.text)
        is JTextPane -> listOf(component.text)
        is JLabel -> listOfNotNull(component.text?.takeIf { it.isNotBlank() })
        is Container -> component.components.flatMap(::texts)
        else -> emptyList()
    }

    private fun links(component: Component): List<ActionLink> = when (component) {
        is ActionLink -> listOf(component)
        is Container -> component.components.flatMap(::links)
        else -> emptyList()
    }

    // Only to touch its components, whatever dialog is open, and not after it closed.
    private fun onEdt(block: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({ if (!isDisposed) block() }, ModalityState.any())
    }

    /**
     * One step: a click (or Enter, or Space) opens or closes its log. Its state, name and duration,
     * and a button that copies it with its context.
     */
    private inner class StepRow(
        check: PrCheck,
        private val run: ActionsRun,
        private val job: ActionsJob,
        val step: JobStep,
        val isOpen: Boolean,
        first: Boolean,
    ) : JPanel(BorderLayout(JBUI.scale(6), 0)) {

        val copyLink: ActionLink = ActionLink("") { copyStep(check, run, job, step) }.apply {
            icon = AllIcons.Actions.Copy
            getAccessibleContext().accessibleName = message("checks.step.copy")
            showHelp(Help(message("help.checks.step.copy", step.name), listOf(Help.gh(GhCommands.jobLog(run, job.id)))))
        }

        init {
            border = JBUI.Borders.compound(
                if (first) JBUI.Borders.empty() else JBUI.Borders.customLineTop(JBColor.border()),
                JBUI.Borders.empty(4, 8),
            )
            isOpaque = isOpen
            if (isOpen) background = JBUI.CurrentTheme.List.Hover.background(true)
            isFocusable = true
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            getAccessibleContext().accessibleName = step.name
            val icons = JPanel(HorizontalLayout(JBUI.scale(6))).apply {
                isOpaque = false
                add(JBLabel(if (isOpen) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight))
                add(JBLabel(iconOf(step.status)))
            }
            val name = JBLabel(step.name).apply { if (step.status == StepStatus.FAILURE) font = font.deriveFont(Font.BOLD) }
            val end = JPanel(HorizontalLayout(JBUI.scale(8))).apply {
                isOpaque = false
                step.duration?.let { add(JBLabel(it).apply { font = JBFont.small(); foreground = NamedColorUtil.getInactiveTextColor() }) }
                add(copyLink)
            }
            add(icons, BorderLayout.WEST)
            add(name, BorderLayout.CENTER)
            add(end, BorderLayout.EAST)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) toggle()
                }
            })
            listOf(KeyEvent.VK_ENTER, KeyEvent.VK_SPACE).forEach { code ->
                registerKeyboardAction({ toggle() }, KeyStroke.getKeyStroke(code, 0), WHEN_FOCUSED)
            }
            showHelp(Help(message("help.checks.step", step.name), listOf(Help.gh(GhCommands.jobLog(run, job.id)))))
        }

        fun toggle() = toggleStep(run, job, step)
    }

    /** The checks on the left: each with its state, job (or app) and duration, under a title per state. */
    private inner class CheckRenderer : ListCellRenderer<PrCheck> {
        override fun getListCellRendererComponent(list: JList<out PrCheck>, value: PrCheck, index: Int, selected: Boolean, focused: Boolean): Component {
            val foreground = UIUtil.getListForeground(selected, focused)
            val secondary = if (selected) foreground else NamedColorUtil.getInactiveTextColor()
            val lines = JPanel(VerticalLayout(JBUI.scale(1))).apply {
                isOpaque = false
                add(JBLabel(value.name).apply { this.foreground = foreground })
                val about = if (value.run != null) value.workflow else appOf(value)
                if (about.isNotEmpty()) add(JBLabel(about).apply { font = JBFont.small(); this.foreground = secondary })
            }
            val row = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                isOpaque = true
                background = UIUtil.getListBackground(selected, focused)
                border = JBUI.Borders.empty(4, 10)
                add(JBLabel(iconOf(value.status)), BorderLayout.WEST)
                add(lines, BorderLayout.CENTER)
                value.duration?.let { add(JBLabel(it).apply { font = JBFont.small(); this.foreground = secondary }, BorderLayout.EAST) }
            }
            val first = index == 0 || list.model.getElementAt(index - 1).status != value.status
            if (!first) return row
            val count = (0 until list.model.size).count { list.model.getElementAt(it).status == value.status }
            val title = JBLabel(message("checks.summary.${key(value.status)}", count)).apply {
                font = JBFont.small().asBold()
                this.foreground = NamedColorUtil.getInactiveTextColor()
                border = JBUI.Borders.empty(if (index == 0) 6 else 12, 10, 3, 10)
            }
            return JPanel(BorderLayout()).apply {
                isOpaque = true
                background = UIUtil.getListBackground()
                add(title, BorderLayout.NORTH)
                add(row, BorderLayout.CENTER)
            }
        }
    }

    /** The numbers beside a log, as GitHub numbers the lines of a step. Not part of its text. */
    private class LineNumbers(text: String, font: Font, background: java.awt.Color) : JBTextArea(text) {
        init {
            isEditable = false
            isFocusable = false
            this.font = font
            this.background = background
            foreground = NamedColorUtil.getInactiveTextColor()
            border = JBUI.Borders.empty(0, 6, 0, 2)
        }
    }

    private sealed interface Read<out T> {
        data object Reading : Read<Nothing>
        data class Done<T>(val value: T) : Read<T>
        data class Failed(val error: String) : Read<Nothing>
    }

    /** What can be asked of a run. */
    private sealed interface Ask {
        data object RerunFailed : Ask
        data class RerunJob(val name: String) : Ask
        data object Stop : Ask
    }

    /** [outcome]: null until GitHub answers. */
    private data class Asked(val what: Ask, val outcome: RerunOutcome?)

    /** The right side, as wide as it is: names and notes wrap instead of widening the window. */
    private class Column : JPanel(VerticalLayout(JBUI.scale(8))), Scrollable {
        init {
            border = JBUI.Borders.empty(8, 12)
        }

        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
            if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width
        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }

    companion object {
        /** The windows open in a project, by pull request URL: one per pull request. */
        private val OPEN = Key.create<MutableMap<String, ChecksDialog>>("upstack.checks.open")

        /** The window of [target]'s pull request: the one already open, brought to the front, or a new one. On the EDT. */
        fun show(project: Project, target: PrTarget) {
            val open = project.getUserData(OPEN) ?: HashMap<String, ChecksDialog>().also { project.putUserData(OPEN, it) }
            open[target.url]?.takeUnless { it.isDisposed }?.let {
                it.toFront()
                return
            }
            val dialog = ChecksDialog(project, target)
            open[target.url] = dialog
            Disposer.register(dialog.disposable) { open.remove(target.url, dialog) }
            dialog.show()
        }

        private const val WIDTH = 960
        private const val HEIGHT = 560
        private const val LIST_PROPORTION = 0.3f
        private const val LOG_HEIGHT = 280
        private const val LOG_MIN_WIDTH = 80
        private const val LINK_GAP = 12
        private const val COPIED_MILLIS = 1500
        private const val BEFORE_COPY = "upstack.checks.beforeCopy"
        private const val COPIES = "upstack.checks.copies"
    }
}
