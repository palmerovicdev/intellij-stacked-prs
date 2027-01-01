package com.upstack.ui.kit

import com.intellij.icons.AllIcons
import com.intellij.ui.AnimatedIcon
import com.upstack.stack.CheckStatus
import com.upstack.stack.StepStatus
import javax.swing.Icon

/** How a check is, with the icons the IDE has for tests, and the same ones wherever it is shown. */
internal object CheckIcons {
    private val running = AnimatedIcon.Default()

    fun of(status: CheckStatus): Icon = when (status) {
        CheckStatus.FAIL -> AllIcons.RunConfigurations.TestFailed
        CheckStatus.CANCELLED -> AllIcons.RunConfigurations.TestTerminated
        CheckStatus.PENDING -> running
        CheckStatus.PASS -> AllIcons.RunConfigurations.TestPassed
        CheckStatus.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
    }

    fun of(status: StepStatus): Icon = when (status) {
        StepStatus.SUCCESS -> AllIcons.RunConfigurations.TestPassed
        StepStatus.FAILURE -> AllIcons.RunConfigurations.TestFailed
        StepStatus.CANCELLED -> AllIcons.RunConfigurations.TestTerminated
        StepStatus.SKIPPED -> AllIcons.RunConfigurations.TestSkipped
        StepStatus.IN_PROGRESS -> running
        StepStatus.QUEUED -> AllIcons.RunConfigurations.TestNotRan
    }
}
