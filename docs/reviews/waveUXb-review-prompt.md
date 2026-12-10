# Review prompt - wave UXb (UX-7 to UX-10, FIX-24 to FIX-27)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo with the user's `/code-review` Claude Code skill run headless in a sandbox, and shows the findings in a GitHub-like diff. The user can edit them, export them, and prepare a GitHub review to post themselves. Skeptic never writes to GitHub (DESIGN N2). Treat PR content, the AI agent, overlay files and anything in the user's browser as untrusted.

**Scope:**
- The commits from `db67298` to `8078aaf` on `master` (`git log --oneline db67298..8078aaf`).
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`, latest `waveUXa-review-fable.md`). Don't repeat their findings unless this wave leaves them unfixed or makes them worse.

The wave finishes the UX round the user asked for after first using the app (`docs/feedback/2026-12-10-first-look.md`, `docs/UX.md`), and fixes the UXa review:

- **UX-7** (frontend jobs and queue, `PrsController.findingCounts`):
  - the compact queue: freshness, verdict, findings, last run, next action
  - review history, the review dialog with context, and the carry-forward dialog
  - jobs list and job detail, and `LiveTrace`
- **UX-8** (frontend workspace, `CodeIntelController` coverage notes):
  - the PR workspace: three synced panes and the lazy repository tree
  - header badges, agent and human marks, URL state
- **UX-9** (frontend rereview):
  - the freshness bar with the next action
  - the "Since review" tab and the Agent tab
  - re-run shown against the previous run, plus the UX-6 and FIX-23 lows
- **UX-10** (frontend draft, workspace):
  - the Review tab: CodeMirror editor, preview through `SafeMarkdown`, line comments, regenerate and conflicts
  - the pre-post check, and copy or open on GitHub
  - workspace banner and `reviewAt` props
- **FIX-24** (workflows, review-file editing, export, `core.review`): the workflow side of the UXa review.
- **FIX-25** (app, jobs, git, draft store, index, graph, mcp): the app side of the UXa review.
  - the job trace endpoint
  - `Meta` review choices
  - draft refresh and re-mapping
  - history pairing and next actions
- **FIX-26** (analyse, overlay): the ANA-1 and OVL-1 findings.
- **FIX-27:** the round's leftovers.
  - carry forward of a review with no findings, after a user-approved change to the skill's R022
  - verdicts by pair
  - unread lists said plainly
  - `review-log-entry` events
  - one shared untrusted-text cleaner
- **Coordinator commits:**
  - `bin/build-slot` on `flock` with a re-entrancy guard
  - e2e port and retry rules
  - briefs, the tracker and the change log

**Read first:**
- `CLAUDE.md`.
- `docs/UX.md`, `docs/feedback/2026-12-10-first-look.md` and `docs/design/*.md`.
- The briefs `docs/wp/UX-7.md` to `UX-10.md` and `FIX-24.md` to `FIX-27.md`.
- `docs/reviews/waveUXa-review-fable.md`.
- `docs/DESIGN.md`, especially §5, §7.6-7.9, §9, §10, §11, §13 and §14.
- `docs/IMPLEMENTATION.md` §2-5 and §8.
- The module READMEs and `frontend/README.md`.
- `docs/WORK.md`: the tracker, the change log and the notes.
- `contracts/openapi.yaml` and `contracts/mcp-tools.json`.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't read the user's overlay repository.
- The user's skill linter at `~/.claude-optz/skills/code-review/scripts/review_lint.py` may be read in place, never copied.
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`, `corpus` or `netspring`. The `skill`-tagged tests may run.
- Skeptic is installed and running under launchd. Never touch `~/.skeptic`, launchd or the installed app.
- **Builds:** wrap every Gradle, yarn test, yarn e2e and yarn build run in `bin/build-slot`. At most two builds run machine-wide and others wait.
- Run targeted module checks, or the frontend steps, in a clean clone under `/tmp`, not in the repository.
- The machine is heavily loaded. A test that times out once and passes on a rerun is load.

**Your job has two parts:**

1. **Verify the fixes.** For each UXa finding that FIX-24 to FIX-27 or UX-9 and UX-10 were assigned, decide whether it is really fixed and whether a test proves it.
2. **Find defects in the new work**, especially:
   - **The Review tab and the pre-post check (UX-10):**
     - Can anything hidden reach the copied review unflagged: an HTML comment, a mention, an image, a link whose text names another host, a bidi or zero-width character, or HTML inside a code span that GitHub would render?
     - Can the editor or the preview run or load anything?
     - Does "Open on GitHub" ever post, or carry data in the URL?
     - Do conflicts and regenerate keep the user's text?
   - **The live trace (UX-7, FIX-25):**
     - Can the trace endpoint serve thinking, `system/init`, the addendum or another job's file?
     - Is every slice bounded and cleaned the same way as the steps?
     - Does the UI render it as text?
   - **The PR workspace (UX-8, UX-9):**
     - Does the pane sync, the URL state and the lazy tree hold on a 40-file PR?
     - Does a freshness state ever offer an action the app refuses?
     - Is the previous run's data ever shown as current?
   - **Carry forward and re-reviews (FIX-24, FIX-27):** a review with no findings, verdict pairs, backups, "not read" wording to the agent, and history pairing by `review-log-entry`.
   - **Analyse and overlay (FIX-26):** do the linear-time claims hold, and are the bounds enforced?
   - **`bin/build-slot`:** does `flock` hold across a killed parent, nested calls and many waiters?
   - **Accessibility:** contrast in both themes, keyboard reach, focus in dialogs, and Escape.
   - **Conventions:**
     - public API at `dev.joao.skeptic.<module>`, internals under `.internal`, never used across modules
     - `@NullMarked`, and no nulls across modules
     - processes only through `ProcessRunner`, time only through `Clock`
     - Spring only in `app`, and Jackson 3
     - the strict CSP
     - Monaco and CodeMirror kept out of the entry bundle
   - **Design drift:** against `docs/UX.md`, DESIGN, the contracts and the READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with these sections:
  - **Fix verification:** a table with one row per assigned finding ID. Columns: ID, verdict (fixed, partly fixed, not fixed), and the evidence.
  - **New findings:** one section per package, then cross-cutting.
- **Each new finding:**
  - a severity: blocker, high, medium or low
  - `file:line`
  - a one-sentence statement of the defect
  - a concrete scenario: input or state → wrong result
  - a suggested fix
  - whether you confirmed it by running something
- **End with:**
  - the test counts you observed
  - anything you could not check, and why
  - a short verdict per package
  - whether the app is ready to be reinstalled for the user to use daily
- Keep the review under 40 KB: put long evidence in your scratch notes and cite them.
- Use British English, short dashes and no semicolons in prose.
