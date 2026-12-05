---
id: WF-2
milestone: M1
depends: [WF-1, AI-4, FIN-1, RVF-2, MCP-2, APP-5]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/main/resources/db/workflows/V003__*.sql"
  - "modules/workflows/src/test/resources/review/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ReviewWiring*.java"
  - "fixtures/workflows/**"
sec: true
status: ready
---

**Goal:** the `review` job handler (DESIGN §7): build the run directory, issue the job's MCP token, launch `claude` through AI-4's runner, then reconcile: head check, lint, one repair, parse, merge, promote. Every outcome of DESIGN §5.2 is reachable and tested against `fake-claude`.

**Read:** DESIGN §4, §5, §7 (all), §8, §10 (only what queued overlay findings need), §12, §14, IMPLEMENTATION §2-5 and §8, the READMEs of `ai` (`rundir`, `runner`, `canary`), `mcp`, `findings`, `reviewfile`, `workflows`, `jobs`, `docs/wp/AI-4.md`, `fixtures/fake-claude/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `ai.rundir` (`RunDirectoryBuilder`), `ai.runner` (`ClaudeRunner`, `RunRequest`, `RunOutcome` including `reviewSnapshot`, `StartupExpectations`), `ai.canary` (`PreflightLedgerGate`), `mcp.auth` (`TokenIssuer` bean from APP-5's `McpWiring`), `findings` (`FindingsModule.merger`, `promoter`, `store`), `reviewfile` (`ReviewFileParser`, `lint.ReviewLint`), `jobs` (`JobHandler`, `JobContext`, `CostLedger`), `core.pr.PrSnapshots`, `core.facts.FactsStore`. Ask the coordinator for changes to any of them.

**Fakes:** `fixtures/fake-claude` (every scenario), `InMemoryGit`, `InMemoryPrSnapshots`, `InMemoryFactsStore`, `MutableClock`, `TestDatabase`. Lint through `ReviewLint` with a stub `review_lint.py` under `fixtures/workflows/` for tests that must not need the user's skill.

**Deliver:**

- `ReviewHandler` (AI job, not resumed after restart): needs a snapshot and facts for (PR, head), else fails with a clear reason. Refuses to run unless the pre-flight gate passes. Holds the per-PR writer lock (DESIGN §5.3).
- Run directory via `RunDirectoryBuilder`, with `previous.md` copied in if the review file exists. Issue a token scoped to the job's `ReviewScope` with a validity of the job's maximum duration, put it in `control/mcp.json`, and revoke it when the job ends, whatever the outcome.
- Launch with budget `min(type default, remaining PR cap)` from `JobContext.remainingBudget`, record cost, usage, turns, session id, model and CLI info on the job. Stream progress to `JobEvents` (one event per tool call and per stage, not per token).
- Reconcile (DESIGN §7.7), reading only `RunOutcome.reviewSnapshot` copies, never `work/review` directly:
  1. Head check: `Reviewed at head` and `Base SHA` equal the pinned values, else `needs-attention`.
  2. Lint with `--previous` or `--no-previous`.
  3. On lint failure, resume the session once with the lint output (through the runner's resume), lint again, else `needs-attention`.
  4. Parse, 5. merge with submissions, 6. promote under the per-PR lock with the byte check, a conflict is `needs-attention` with the three-way diff.
- Outcomes: `succeeded`, `needs-attention` (with reason), `aborted` (start-up assertion, canary, pre-flight), `budget-exceeded` (resumable), `cancelled`, `failed`. Store permission denials and canary hits for `/api/jobs/{id}/canary` later.
- Overlay findings submitted during the job are kept as queued proposals and not applied (M4).
- `ReviewWiring` in app: registers the handler with the queue, using the beans APP-2 and APP-5 expose.
- Note: S5 found the real skill writes to `pr-analysis` instead of `REVIEWS_DIR` until SKL-1 lands. Build and test against `fake-claude`. A real run is the M1 exit check, not this WP's.

**Acceptance:**

- `fake-claude` scenarios end to end through the handler: success (file promoted, findings merged, token revoked), repair (one resume, then success), lint fails twice (`needs-attention`), head mismatch (`needs-attention`), `mcp-missing` and `wrong-skill` and `not-a-pr` (`aborted`), canary breach (`aborted`), budget exceeded (resumable, then resumed to success), cancel mid-run (process tree gone, token revoked, no promotion), crash (`failed`), promotion conflict (`needs-attention`, target untouched).
- A file changed in `work/review` after the run ends is not what gets promoted (the snapshot is).
- The token is refused by `/mcp` after the job ends (wiring test).
- Lock: two review jobs for one PR run one after the other.

**Out of scope:** export (WF-3), overlay application (M4), the UI, `bin/skeptic` (APP-6).

**Checks:** `CI=true ./gradlew :workflows:check :app:check`, `bin/check`, `bin/check-ownership WF-2`.

**Report:** what was built, deviations, contract change requests, follow-ups, any live costs.
