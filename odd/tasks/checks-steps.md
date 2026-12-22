# Checks window with jobs and expandable steps

Objective: the checks window shows the checks on the left and, on the right, the steps of the selected GitHub Actions job, each expandable to its log, with the failed one in red and copy with context.
Branch: feat/pr-templates (working tree shared with the uncommitted open-pull-requests work). Delivery: ask-on-risk. Test runner: `./gradlew test` against the installed IDEA (never verifyPlugin or downloads).

## Specs

- S1 Layout: "restructura mas menos asi [Image #3] de forma que los checks salgan al lado, y en la parte derecha los pasos". Checks listed on the left (failed first, grouped by state), the selected check on the right. Mockup (artifact deleted at the user's request; local copy): scratchpad `checks-mockup/project/Main.dc.html` of session 3fb76bf8
- S2 Steps: "pueda dsplegarlos para ver el contenido de cada paso". Each step of the selected Actions job is a row (status icon, name, duration) that expands to its own log, like GitHub. The failed step opens by itself.
- S3 Failure: "si un paso fallo que tenga el icono rojo y me deje ver que fallo". Failed steps have the red icon; the `##[error]` lines show as `Error: …`, highlighted, and are listed at the top of the job ("Errors") with a link to their step.
- S4 Copy with context: "me deje copiar eso poniendo de contexto qu check es y demas, tipo check pr-body, tal cosas, tal paso y luego el contenido". Per step and for the whole failure, in the format of the mockup:
  ```
  PR #1459 · <title>
  Check: PR body / pr-body · failed · GitHub Actions
  Step 3 of 5: Check the body against the files · failed
  Job: <link of the job>

  Errors:
  - <error>

  Log:
  <the lines of the step>
  ```
- S5 Data: steps from `gh run view RUN --repo R --json jobs`; log from `gh run view --job JOB --repo R --log`, split per step by the log's own markers (`##[group]Run …`, `Post job cleanup.`, `Cleaning up orphan processes`) within each step's start/end times, since gh prints every line as `UNKNOWN STEP` (observed on run 46017757043). Only reads.
- S6 Keep: Re-run (Actions only), Open on GitHub, Refresh, the last command at the bottom, help on every option; checks of other apps show what they published.
- S7 Title: "Checks of #1,459" must read "Checks of #1459" (the PR number without grouping).

## Tasks

| ID | Specs | Route | Status | Evidence |
|----|-------|-------|--------|----------|
| T1 | S2 S3 S5 | inline | done | RED: JobLogsTest did not compile (no parseRunJobs/StepStatus/JobLogs); GREEN: JobLogsTest + ChecksJsonTest pass. Not committed (see L5) |
| T2 | S4 | inline | done | RED: CheckReportTest written before CheckReport; GREEN: passes. Not committed |
| T3 | S1 S2 S3 S4 S6 S7 | inline | done | ChecksFlowTest rewritten first (12 tests); first run 10 failed on an NPE (accessibleContext field), fixed; 12/12 pass. Not committed |

T1: job steps model + `gh run view --json jobs` parsing + log split per step (unit tests). T2: the copied report (unit tests). T3: the two-pane dialog, its flow tests and messages. Route inline: the units depend on each other (no parallel writer reason).

## Log

- L1 (2026-11-27, user): "podemos ahcer que esto sea como gihutb [Image #1] [Image #2] que cada cosa es desplegable y puedo ver cual es la que fallo dentro de este check desplegarla y copiar lo del check, si puedes restructura mas menos asi [Image #3] de forma que los checks salgan al lado, y en la parte derecha los pasos, y pueda dsplegarlos para ver el contenido de cada paso, y si un paso fallo que tenga el icono rojo y me deje ver que fallo, y me deje copiar eso poniendo de contexto qu check es y demas, tipo check pr-body, tal cosas, tal paso y luego el contenido, dimeq eu crees y dame un mockup mas menos de como qeudaria"
- L2 (2026-11-27): proposal + interactive mockup published; title grouping bug found (`checks.title=Checks of #{0}` gets an Int).
- L3 (2026-11-27, user): "perfecto, metele"
- L4 (2026-11-27): real run read (job 140569155334): `gh run view --json jobs` gives steps with startedAt/completedAt (second precision; steps 3-5 share 14:38:40); `gh run view --job --log` and `--log-failed` print the whole job as `UNKNOWN STEP`; `gh api …/jobs/J/logs` refuses without `--allow-escape-sequences` (not on older gh), so the log comes from `gh run view --job --log`. Errors come from the `##[error]` lines of the log (annotations do not say their step).
- L5 (2026-11-27): no work-unit commits: the branch holds the uncommitted open-pull-requests work in shared files (UpstackBundle.properties), so committing would mix both features; left for the user to decide.
- L6 (2026-11-27, user): "y borra el artifact" → confirmed "Sí, bórralo"; the mockup artifact was deleted, the local copy stays in the session scratchpad.
- L7 (2026-11-27): `gh pr checks --json` gains `startedAt,completedAt` (the durations of the list); errors come from the log, not from the annotations API.
- L8 (2026-11-27): full suite `./gradlew test --offline`: 400 tests, 0 failures. `gentle-ai review assess` (this feature's untracked files selected; the tracked diff also holds the open-pull-requests work): risk medium, review_due false (under_budget). Risk line: item 3 (the `gh pr checks` fields are also shown by the Stacks checks chip and the Checks action tooltip) → independent verifier launched, with a probe on the real run's log.
- L9 (2026-11-27): verifier: S1–S7 met; blockers B1 (a workflow step named `Post …` taken for a runner post step), B2 (a failed Refresh left the right side reading forever), B3 (Refresh dropped a pending Copy failure), B4 (README/manual described *Why it failed*); real-log probe matched GitHub's page. One correction batch fixed B1–B4 plus advisories A1 (`^[` colour escapes from gh), A2, A3, A4, A6, A7, A8; RED for B1–B3 was the verifier's probes on the previous code; new tests: JobLogsTest (Post-named step, caret escapes), CheckReportTest (cancelled step that never ran), ChecksFlowTest (failed refresh, copy across a refresh). Checks tests 14+12+5+9 pass. CHANGELOG/0.15.7 notes left as release history. Preview built: build/distributions/upstack-0.15.12-pr-preview22.zip (also holds the uncommitted open-pull-requests work).
- L10 (2026-11-27, user): "y el build?"
- L11 (2026-11-27): verifier recheck: B1–B4 fixed (real job still 29/13/… lines as on GitHub; gh and raw logs now split identically). Full suite again: 405 tests, 0 failures. Verifier scratch removed.
- Engram mirror: pending (Engram tools unavailable in this session).
