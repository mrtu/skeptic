---
id: FIX-6
milestone: M1
depends: [WF-2, APP-6, FIX-5]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/main/resources/db/workflows/V006__*.sql"
  - "modules/workflows/src/test/resources/review/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/PreflightWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ReviewWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/Preflight*.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/preflight/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/cli/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/rundir/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/rundir/**"
  - "modules/ai/src/*/resources/ai/rundir/**"
  - "bin/skeptic"
  - "ops/**"
  - "fixtures/workflows/**"
sec: true
status: ready
---

**Goal:** fix the findings of the Fable review of wave 2c in the review handler, the CLI and the install, so a review can run from the installed app.

**Read:** `docs/reviews/wave2c-review-fable.md` (all of it), `docs/wp/WF-2.md`, `docs/wp/APP-6.md`, `docs/wp/FIX-5.md` (runs in parallel), the READMEs of `workflows`, `ai`, `app`, `ops/README.md`, DESIGN §5, §7, §13, §14, `CLAUDE.md`.

**Coordination:** FIX-5 runs in parallel and adds a way for a handler to end a job as needs-attention, aborted or budget-exceeded, cost recorded for every ending, and `POST /api/session`. Do everything else first. When FIX-5 has merged (check `git log origin/master` for `FIX-5`), rebase and move `ReviewHandler` to the new outcome API, drop `ReviewOutcomeException`, and add the tests from C2 (resume through `POST /api/jobs/{id}/resume`, exit code 2 from `bin/skeptic` against the real app). If FIX-5 has not merged when everything else is done, say so in your report and stop there. Don't touch FIX-5's files.

**Deliver (each with a test that fails before the fix):**

- W1: parse and validate `params` (effort in the four values, model against an allow list), fall back to settings, record what ran. Test the argv.
- W2: rename check before lint, merge findings only after a successful promotion (or byte check before merge and again in promote). The conflict and cancel tests assert the findings store.
- W3: store the session id when `system/init` arrives, mark stale RUNNING review runs INTERRUPTED at start-up, allow resuming an interrupted run that has a session.
- W4: the cancel test waits for the child before cancelling.
- W5: a fresh token for the repair call.
- W6: lint a Skeptic-owned copy of the verified bytes (or re-hash after lint), cap lint text in the prompt (64 KB) and reason (2 KB).
- W7: budget checked before building the run directory, repair counted per job across resumes.
- W8: one test per untested reason code, a tamper test from a process that outlives the fake call, README sections, run directory expiry after 30 days (DESIGN §5.5) as a scheduled cleanup or a documented follow-up WP.
- C1: load `claude-settings.schema.json` from the classpath (copy it into `ai` resources at build time from `contracts/`, with a test that the copy equals the contract), and an install test that a review handler is registered from the installed layout.
- C3: a way to run the pre-flight canary from the installed app: `POST /api/preflight` (add it to your report as an OpenAPI change request) and `bin/skeptic preflight`, plus running it automatically at start-up when the CLI version or settings hash has no passing record.
- APP-6 A1: `/api/prs/{n}` fills `reviewFilePath` (if `PrsController` is FIX-5's, ask in your report and do the CLI side). A2-A4: longer stop wait with retries, clean config errors, retry 503 on the stream, strip zero-width and tag characters, `~/.skeptic` created 0700, uninstall fails loudly on a failed unload and removes leftovers.

**Checks:** `CI=true ./gradlew :workflows:check :app:check :ai:check`, `bin/check`, `bin/check-ownership FIX-6`.
