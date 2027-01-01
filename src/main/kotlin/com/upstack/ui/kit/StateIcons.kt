package com.upstack.ui.kit

import com.upstack.stack.IssueCategory
import com.upstack.stack.IssueState
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PullRequestState
import java.awt.Color
import javax.swing.Icon

internal val IssueState.color: Color get() = when (category) {
    IssueCategory.STARTED -> StackColors.QUEUED
    IssueCategory.COMPLETED -> StackColors.MERGED
    IssueCategory.NOT_PLANNED, IssueCategory.DUPLICATE, IssueCategory.BACKLOG -> StackColors.DRAFT
    IssueCategory.PLANNED, IssueCategory.OTHER -> StackColors.READY
}
internal val IssueState.icon: DotsIcon get() = DotsIcon(color)

/** The state of a pull request, in its colour. */
internal val OpenPullRequest.icon: Icon get() = DotsIcon(when (state) {
    PullRequestState.MERGED -> StackColors.MERGED
    PullRequestState.CLOSED -> StackColors.CLOSED
    PullRequestState.OPEN -> if (draft) StackColors.DRAFT else StackColors.READY
})
