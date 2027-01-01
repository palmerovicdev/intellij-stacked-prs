package com.upstack.ui.pr

import com.intellij.ui.components.JBRadioButton
import com.upstack.UpstackBundle.message
import com.upstack.gh.MergeMethod
import com.upstack.stack.ChecksState
import com.upstack.stack.MergePlans
import com.upstack.stack.MergeSettings
import com.upstack.stack.PrDetails
import com.upstack.stack.ReviewDecision
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.showHelp

/** How to merge, for the dialogs that ask it: the ways the repository lets ([settings] null: GitHub says when merging), or none with a merge queue. */
internal class MergeMethods(private val settings: MergeSettings?, last: MergeMethod?, changed: () -> Unit) {
    val queue: Boolean = settings?.usesMergeQueue == true
    val buttons: Map<MergeMethod, JBRadioButton> = MergeMethod.entries.associateWith { method ->
        JBRadioButton(message("merge.method.${method.name.lowercase()}")).apply { isEnabled = settings == null || method in settings.allowed }
    }

    /** null with a merge queue, which uses its own. */
    val chosen: MergeMethod? get() = if (queue) null else buttons.entries.first { it.value.isSelected }.key

    init {
        buttons.getValue(MergePlans.initialMethod(settings, last)).isSelected = true
        buttons.values.forEach { it.addActionListener { changed() } }
    }

    /** What each one does, with what it runs now, or why it cannot be. */
    fun showHelp(commandsOf: (MergeMethod) -> List<String>) = buttons.forEach { (method, button) ->
        button.showHelp(
            if (button.isEnabled) Help(message("help.merge.method.${method.name.lowercase()}"), commandsOf(method))
            else Help(message("help.merge.method.disallowed", button.text)),
        )
    }
}

/**
 * What GitHub checks when merging and may not let through, among [all] the pull requests that go in, by their number. Empty
 * when nothing is known to stop them.
 */
internal fun mergeWarnings(all: List<Pair<Int, PrDetails?>>, trunk: String): String {
    fun numbers(filter: (PrDetails) -> Boolean): String? =
        all.filter { (_, details) -> details != null && filter(details) }.joinToString(", ") { "#${it.first}" }.ifEmpty { null }
    val parts = listOfNotNull(
        numbers { it.review != null && it.review != ReviewDecision.APPROVED }?.let { message("merge.warning.review", it) },
        numbers { it.checks == ChecksState.FAILURE || it.checks == ChecksState.PENDING }?.let { message("merge.warning.checks", it) },
        numbers { it.hasConflicts }?.let { message("merge.warning.conflicts", it) },
        numbers { it.isBehind }?.let { message("merge.warning.behind", it, trunk) },
    )
    return if (parts.isEmpty()) "" else message("merge.warning", parts.joinToString(" "))
}
