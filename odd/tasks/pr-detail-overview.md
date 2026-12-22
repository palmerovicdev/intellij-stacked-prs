# Pull request detail as GitHub's Overview page

Objective: the tab that a double click on a pull request opens (PullRequestDetailPanel) shows what GitHub's pull request page shows, and keeps itself up to date.
Branch: feat/pr-templates. Delivery: ask-on-risk. Test runner: `./gradlew test --offline --no-configuration-cache -PplatformLibsVersion=263.7307.200` (never verifyPlugin or downloads).

## Specs

- S1 Page: "vamos a hacer que la vista de detalles de un pr en la vista de pull requests al dar doble click sea exactamente esto mismo que se ve aqui [Image #3] con todo lo que lleva de comentarios y demas". From the image:
  - Header: title with its edit pencil and `#number`; state pill, stack position `1/4`, author and "opened 1 hour ago", base ← head, `+2,055 −2`; *Submit review*.
  - Description: "Last edited by … 1 hour ago", its Markdown and an edit pencil, reactions.
  - Comments: *All* / *Unresolved N* / *Mine*, order; a *Write* / *Preview* editor with its Markdown toolbar, *Close pull request* and *Comment*; then comments, reviews and code conversations by date. A conversation has its file, line, code, comments, *Write a reply* and *Resolve*.
  - Side: Activity, Reviewers, Assignees (*assign yourself*), Labels, Projects, Milestone, Development, Deployments, participants, *Convert to draft*, *Close pull request*, *Archive pull request*, *Lock conversation*.
- S2 Left out: "solo se excluye la barra de lo de commits, files changes y checks porque ya tenemos una forma de ver eso y los checks que estan corriendo tambien tenemos forma de verlos".
- S3 Summary: "igual puedes poner un resumen como hace este [Image #4]": a box with the merge state ("Approval required" / "Request another review before this can merge."), *View merge status*, and three tiles that open in place: *Checks* with its bar and the checks by result (name, event, how it ended, *Required*), *Comments* "4 unresolved", *Approvals* "1 still required".
- S4 Refresh: "hacer fetch de como va cada 30 s mientras este abierta la vista de un pr por cada vista abierta". Each open tab reads on its own every 30 s and stops when it is closed. A refresh never loses what is being written, the scroll position or what is open.
- Standing rules: no internal platform API; every option says on hover what it does and its command.

## Tasks

- [x] T1 · S1, S3 · inline: read model (commands, parsing, merge state) · ac1a469
- [x] T2 · S1-S4 · inline: the panel, its writes and the 30 s refresh; docs · the commit that adds this line

## Log

- L1 (2026-12-21, user): "vamos a hacer que la vista de detalles de un pr en la vista de pull requests al dar doble click sea exactamente esto mismo que se ve aqui [Image #3] con todo lo que lleva de comentarios y demas, solo se excluye la barra de lo de commits, files changes y checks porque ya tenemos una forma de ver eso y los checks que estan corriendo tambien tenemos forma de verlos, igual puedes poner un resumen como hace este [Image #4] y hacer fetch de como va cada 30 s mientras este abierta la vista de un pr por cada vista abierta"
- L2 (2026-12-21): the user asked "dime si entiendes"; the understanding was stated and the work continued.
- L3 (2026-12-21): writers: none, the units depend on each other. Engram is not available in this session: mirror pending. Field names checked against GitHub's public schema (docs.github.com), not against a live pull request.
- L4 (2026-12-21): the 16 GraphQL documents validated against the public schema. Found by a test and fixed: emptying a comment of several lines threw in Swing because a document listener measured the text area too early. Whole suite in 6 parallel copies: 484 tests, 1 failed (`StackStateFlowTest`, a gh process still closing; 3 of 3 passes alone). Preview: build/distributions/upstack-0.16.0-pr-preview25.zip.
- L5 (2026-12-21): independent verification of 78d7b03. Blockers, all fixed with a test each: an approval lost when its author commented later; the text of a review or an edit lost when GitHub refused it; a team's review request taken back by its display name; the open check list scrolled to the top by a refresh; a conversation being answered closed when someone else resolved it. Also: text added while a comment is sent, a read that never ends (60 s limit), the list not read again when the tab closes during a write, the preview left after sending, two pickers for a double click. Not run against a live pull request. Preview: build/distributions/upstack-0.16.0-pr-preview26.zip.
- L6 (2026-12-21, user): "buenisimo, podemos hacer que ademas lo de actividad se expandible y collapsable?" with the page wide and narrow. Assumption: the whole side block (*Details*), and *Activity* also on its own; remembered in the project. Also "1 participants" fixed. Preview: build/distributions/upstack-0.16.0-pr-preview27.zip.
- L7 (2026-12-21, user): "haz version final de esto y vamos a hacer commit y todo y dejarlo listo perfe para subir a marketplace con screenshots y todo lo que lleva". 0.16.0 is not on the Marketplace (last one: 0.14.0). Slide 12 added. The capture in a real IDE showed, fixed: the page opened scrolled down (the carets of its texts, 471 px; now 0), the chosen filter looked like the others.
- L8 (2026-12-21): the fake gh of the tests no longer mixes concurrent calls and each test waits for its processes: 495 tests, 0 failed. Final build: build/distributions/upstack-0.16.0.zip. Upload, push and tag: the user's.
