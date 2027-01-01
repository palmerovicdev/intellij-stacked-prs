Hey r/Jetbrains 👋

I've been building a plugin called **Upstack**, and it's finally at a point where I'd love other people to try it and tell me what's wrong with it.

It's for **stacked pull requests**: instead of one huge PR, you split the work into small layers, each one a branch with its own PR on top of the one below. GitHub now has this built in with the [`gh stack`](https://github.com/github/gh-stack) extension, but juggling five branches from the terminal gets old fast: which layer am I on, which ones need a rebase, which PR is approved, why did the rebase stop…

So Upstack is a tool window that shows the whole stack and lets you work on it from the IDE. It's a visual front end for `gh stack` and `gh pr`: **every button runs the same command you would type**, and the tooltip tells you which one. You can switch between the IDE and the terminal at any point. No account, no server, no tokens: it uses your own `gh` and its login.

Here's everything it does. It's a long list, sorry 😅

[📷 01-stacked-prs-in-your-ide.png]

## The stack at a glance

- **The stack as a graph**, from the top layer down to the trunk. Per layer: branch, PR number, draft or ready, title, size (`+120 −30`), labels, review decision and CI.
- **What needs attention is marked**: the layer you're on (*HEAD*), layers that **need a rebase**, a PR whose base on GitHub isn't the layer below (**Wrong base**), and PRs GitHub can't merge as they are (**Conflicts**, **Behind**).
- **Hover a layer** for the whole story: its position in the stack, review, CI, files changed, labels and the PR link.
- One-line summary on top: `5 layers on main · 1 draft · 1 not published`.
- All the PR data comes in **one GraphQL call** for the whole stack, and it refreshes when git changes (branch, commits, refs) and every 60 seconds while it's on screen (you choose how often, or turn it off).

[📷 02-every-layer-at-a-glance.png]

## Every pull request, and its stack

- A **Pull Requests** tab with every PR of the repo as a card: review, CI, conflicts, size, labels and review conversations. Search, filters and sorting included.
- A PR that's in a stack shows **1/4**, like on GitHub. Click it to see all the layers and check out any of them, **even if you don't have that stack locally**. Great for reviewing someone else's.
- Double-click a PR and you get **its GitHub page in an editor tab**: what it still needs to merge, checks, description, every comment and review conversation, reviewers, labels… Comment, reply, resolve, approve, merge or close it right there. It refreshes every 30 seconds and never touches what you're typing.
- **Show Review Threads**: the conversations one by one, with their code, to resolve them or copy them as Markdown into your assistant.
- **Checks**: click the badge to see each step of a GitHub Actions job with its log, copy the failure, re-run everything that failed or **just that job**, or stop the run.
- **Right-click a PR** to review, edit, check out or **merge** it. In a stack, the window shows which ones go in with it.

[📷 11-every-pull-request-and-its-stack.png]

[📷 12-a-pull-request-without-the-browser.png]

[📷 14-merge-from-the-list.png]

[📷 13-fix-a-failed-check.png]

## Issues too

- An **Issues** tab with the search GitHub runs, and each issue in its own editor tab: comments, sub-issues, what blocks it and the PRs that close it.
- **Tick the checkboxes** right there. Only that box changes, even if someone edited the text meanwhile.
- `#12` anywhere in a description or a comment opens it in the IDE.

[📷 16-issues-without-the-browser.png]

- **The search completes itself** with every filter GitHub has and the values of your repo. Or click them: author, label, status, dates, what's blocked…
- **Save a search as a view**, and group by status, assignee, milestone or parent issue.

[📷 17-find-any-issue.png]

- **New Issue** with your templates, labels, people, type and milestone. The window doesn't block the code and keeps your text until GitHub has it.
- **Status, assignees, labels, type, milestone**: change them beside the page. Close as a duplicate, hide, delete or pin comments.

[📷 18-write-and-organize.png]

- **Start Work…** on an issue makes its branch: a layer, a new stack or a loose one. Its page shows the layers that are for it and which one closes it.
- **Publish** writes what closes each issue, even in pull requests that were already there. **Merge** tells you which ones will close.

[📷 19-from-issue-to-stack.png]

- **Relations**: parent, sub-issues, blocked by, blocking and related, without leaving the page. **Stack from Its Sub-Issues…** turns a big issue into a stack, one layer each.

[📷 20-relate-issues.png]

**Several issues at once**, issue forms, projects, and the labels and milestones of the repository.

[📷 21-several-at-once.png]

## Starting a stack

- **New Stack…**: type the layer names and see the resulting stack as a graph before anything runs. The base can be **any branch**, local or remote only, even a layer of another stack.
- **Add Layer…** on top, optionally committing your current changes in the new layer (all changes, tracked files only, or just what's staged).
- Every dialog shows the exact `$ gh stack …` line it's going to run, live, as you type.

[📷 03-start-a-stack.png]

## Publishing

- **Publish Stack…**: layer by layer, choose which PRs end up **ready for review** and which stay **drafts**, and give the new ones a title and a description.
- Or in one click: **as drafts** (`gh stack submit --auto`) or **ready for review** (`--open`, after showing you which PRs will change, because `--open` also flips existing drafts).
- **Publish a single layer** from its own menu.
- **PR templates**, and if you prefer writing in the editor, a Markdown file per layer.
- From each layer: **Mark Ready / Convert to Draft**, **Edit Title and Description…**, **Labels…** (with the repo's labels and colours), and a **final-layer label** (`stack-final` by default, configurable, only one per stack).

[📷 04-publish-your-way.png]

## Rebasing only what changed

This is the part I use the most.

- You fix something in a lower layer. **Rebase Upstack** (`gh stack rebase --upstack --no-trunk`) carries it to the layers above **without fetching or rebasing onto main**, so the only conflicts are the ones your change causes, not everything that landed on main this week.
- It's offered **right after you commit in the IDE** on a layer that isn't the top (or it just does it every time, your choice), from the *needs rebase* banner, and from each layer's menu.
- The banner knows the difference between "a layer is behind the one below" (rebase upstack) and "the bottom layer is behind main" (rebase the whole stack).
- The toolbar has the other rebases too: whole stack, downstack, and layers onto each other.
- After a rebase, a banner offers **Push Stack** (`gh stack push`) until the branches are pushed, from the IDE or from the terminal.
- The first rebase asks whether to turn on **`git rerere`**, like `gh stack` does in the terminal, and stores the answer in the same git config keys.

[📷 05-rebase-only-what-changed.png]

## Conflicts, guided

- When a rebase stops, **the IDE's merge dialog opens on its own** with the conflicted files.
- The stack says **which layer and which commit** stopped (`refunds/refund-dialog, layer 4 of 5`, plus the commit subject) and how many files are still in conflict.
- When there are none left, the banner turns blue and the next step is **Continue**, one click.
- **Abort** asks first, because it also undoes the layers that were already rebased.
- The stack stays on screen during the rebase (with a detached HEAD, `gh stack view` alone doesn't know where it is).

[📷 06-conflicts-guided.png]

## Reviewing a layer

- **Show Layer Changes** opens the IDE diff with what a layer adds on top of the one below: the same changes its PR shows. If the layer below moved on, it compares from their common commit, so new stuff below doesn't show up as if the layer removed it.
- **Change Pull Request Base** puts a *Wrong base* PR back on top of the layer below (`gh pr edit <url> --base <branch>`).

[📷 07-review-a-layer-like-its-pr.png]

## Merging and closing

- **Merge Stack…** / **Merge Up to Here…** use GitHub's atomic stack merge (`gh stack merge`): the chosen PR and every one below it get merged together, **or none**.
- The dialog shows which layers go in, with their review and CI, and only the merge methods your repo allows (it remembers the last one). With a **merge queue**, they join the queue.
- It warns about what GitHub will check and `gh stack` doesn't look at: unapproved PRs, failing or running CI, conflicts. Drafts and layers without a PR can't be merged, and the dialog says why.
- A safety check I'm quite happy with: `gh stack merge 12` first tries `12` as a *stack* number. Upstack checks there's no stack with that number before running it, so you never merge the wrong thing.
- Afterwards, **Sync and Prune** (`gh stack sync --prune`) deletes the merged branches and rebases the rest.
- **Close Stack…**: unstack it, close its open PRs (with an optional comment) and delete its remote and local branches, each one a checkbox, in an order that never leaves a stack without branches. Local branches that differ from the remote are flagged and kept by default.

[📷 08-merge-or-close-the-stack.png]

## Every option says what it runs

- **Hover anything** (toolbar buttons, menu items, banner buttons, dialog options) and you see what it does **and the exact commands**, with your real branch and PR URL.
- A layer's right-click menu only has actions for that layer. Whole-stack actions live in the toolbar and in the right-click outside the rows, so you always know what you're touching.
- A **Log** tab keeps every command it ran and its output.

[📷 09-every-option-explains-itself.png]

## Setup

- **Check** (*Settings → Version Control → Upstack*) tells you which `gh` it uses and where, your account on each host, the `gh-stack` version, the repo's remotes and whether GitHub supports stacked PRs there. Whatever's missing has its fix next to it: **Install**, **Upgrade gh-stack**, **Log In…**.
- **Log In without a terminal**: it runs `gh auth login --web`, shows you the one-time code, copies it and opens GitHub. The token stays with `gh`; Upstack never sees it.
- If your `gh-stack` isn't one of the versions the plugin knows (v0.3.0, v0.2.1 or v0.1.1), it tells you once. It doesn't block anything.

[📷 10-set-up-in-a-minute.png]

## When things go sideways

Stuff I hit using it on real repos, so it's handled:

- **Someone deleted a layer's branch** (or it went away with its PR): the layer is marked *Branch deleted* and a banner explains that `gh stack` can't rebase, sync or push without it. **Restore Branch** brings it back from the remote or from its last known commit; **Remove From Stack…** takes it out.
- **A whole stack whose branches are gone**: **Forget Stack** stops tracking it without touching anything else, or **Recreate on Another Base…** starts the same layers again.
- **Delete Layer…** for the top layer without a PR, and **Rename Branch…** for layers without a PR (here and on GitHub). Layers with a PR can't be renamed, because GitHub closes the PR of a renamed branch, and the menu tells you that.
- **A branch that's in two stacks** (a layer of one and the base of another): it says so and lists both.
- **Several remotes**: it asks once which one to use and remembers it per project.

## Also in the Pull Requests tool window

If you use IntelliJ's own *Pull Requests* tool window, its list and details get a **Stack** menu: ready / draft, labels, final-layer label and **Check Out Stack Locally** (`gh stack checkout <url>`).

## Details

- **IntelliJ IDEA 2026.2 or newer**, with the bundled Git plugin. The GitHub plugin is optional (only for the *Pull Requests* menu).
- Needs the [GitHub CLI](https://cli.github.com), signed in, and the `gh-stack` extension (`gh extension install github/gh-stack`). The plugin offers to install it if it's missing.
- Your repository needs GitHub's stacked pull requests. *Check* tells you if it doesn't have them.
- No internal IntelliJ APIs: the build fails if the Plugin Verifier finds any internal, deprecated or experimental API, so it shouldn't break on the next IDE update.
- Tested with 530+ unit and flow tests that run the real git against a fake `gh`.
- **Free.**

**Install:** *Settings → Plugins → Marketplace*, search for Upstack
**Source:** https://github.com/palmerovicdev/intellij-stacked-prs

It's a solo project, so any feedback helps a lot: what's confusing, what's missing, what annoys you, or what breaks, especially if your stacking workflow is different from mine. I'll be around in the comments. Thanks for reading all the way down here 🙏
