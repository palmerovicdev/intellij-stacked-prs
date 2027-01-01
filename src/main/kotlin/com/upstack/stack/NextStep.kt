package com.upstack.stack

/** What brings a pull request closer to its merge: the one button of its page. */
enum class NextStep {
    MERGE, MARK_READY, SEE_CHECKS, SEE_THREADS, ASK_REVIEW, REVIEW, UPDATE_BRANCH, CHECK_OUT;

    companion object {
        /** null: nothing to do from here; the merge stays there, off and with its reason. */
        fun of(status: MergeStatus, pr: PullRequestOverview, threads: List<ReviewThread>?): NextStep? = when (status) {
            MergeStatus.READY, MergeStatus.UNKNOWN -> MERGE
            MergeStatus.DRAFT -> MARK_READY.takeIf { pr.canEdit }
            MergeStatus.CHECKS_FAILED, MergeStatus.CHECKS_RUNNING -> SEE_CHECKS
            MergeStatus.UNRESOLVED -> SEE_THREADS
            MergeStatus.CHANGES_REQUESTED -> if (threads.orEmpty().any { !it.resolved }) SEE_THREADS else ASK_REVIEW.takeIf { pr.canEdit }
            // Nobody approves their own.
            MergeStatus.APPROVAL_REQUIRED -> if (pr.viewer != null && pr.viewer != pr.author) REVIEW else ASK_REVIEW.takeIf { pr.canEdit }
            // The branch of a layer is not updated alone: those above it would be left behind. That is a rebase of the stack.
            MergeStatus.BEHIND -> UPDATE_BRANCH.takeIf { pr.canEdit && pr.stack == null }
            MergeStatus.CONFLICTS -> CHECK_OUT
            MergeStatus.BLOCKED, MergeStatus.MERGED, MergeStatus.CLOSED -> null
        }
    }
}
