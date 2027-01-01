<div align="center">

<img src="src/main/resources/META-INF/pluginIcon.svg" width="88" alt="Upstack logo">

# Upstack

**Stacked pull requests, in your IDE.**

A JetBrains plugin for GitHub stacked pull requests: the whole stack in a tool window, and
every button runs the same `gh stack` or `gh pr` command you would type. No account, no
server: it uses your own `gh` and its login.

[![IntelliJ IDEA 2026.2+](https://img.shields.io/badge/IntelliJ%20IDEA-2026.2%2B-000?logo=intellijidea)](#install)
[![gh-stack v0.3.0](https://img.shields.io/badge/gh--stack-v0.3.0-8250DF?logo=github)](https://github.com/github/gh-stack)
[![License: MIT](https://img.shields.io/github/license/palmerovicdev/intellij-stacked-prs)](LICENSE)

[Install](#install) · [Feature tour](#feature-tour) · [Commands](#every-button-is-a-command) · [Full manual](docs/manual.md) · [Changelog](CHANGELOG.md)

</div>

![IntelliJ IDEA with refunds.ts open and the Stacks tool window: five layers on main, from refunds/audit-log without a pull request down to refunds/money-type, each with its pull request number, Draft or Ready, size, labels, review and CI, and the current layer marked HEAD](docs/marketplace/01-stacked-prs-in-your-ide.png)

## Why Upstack

Stacked pull requests split a big change into small layers: each one a branch with its own
pull request, on top of the one below. GitHub supports them with the
[`gh stack`](https://github.com/github/gh-stack) extension, but juggling five branches from
the terminal gets old fast: which layer am I on, which ones need a rebase, which pull request
is approved, why did the rebase stop.

- **The whole stack in one place**, with the state of every pull request, refreshed when git
  changes and, while the window is on screen, every 60 seconds (or as often as you set).
- **The terminal, with buttons.** Every action maps to a `gh stack`, `gh pr` or `git`
  command. Dialogs show it before running it, hovering shows it, and the Log tab keeps it
  with its output. Switch to the terminal at any point.
- **Rebase only what changed.** Carry a fix in a lower layer up the stack without fetching or
  touching the trunk.
- **Nothing in between.** It runs your `gh` with its login: no account, no token in the
  plugin, no server of its own.
- **Public APIs only.** The build fails if the Plugin Verifier finds any internal, deprecated
  or experimental API, so an IDE update shouldn't break it.

## Feature tour

### Every layer at a glance

![The Stacks tool window with refunds/refund-dialog marked Wrong base and refunds/partial-refunds-api marked Behind, with changes requested and failing checks; next to it, the tooltip of #484: layer 4 of 5, draft, review required, 2 files changed, its labels, a note that its pull request targets main instead of the layer below, and its link](docs/marketplace/02-every-layer-at-a-glance.png)

- The stack as a graph, from the top layer down to the trunk. Per layer: branch, pull
  request number, draft or ready, title, size (`+120 −30`), labels, review decision and CI.
- What needs attention is marked: the layer you're on (*HEAD*), layers that **need a
  rebase**, a pull request whose base on GitHub isn't the layer below (**Wrong base**), and
  pull requests GitHub can't merge as they are (**Conflicts**, **Behind**).
- Hover a layer for its position in the stack, review, CI, files changed, labels and link.
  On top, a summary: `5 layers on main · 1 draft · 1 not published`.
- Click a layer's **Checks** badge (or right-click it → **Show Checks**) to see every check of
  its pull request as GitHub shows a run: the checks on the left (failed first, with who runs
  them and how long they took) and the selected one on the right. A GitHub Actions check lists
  the steps of its job (`gh run view <run> --json jobs`); click a step to open its own lines of
  the log (`gh run view --job <job> --log`), numbered as on GitHub, errors in red. The failed
  step opens by itself and its errors are listed at the top, each linked to its step.
  **Copy failure** (or the copy button of any step) puts on the clipboard the pull request, the
  check, the step, its errors and its log, ready to paste. **Re-run** runs the failed jobs again
  (`gh run rerun <run> --failed`), **Re-run this job** only one, **Stop the run** cancels the
  ones that have not ended, and **Open on GitHub** opens its page. Only GitHub Actions
  checks can be re-run from here: other apps (Vercel, CircleCI…) re-run their own checks, and
  the window says so instead of offering the button; for them it shows what the app published.
- The data of every pull request in the stack comes in one GraphQL call, and it refreshes
  when git changes: branch, commits or refs. While the **Stack** tab is on screen and the
  IDE has the focus, it also refreshes on its own every 60 seconds (`gh stack view --json` and that GraphQL call), so
  reviews, finished checks and changes made outside the IDE show up without pressing
  **Refresh**; never while a command runs. Set the interval in *Settings → Version Control →
  Upstack → Refresh the stack every*: 0 turns it off, otherwise at least 10 seconds.

![The Checks tab of pull request #483: one check failing, two running and two passing; the failed job with Copy failure, Re-run, Re-run this job and Open on GitHub, its error and the log of the step that failed; next to it, a job that is still running with Stop the run](docs/marketplace/13-fix-a-failed-check.png)

### Every pull request, and its stack

![The Pull Requests tab with the cards of the repository's pull requests, and the layers of stack #485 listed over it: #484, #483, #482, which is the one it was opened from, and #481, with main as the base](docs/marketplace/11-every-pull-request-and-its-stack.png)

- The **Pull Requests** tab lists the pull requests of the repository as cards: state, author,
  branch (the one checked out is marked), review, checks, conflicts, size, labels and how many
  review conversations each has. Search, filter by status, author, label, assignee or review,
  sort by date, and **Load more**. It refreshes on its own at the same interval as the stack.
- A pull request in a stack shows where it is, as on GitHub: **1/4**. Click it to see every
  layer, from the top one down to the base branch, and choose one to check out its branch. The
  stack is read from GitHub, so it doesn't have to be on your machine: a branch you don't have
  yet is fetched.
- Double-click a card, or press Enter, to open the pull request in its own editor tab, laid out like its page on GitHub:
  what it still needs to merge, its checks, conversations and approvals, the description, every
  comment and review, and its reviewers, assignees, labels, projects and milestone. Comment,
  reply, resolve, react, review or close it from there, and edit its description or your comments in
  their place. While you look at it, it asks
  GitHub every 30 seconds whether anything changed, without touching what you are writing. **Details** folds its side column.

![The editor tab of pull request #482, Convert refunds to the currency of the order: Ready to merge, with the Merge pull request button, its three checks passed, one unresolved conversation and one approval, its description, and on the right its activity, reviewers, assignees and labels; next to it, a review conversation on exchange-rates.ts with its code, a reply and the Resolve button](docs/marketplace/12-a-pull-request-without-the-browser.png)

- **Only what changed since your review**: see just those files, against the version you reviewed, also after a rebase.

![The Changes tab of pull request #482: its two files with their state and lines, one of them viewed, and the two-column diff of payment-service.ts with a comment under its line that waits for the review, and the banner that says so](docs/marketplace/15-review-the-changes.png)

![The right-click menu of pull request #482 in the Pull Requests tab, with Merge… chosen and its help: it merges this pull request and every one below it in its stack, with gh stack merge 482; next to it, the Merge #482 dialog with #482 and #481, the issue that closes, the merge methods and the command](docs/marketplace/14-merge-from-the-list.png)

### Issues, without the browser

- The **Issues** tab lists the issues of the repository: open and closed with their counts, the pinned ones first, and views
  such as *Assigned to me*, *Without a pull request* or *Recently updated*. GitHub runs the search, over all of them. Type `#12`
  and press Enter to open that issue or pull request.
- **The search completes itself** as you write, with every filter GitHub has for issues and the values of your repository:
  labels, people, milestones, types, statuses, projects, teams, fields, dates, other issues. Down shows them all, Tab takes one.
  A filter that GitHub does not have is named, instead of an empty list.
- **Filters, order and groups with a click.** What you choose is written in the search, and what you write shows in the filters.
  Save the result as a view with a name, or copy it as a GitHub search.
- Double-click one to open it in its own editor tab: description, comments, everything that happened, the pull requests that
  close it, its parent, its sub-issues and what blocks it. Comment, edit, close or reopen it there.
- **New Issue** starts from the templates of the repository, with its people, labels, type and milestone. What you write is
  kept until GitHub has it.
- **Status, assignees, labels, type, milestone and fields** change beside the page, at once. Close as a duplicate, hide or delete
  a comment, or pin one to the top.
- **Start Work…** turns an issue into a branch: a layer over your stack, a new stack or a loose branch. Its **Work** tab then shows
  its branches and pull requests, and which one closes it.
- **Publish** writes what closes each issue: the whole stack, one layer or nothing. **Merge** says which ones close, and offers to
  close the ones GitHub left open.
- **Parent, sub-issues, blocked by, blocking and related** are tied beside the page, also across repositories. **Stack from Its
  Sub-Issues…** makes a layer for each one, and a check of the description can become an issue.
- **Several at once:** select them and change their status, people, labels, type, milestone or projects, or close them.
- **Issue forms, projects, labels and milestones**, and attaching files, seeing old versions, locking, transferring or deleting.
- **News of your issues**: answers, mentions, assignments and what no longer blocks one, while you use the IDE.
- **Tick the checks where you read them**, in issues and pull requests. The text is read again right before and only that check
  changes, so nobody's edit is lost.
- `#12`, `GH-12`, `owner/repo#12` and GitHub addresses open in the IDE. Hover them for their title and state.

![The Issues tab with seven open issues, their status, labels and sub-issues; next to it, the editor tab of issue #470, Refunds in any currency: in progress, with a list of checks, two of them ticked, and on the right its assignees, labels, sub-issues and the issue it blocks](docs/marketplace/16-issues-without-the-browser.png)

![The Issues tab grouped by status, with the labels of the repository offered under the search while label: is being written; next to it, the menu of views with the ready-made ones, one saved by the user, Save This View and Copy as GitHub Search](docs/marketplace/17-find-any-issue.png)

![The page of issue #470 with its status, assignees, labels and type, each with the button that changes it; next to it, the New Issue window with a title, a text with two checks, its assignee, label and type, and the gh issue create command](docs/marketplace/18-write-and-organize.png)

![The Work tab of issue #470 with its two pull requests, which are layers of one stack, and which one closes it when it is merged; next to it, the Start Work window with a new layer, the proposed name of its branch, and the gh stack add command](docs/marketplace/19-from-issue-to-stack.png)

![The page of issue #470 with its sub-issues and the issue it blocks; next to it, the window that makes a stack from its sub-issues, with a layer for each one, its branch and the buttons that move it](docs/marketplace/20-relate-issues.png)

![The Issues tab with three issues selected and a bar over the list that says 3 selected, Change, Select All and Select None; next to it, the window of the labels of the repository, each with its color and how many issues and pull requests use it](docs/marketplace/21-several-at-once.png)

### Start a stack, add layers

![The New Stack dialog based on main with three layers, search/fuzzy-matching, search/typo-tolerance and search/results-page, drawn as a graph above the gh stack init command it will run; below it, Add Layer creating refunds/refund-emails on top of refunds/audit-log and committing all current changes, with its gh stack top && gh stack add command](docs/marketplace/03-start-a-stack.png)

- **New Stack…**: type the layer names and see the resulting stack as a graph before
  anything runs. Each name is suggested as you type, like in Add Layer: every branch of the
  project, local and remote (one only on the remote gets a local branch tracking it first).
  The base can be **any branch**, local or only on the remote, even a layer of another stack.
- **Add Layer…** on top, optionally committing your current changes in the new layer: all
  changes, tracked files only, or just what's staged. If you're not on the top layer, it
  checks it out first. As you type, it suggests every branch of the project, local and remote,
  matched by any word of its name (`feat/pay` finds `feat/business-configuration-pay-runs`),
  and says which ones it can take: pick one and it joins the stack as it is (one only on the
  remote gets a local branch tracking it first), or type any other name.
- Every dialog shows the exact `$ gh stack …` line it will run, live as you type.

### Publish the stack your way

![The Publish Stack dialog: two new pull requests with an editable title and description, refunds/audit-log left as a draft and refunds/refund-dialog checked ready for review, the issues they close, and the gh stack submit, gh pr edit and gh pr ready commands it will run](docs/marketplace/04-publish-your-way.png)

- **Publish Stack…**: layer by layer, choose which pull requests end up **ready for review**
  and which stay **drafts**, and give the new ones a title (proposed from the branch name)
  and a description (from their commits).
- Or in one click: **as drafts** (`gh stack submit --auto`) or **ready for review**
  (`--open`, after showing which pull requests will change, because `--open` also marks
  existing drafts ready).
- **Publish a single layer** from its own menu, any layer without a pull request: the layers
  below it go as drafts (they are its base) and the ones above stay unpublished.
- From each layer: **Mark Ready / Convert to Draft**, **Edit Title and Description…**, **Labels…** and a
  **final-layer label** (`stack-final` by default, one per stack). Its name, color and
  description are set in *Settings → Version Control → Upstack*.
- **Pull request templates and a Markdown file per layer.** Keep templates (title and
  description, with `{branch}` and `{commits}`) in *Settings → Version Control → Upstack*. When you
  publish a layer, or edit a pull request's title and description, write them in the dialog or in
  `.upstack/<branch>.md` at the repository root (`# Title` on the first line, the description
  below), starting empty or from a template; what the file says when you accept is what goes to GitHub.

### Rebase only what changed

![The Stacks window with a blue banner, Not based on the layer below: refunds/partial-refunds-api, offering Rebase Upstack from refunds/partial-refunds-api, that layer marked Needs rebase, and the toolbar's rebase menu: Rebase Upstack, Rebase Whole Stack onto main, Rebase Downstack and Rebase Layers onto Each Other](docs/marketplace/05-rebase-only-what-changed.png)

- Fix something in a lower layer and **Rebase Upstack**
  (`gh stack rebase --upstack --no-trunk`) carries it to the layers above **without fetching
  or rebasing onto the trunk**, so the only conflicts are the ones your change causes.
- It's offered right after you commit in the IDE on a layer that isn't the top (or it runs
  every time, if you choose so in the settings), from the *needs rebase* banner and from each
  layer's menu.
- The banner tells a layer behind the one below (rebase upstack) from a bottom layer behind
  the trunk (rebase the whole stack). The toolbar has the rest: whole stack, downstack and
  layers onto each other.
- After a rebase, a banner offers **Push Stack** (`gh stack push`) until the branches are
  pushed, from the IDE or from the terminal.
- The first rebase in a repository asks whether to turn on **`git rerere`**, as `gh stack`
  does in the terminal, and stores the answer in the same git config keys.

### Conflicts, guided

![A yellow banner saying gh stack rebase stopped on conflicts in refunds/refund-dialog, layer 4 of 5, because git could not apply commit 087c677, with 1 file still in conflict and the Resolve Conflicts and Abort Rebase links; next to it, the IDE's Conflicts dialog with orders-page.ts](docs/marketplace/06-conflicts-guided.png)

- When a rebase stops, **the IDE's conflicts dialog opens on its own**.
- The banner says which layer and which commit stopped, and how many files are still in
  conflict.
- When none is left, it turns blue and the next step is **Continue**
  (`gh stack rebase --continue`), one click.
- **Abort** asks first, because it also undoes the layers that were already rebased. The
  stack stays on screen during the rebase.

### Review a layer like its pull request

![Show Layer Changes in an editor tab: what refunds/currency-conversion adds over refunds/money-type, two files, and the diff of payment-service.ts with the lines that layer adds](docs/marketplace/07-review-a-layer-like-its-pr.png)

- **Show Layer Changes** shows what a layer adds on top of the one below:
  the same changes its pull request shows. If the layer below moved on, it compares from
  their common commit, so new work below doesn't look as if the layer removed it.
- **The page of a pull request has tabs**, as on GitHub: **Overview**, **Changes**, **Checks** and
  **Threads**, each with its count. A tab reads nothing until it is opened. A layer of the
  stack opens the same page. The big button of **Overview** is the next step to merge it, and when there is none it says why.
- **Show Pull Request Changes** shows the changes: the files on top, with their state, their lines
  and a filter, and the diff of the selected one, in one or two columns, whole or only what changes.
  **Viewed** marks a file on GitHub, with the same marks as the browser, and goes to the next one.
  Conversations are under their lines; click one to answer or resolve it there, and **Next
  conversation** goes through the unresolved ones. **Comment…**, or the **+** in the gutter, comments on a
  line or on the selected ones, and can suggest a change. GitHub takes comments only on the lines that
  change and the three around them.
- **Add to Review** keeps a comment under its line until **Submit Review…** sends them all together, in a
  window that lets you go on reading. Until
  then only you see it. If new commits move its lines it follows them, and if they are gone it says so.
- **Right-click a card** in the Pull Requests tab to open it, review its changes and checks,
  **Merge…**, **Submit Review…**, check out its branch or its whole stack, edit title, labels,
  reviewers and assignees, copy its link or branch, or close it. A pull request in a stack merges
  with every one below it (`gh stack merge`). Merging and closing always confirm first.
- **Show Review Threads** lists the review conversations of a pull request one by one,
  grouped by file, the unresolved ones first (filters for resolved, all, outdated and any text).
  The selected one shows its file and lines, the code it is on with the commented lines marked,
  and every comment as GitHub shows it (Markdown: bold, `code`, lists, quotes, links; an image is
  a small chip with its name, nothing is loaded from the web), the replies under the first one;
  a suggested change shows as a diff. **Resolve conversation** / **Unresolve conversation** marks
  it on GitHub, as its own button does; it stays in the list until the filters change. **Copy** takes one comment, the
  conversation, every conversation of its file, or the checked ones (the unresolved ones when it
  opens), as Markdown with the pull request, `path:lines`, the code and the comments, ready to
  paste into an assistant. From a layer with a pull request and from the Pull Requests tab
  (right-click, the button in its details, or the comment icon on its card, which shows how
  many conversations it has, as the IDE's own list does). You can also reply there.
- **Change Pull Request Base** points a *Wrong base* pull request back to the layer below
  (`gh pr edit <url> --base <branch>`).

### Merge or close the stack

![The Merge Stack dialog merging up to #482: refunds/money-type and refunds/currency-conversion merge and the layers above stay, a note that #484 is a draft and another with the issue that closes, the squash, merge commit and rebase methods and the gh stack merge 482 --yes --squash command; next to it, Close Stack with checkboxes to unstack it on GitHub, close its four pull requests with a comment and delete its remote and local branches, and the commands in order](docs/marketplace/08-merge-or-close-the-stack.png)

- **Merge Stack…** and, from a layer, **Merge Up to Here…** use GitHub's atomic stack merge
  (`gh stack merge`): that pull request and every one below it are merged together, **or
  none is**.
- The dialog shows which layers go in, with their review and CI, and only the merge methods
  the repository allows, remembering the last one. With a **merge queue**, they join the
  queue.
- **Optional, off by default:** turn on *Before Merge Stack, add the label to the last pull
  request being merged if it does not have it* in the settings, and the merge first creates or
  updates the final-layer label, adds it to the top pull request being merged and removes it
  from any other layer that has it. The dialog shows those commands too; if one fails, nothing
  is merged.
- Before running it, it checks that the number isn't also a *stack* number, so it never
  merges the wrong thing. Afterwards, **Sync and Prune** (`gh stack sync --prune`) deletes
  the merged branches.
- **Close Stack…**: unstack it, close its open pull requests with an optional comment, and
  delete its remote and local branches, one checkbox each, in an order that never leaves a
  stack without branches. Local branches that differ from the remote are flagged and kept by
  default. A stack in the list of stacks has it too, in its right-click menu: it first checks
  out a layer only that stack has, so two stacks on the same base can be closed one by one.

### Every option says what it runs

![A layer's right-click menu with Check Out Branch, Open Pull Request, Show Layer Changes, Show Pull Request Changes, Show Review Threads, Open on GitHub, Show Checks, Copy Pull Request Link and Rebase Upstack from Here, whose tooltip explains what it does and shows git checkout refunds/currency-conversion and gh stack rebase --upstack --no-trunk](docs/marketplace/09-every-option-explains-itself.png)

- **Hover anything** (toolbar buttons, menu items, banner buttons, dialog options) to see
  what it does **and the exact commands**, with your real branch and pull request.
- A layer's right-click menu holds only that layer's actions. Whole-stack actions say
  *Stack* and live in the toolbar and in the right-click outside the rows.
- The **Log** tab keeps every command it ran and its output.

### Set up in a minute

![Upstack's settings with the Check results: GitHub CLI 2.108.0 at /opt/homebrew/bin/gh, signed in to github.com, gh-stack 0.3.0, the origin remote and stacked pull requests available in acme/storefront; next to it, the Log In to github.com dialog with the one-time code 7D4E-91AC and Copy Code and Open GitHub](docs/marketplace/10-set-up-in-a-minute.png)

- **Check** (*Settings → Version Control → Upstack*) shows which `gh` is used and where, the
  account on each host, the `gh-stack` version, the repository's remotes and whether GitHub
  supports stacked pull requests there. Whatever is missing has its fix next to it:
  **Install**, **Upgrade gh-stack** or **Log In…**.
- **Log In without a terminal**: `gh auth login --web` gets a one-time code, and a dialog
  shows it, copies it and opens GitHub. The token stays with `gh`; Upstack never sees it.
- If `gh-stack` isn't v0.3.0, v0.2.1 or v0.1.1, the versions the plugin recognizes, it
  says so once. It blocks nothing.

### And also

- **When a branch goes missing**: a layer whose branch was deleted is marked *Branch
  deleted* (or *Only on origin*). **Restore Branch** brings it back from the remote or from
  its last known commit; **Remove From Stack…** takes it out.
- **Stacks whose branches are all gone**: **Forget Stack** stops tracking one without
  touching anything else, and **Recreate on Another Base…** starts the same layers again.
  Select several in the list (Shift or Cmd/Ctrl-click) to forget them all in one go.
- **Delete Layer…** for the top layer without a pull request, and **Rename Branch…** for
  layers without one, here and on GitHub. Layers with a pull request can't be renamed:
  GitHub closes the pull request of a renamed branch.
- **Back to Stacks**, the arrow in the toolbar, lists every local stack without changing
  branch; double-click yours to see its layers again. On the trunk, that list is what you see
  first, even with a single stack.
- **A branch in several stacks** (a layer of one and the base of another, or the base of
  several): it says so and lists them all. Right-click one and **Close Stack…** to close just
  that one.
- **Several remotes**: it asks once which one to use and remembers it per project.
- **The Pull Requests tool window** gets a **Stack** menu in its list and details: ready /
  draft, labels, final-layer label and **Check Out Stack Locally**
  (`gh stack checkout <url>`).

## Install

- **Marketplace:** *Settings → Plugins → Marketplace*, search for **Upstack**.
- **From disk:** download the zip from
  [Releases](https://github.com/palmerovicdev/intellij-stacked-prs/releases) (or
  [build it](#building-from-source)), then *Settings → Plugins → ⚙ → Install Plugin from
  Disk…*

It needs:

- **IntelliJ IDEA 2026.2 or newer**, with the bundled Git plugin. The GitHub plugin is
  optional: only the *Pull Requests* menus use it.
- The [GitHub CLI](https://cli.github.com), signed in (`gh auth login`, or *Log In…* from
  the plugin).
- The `gh-stack` extension, v0.3.0, v0.2.1 or v0.1.1 (`gh extension install github/gh-stack`). The plugin
  offers to install it if it's missing, and warns about any other version.
- A GitHub repository with stacked pull requests. *Check* tells you if it doesn't have them.

## Quick start

1. *Settings → Version Control → Upstack → Check*, and fix whatever it marks.
2. Open the **Stacks** tool window, on the right, and click **New Stack…**: name the layers,
   bottom to top.
3. Commit on each layer from the IDE as usual. **Add Layer…** puts a new one on top.
4. **Publish Stack…** pushes every layer and creates the pull requests, ready or draft.
5. Changed a lower layer? Accept **Rebase Upstack** after the commit, then **Push Stack**.
6. When it's approved, **Merge Stack…**, then **Sync and Prune**.

## Every button is a command

| Action | Command |
|---|---|
| New Stack… | `gh stack init [--base branch] layers…` |
| Add Layer… | `gh stack add branch` (`gh stack top` first if you're not on top; to commit, `-A` or `-u` and `-m`; a branch only on the remote, `git branch --track branch origin/branch` first) |
| Publish Stack… | `gh stack submit --auto`, then `gh pr edit <branch> --title … --body …` for each new pull request and `gh pr ready` (or `--undo`) for each change |
| Publish as drafts / ready | `gh stack submit --auto` / `gh stack submit --auto --open` |
| Publish a layer as Draft… / Ready… | `gh stack submit --auto`, `gh pr edit <branch> --title … --body …` and, if ready, `gh pr ready <branch>`; with unpublished layers above, `gh stack unstack --local` and `gh stack init` up to that layer before, and with every layer after |
| Mark Ready / Convert to Draft | `gh pr ready <url>` / `gh pr ready <url> --undo` |
| Change Pull Request Base | `gh pr edit <url> --base <layer below>` |
| Show Layer Changes | read with git: same as `git diff <layer below>...<layer>` |
| Show Pull Request Changes | `gh pr view` for revisions, `gh api` for the merge base and changed files, and GraphQL reads for review conversations, viewed marks and exact Git blobs (read only) |
| Viewed, in the changes | `gh api graphql --hostname <host> -f id=PR_ID -f path=FILE -f query=…markFileAsViewed…` (or `unmarkFileAsViewed`) |
| Comment… on lines | `gh api --method POST repos/OWNER/REPO/pulls/<pr>/comments -f commit_id=… -f path=… -F line=… -f side=RIGHT -f body=…` (with `start_line` and `start_side` for several lines) |
| Open Pull Request (Pull Requests tab) | the reads of the page of a pull request (read only) |
| Merge… (Pull Requests tab) | `gh pr merge <url> --squash \| --merge \| --rebase [--auto]`; in a stack, `gh stack merge <pr> --yes …`, after checking no stack has that number |
| Submit Review… | `gh pr review <url> --approve \| --request-changes \| --comment --body …`; with comments that wait, `gh api graphql --hostname <host> -f id=PR_ID -f path0=… -f text0=… -f query=…addPullRequestReview…` |
| Reply, in a conversation | `gh api graphql --hostname <host> -f id=<thread> -f body=… -f query=…addPullRequestReviewThreadReply…` |
| Reviewers… / Assignees… | `gh pr edit <url> --add-reviewer … --remove-reviewer …` (or `--add-assignee`, `--remove-assignee`) |
| Close Pull Request… | `gh pr close <url>` (with `--comment …` if you write one) |
| Pull Requests tab | `gh api graphql -f owner=OWNER -f name=REPO -f query=…pullRequests…` (read only) |
| Layers of a pull request's stack (**1/4**) | `gh api graphql --hostname <host> -f owner=OWNER -f name=REPO -F number=<pr> -f query=…stack…` (read only) |
| Check out one of those layers | `git checkout <branch>`, or `gh pr checkout <url>` if the branch isn't local |
| Show Review Threads | `gh api graphql --hostname <host> --paginate --slurp -f owner=OWNER -f name=REPO -F number=<pr> -f query=…reviewThreads…` (read only) |
| Resolve / Unresolve conversation | `gh api graphql --hostname <host> -f threadId=<thread> -f query=…resolveReviewThread…` (or `unresolveReviewThread`) |
| Labels…, final layer | `gh pr edit <url> --add-label … --remove-label …` |
| Edit Title and Description… | `gh pr view <url> --json body` (read only), then `gh pr edit <url> --title …` (with `--body …` if the description changed) |
| Show Checks (or the Checks badge) | `gh pr checks <pr> --repo OWNER/REPO --json name,state,bucket,link,workflow,description,startedAt,completedAt` (read only) |
| Steps of a check | `gh run view <run> --repo OWNER/REPO --json jobs` (read only; GitHub Actions) |
| Log of a step, Copy failure, copy a step | `gh run view --job <job> --repo OWNER/REPO --log` (read only; GitHub Actions) |
| Re-run | `gh run rerun <run> --failed --repo OWNER/REPO` (GitHub Actions only) |
| Re-run this job | `gh run rerun --job <job> --repo OWNER/REPO` |
| Stop the run | `gh run cancel <run> --repo OWNER/REPO` |
| Sync / Rebase | `gh stack sync` / `gh stack rebase` (`--continue`, `--abort`) |
| Rebase Upstack | `gh stack rebase --upstack --no-trunk` |
| Other rebases | `gh stack rebase --downstack` and `gh stack rebase --no-trunk` |
| Push Stack | `gh stack push` |
| Merge Stack… | `gh stack merge <pr> --yes --squash` (or `--merge`, `--rebase`; no method with a merge queue) |
| Final-layer label before merging (if turned on and the top pull request lacks it) | `gh label create <label> --repo OWNER/REPO --color <hex> --description <text> --force`, `gh pr edit <url> --add-label <label>` and `gh pr edit <url> --remove-label <label>` on any other layer that has it, before `gh stack merge` |
| Sync and Prune | `gh stack sync --prune` |
| Close Stack… | `gh stack unstack`, then `gh pr close <url>`, `git push origin --delete …` and `git branch -D …` |
| Close Stack… on a stack in the list | `git checkout <a layer only that stack has>`, then the same as Close Stack… |
| Restore Branch | `git branch <branch> <last commit>` or `git branch --track <branch> origin/<branch>` |
| Check | `gh --version`, `gh auth status --json hosts`, `gh stack --version` and `gh api repos/OWNER/REPO/stacks?per_page=1` (read only) |
| Log In… | `gh auth login --web --hostname <host>` |
| Upgrade gh-stack | `gh extension upgrade gh-stack` |

The full table, with *Delete Layer…* and *Rename Branch…*, is in the
[manual](docs/manual.md#qué-hace).

## Where your settings live

| Where | What | In version control |
|---|---|---|
| `upstack.xml`, in the IDE settings | The path to `gh`, the final-layer label (name, color, description, and whether Merge Stack adds it first), what to do after a commit on a lower layer, how often the window refreshes, the pull request templates and whether the text of a pull request is edited in the dialog or in its Markdown file | No |
| The project's `workspace.xml` | The repository and remote to use, and the last merge method | No |
| The repository's git config | Your `git rerere` answer, in the same keys `gh stack` uses | No |
| `upstack/avatars`, in the IDE system folder | The profile pictures of GitHub users, for a week | No |
| `upstack/answers`, in the same folder | The first page of the last pull request list of each repository, for a month, to show it while GitHub is read | No |

The stacks themselves are `gh stack`'s: Upstack reads them with `gh stack view --json` and
stores nothing else about them.

## Building from source

```bash
./gradlew test                  # unit and flow tests, with a fake gh and no network
./gradlew verifyPlugin          # the strict Plugin Verifier against the local IDE
./gradlew runIde -PrunIdeProject=/path/to/a/repo   # a sandbox IDE with that project
./gradlew buildPlugin           # -> build/distributions/upstack-<version>.zip
```

It compiles against the IDE that `localIdePath` in `gradle.properties` points to, so nothing
is downloaded; an empty `-PlocalIdePath=` downloads IntelliJ IDEA 2026.2.2, as CI does.
Requirements, the source layout, what has been verified and the release process are in
[`docs/development.md`](docs/development.md).

**Releasing:** bump `pluginVersion`, `changeNotes` and `CHANGELOG.md` in a pull request, add
the **`release`** label and merge it. The `vX.Y.Z` tag, the GitHub release with the zip and,
when the signing secrets are set, the Marketplace upload follow on their own.

## Documentation

The detailed docs are written in Spanish.

- [Manual](docs/manual.md): every feature and command in detail, and why it works the way it
  does
- [Development](docs/development.md): building, testing, what has been verified and releasing
- [Roadmap](docs/roadmap.md)
- [Marketplace and Reddit](docs/marketplace/README.md): the slides above and how to remake
  them
- [Changelog](CHANGELOG.md)

Bug reports and ideas are welcome in
[Issues](https://github.com/palmerovicdev/intellij-stacked-prs/issues).

## License

[MIT](LICENSE) © Victor Palmero
