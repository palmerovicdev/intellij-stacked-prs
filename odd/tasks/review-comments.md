# Review comments window: copy the code review conversations one by one

Objective: an action opens a window that lists the review conversations of a pull request one by one on the left and shows the selected one on the right, and copies them (one, a file's, or the checked ones) with their context.
Branch: feat/pr-templates (working tree shared with the uncommitted open-pull-requests and checks-steps work). Delivery: ask-on-risk. Test runner: `./gradlew test --offline` against the installed IDEA (never verifyPlugin or downloads).

## Specs

- S1 Action and list: "que se puedan copiar con una accion los comentarios que haya en el codigo pero debe salir una lista uno por uno". An action (*Copy Review Comments…*) opens a window with one row per review conversation, grouped by file. Entry points accepted with the proposal: the pull request's right-click menu, the pull request detail panel and the layer menu in Stacks.
- S2 Layout: "que salgan los comentarios al lado y en la derecha el contenido y demas cositas". Mockup accepted ("me parece perfe"): `odd/mockups/review-comments.html`.
  - Left: per row a checkbox, the state icon (unresolved / resolved / outdated), the lines (`L88–92`), the start of the first comment, and `author · N replies · when`.
  - Right: `path:lines` with the state badges; links *Open in editor*, *Show in diff*, *Open on GitHub*; the commented code (the diff hunk) with the commented lines marked; the conversation (a suggestion shows as a diff) with *Copy* on each comment; buttons *Copy conversation* and *Copy all in this file*; a collapsed *What gets copied* preview.
- S3 Filters and selection (mockup): *Unresolved* (default) / *Resolved* / *All* with their counts; *Show outdated*; a filter by file or text; Refresh; Open on GitHub; *Select: All · None · Unresolved*; the footer holds the last command, *Copy selected (N)* (the unresolved ones checked at start) and *Close*. Keys: ↑/↓ move, Space checks, ⌘C copies the selected conversation.
- S4 Copied text (mockup format), Markdown meant to be pasted into an agent:
  ```
  Review comments on #214 "<title>" (<head> → <base>)
  <pull request URL>

  ### <path>:<start>-<end> (unresolved[, outdated])

  ```diff
  <diff hunk>
  ```

  **@<author>** (<when>):
  <body>

  <conversation URL>
  ```
  Several conversations follow one another. A single comment copies `<path>:<lines>`, the author line, the body and the URL.
- S5 Data: the review threads GraphQL queries gain `diffHunk` and `createdAt` per comment (shared with *Review changes* and the detail panel; only fields are added). Only reads; nothing changes on GitHub.
- S6 Help on every option: each clickable option says what it does and, when it runs one, its exact command; URLs in blue.

## Tasks

| ID | Specs | Route | Status | Evidence |
|----|-------|-------|--------|----------|
| T1 | S4 S5 | inline | done | RED: ReviewReportTest/ReviewThreadsTest did not compile (no ReviewSubject, ReviewReport, diffHunk/createdAt); GREEN: 10 + 9 pass. Not committed (see L4) |
| T2 | S1 S2 S3 S6 | inline | in progress | RED: ReviewCommentsFlowTest (7) + parts tests did not compile (no ReviewCommentsDialog, ReviewReport.parts); GREEN: 7/7 flow + 14 report tests pass. Not committed (see L4) |

T1: `diffHunk`/`createdAt` in the queries and the model + the copied text builder (unit tests). T2: the two-pane window, the action and its entry points, messages, flow tests, README and manual. Route inline: T2 depends on T1 (no parallel writer reason).

## Log

- L1 (2026-12-01, user): "vamos a hacer que se puedan copiar con una accion los comentarios que haya en el codigo pero debe salir una lista uno por uno, para eso proponme un layout como hiciste con lo de los checks, que salgan los comentarios al lado y en la derecha el contenido y demas cositas"
- L2 (2026-12-01): proposal + interactive mockup, local only (not published). The threads query already gives path, lines, resolved, outdated and comments; `diffHunk` and `createdAt` are missing.
- L3 (2026-12-01, user): "me parece perfe, ahora descarga el html para que lo tengas de referencia y borra el artifact de la web" → no web artifact existed (the artifact list has none for it); the mockup is kept at `odd/mockups/review-comments.html`. The proposal asked "¿Te cierra así o querés cambiar algo antes de que lo implemente?", so this accepts the implementation.
- L4 (2026-12-01): no work-unit commits: the branch holds the uncommitted open-pull-requests and checks-steps work in shared files (Actions.kt, plugin.xml, UpstackBundle.properties), as in checks-steps L5.
- L5 (2026-12-01): mapping found an existing *Review Changes and Comments…* (diff + all threads as one text); the new window reuses its reader (ReviewThreadReader) and its diff (*Show in diff* opens it on the file, new optional `file`). PrTarget gains optional `listTitle`/`listBase` for the copied header of a list PR. A test name with an apostrophe breaks FakeGh (the temp path goes into its script): renamed.
- L6 (2026-12-01): docs: README (Review section + command table), manual (layer menu, bullet, table), plugin description. CHANGELOG left for the release, as in checks-steps.
- L7 (2026-12-01, user): "fijate que no descargue nada nuevo" / "que utilice el ide que hay en local ya" → every Gradle run is `--offline` against `localIdePath` (the installed IDEA); no verifyPlugin.
- L8 (2026-12-01): full suite `./gradlew test --offline`: 427 tests, 2 failed (ReviewInlaysTest, NoSuchMethodError on the old 4-argument ReviewComment constructor: stale incremental test classes). After `compileTestKotlin --rerun`, ReviewInlaysTest 3/3 pass. Risk: item 3 (the review threads query/parser and ReviewChangesDialog.show are shared with Review Changes and the detail panel). `gentle-ai review assess` (this feature's untracked files selected; the tracked diff also holds the other uncommitted features): high, review_due true (36 paths, 3956 lines). Independent verifier launched before the native review.
