---
id: UX-1
milestone: UX
depends: [FIX-22]
module: workflows
owns:
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/sync/SyncHandler.java"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/carry/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/carry/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/rebase/**"
  - "modules/workflows/src/main/resources/db/workflows/V011__*.sql"
  - "modules/workflows/src/test/resources/carry/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/NewJobs.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobHandlers.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/NewJobsTest.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/WorkflowsWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/WorkflowsWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/CarryForward*.java"
  - "fixtures/workflows/carry/**"
  - "modules/app/src/test/resources/api/*.txt"
sec: true
status: ready
---

**Goal:** the rebase half of re-reviews (UX §3.1-3.3, DESIGN §7.8 step 3): store the verdict of the `rebase_check.sh` run that sync already records, and a `CARRY_FORWARD` job that moves a review to a rebase-only head with no AI, through a `human pass` log entry, the linter and the byte-checked promotion. Also the 400 check for the REVIEW `context` param. It writes the user's review files, so it is security-sensitive.

**Read:** `docs/UX.md` §3 and §8, DESIGN §6.1 step 3, §7.7 steps 2 and 6, §7.8, §7.9 (skill edit 2), IMPLEMENTATION §2-5 and §8, the `workflows`, `findings` and `reviewfile` READMEs, `SyncHandler` and `SkillScriptRunner.RebaseCheck`, `ExportHandler` and `ExportBeforeReview` (lock, export first, lint, promote), RVF-3's log-entry editor, FIN-2's `AnchorService` remap, `core.review.RebaseVerdicts` and its fake, `fixtures/review-files/NO-ISSUE_pr_101_rebase.md`, `CLAUDE.md`.

**Consumes (do not edit):** `core` (including the frozen `core.review` rebase types), `contracts/openapi.yaml` (`JobType.CARRY_FORWARD`, `RebaseCheck`, frozen in the UX contract commit), `reviewfile`, `findings` (`Promoter`, `AnchorService`, `PendingEdits`), `jobs`.

**Before you start:** the coordinator's UX contract commit (UX §8) is on `master`. If `core.review.RebaseVerdicts` or `JobType.CARRY_FORWARD` is missing, ask.

**Shared file:** move only your operations' lines in `modules/app/src/test/resources/api/*-operations.txt` (none expected: `CARRY_FORWARD` goes through `POST /api/jobs`).

**Deliver (each with a failing test first):**
- **Rebase verdict:** `rebase.SqliteRebaseVerdicts` implementing `RebaseVerdicts` (migration `V011__rebase_verdict.sql`: PR, from head, to head, result, recorded at), filled by `SyncHandler` from `runRebaseCheck` for the pinned head against the previous review's head. Every exit code is stored, `UNREACHABLE` included. No verdict when there is no previous review. Idempotent on resume. Passes the core contract suite.
- **Carry forward handler** (`carry.CarryForwardHandler`, job type `CARRY_FORWARD`):
  - Refused (FAILED with a reason code) unless the latest synced head has a `REBASE_ONLY` verdict against the review file's `Reviewed at head`, the file passes the linter, and no review of the PR is queued or running.
  - Under the PR lock: export pending edits first as the review job does, then a `human pass` log entry with one row per ID keeping each disposition, rationale "Carried forward: rebase only (rebase_check.sh found the same changes, `<old7>` → `<new7>`)", metadata `Reviewed at head`, `Head committed` and `Base SHA` updated, nothing else changed (untouched blocks byte-identical).
  - Lint with `--previous`, promote with the byte check, `needs-attention` with the three-way diff when the file changed underneath.
  - Re-map every finding's anchors from the old head to the new one through `AnchorService`, recording moved and lost anchors.
  - Events: `carry-started`, `carry-outcome` with a summary. No `claude` process, cost 0.
- **Job wiring:** register the handler in `JobHandlers` and `WorkflowsWiring`. `NewJobs`: `CARRY_FORWARD` needs `pr`, takes no params (400 on any). REVIEW `params.context`: a string of at most 2,000 characters after trimming, else 400 with the reason. No other change to REVIEW params.
- README sections for both.

**Acceptance:**
- Sync tests with `ScriptedProcessRunner`: exit 0, 1 and 2 stored as `REBASE_ONLY`, `SUBSTANTIVE`, `UNREACHABLE`, none on a first review, one row after a resumed sync.
- Carry-forward tests on the fixture repo's rebase-only head (`fixtures/git/make-repo.sh`): the promoted file has the new head in its metadata and a `human pass` entry with a row per ID, the linter passes, untouched blocks are byte-identical, anchors land on the new head. Refusals: substantive verdict, no verdict, a running review, a lint-failing file, a file changed during the job (needs-attention, file untouched).
- Pending edits exported before the carry, in the same lock.
- `NewJobsTest`: `context` over 2,000 characters and a non-string `context` are 400, `CARRY_FORWARD` with params is 400.
- No test runs `claude`, `gh` or the network.

**Out of scope:** the freshness API (UX-3), the addendum (UX-2), any UI.

**Checks:** `CI=true ./gradlew :workflows:check :app:check`, `bin/check`, `bin/check-ownership UX-1`. A second review by a fresh agent with the diff and DESIGN §14 before merge.

**Report:** what was built, deviations, contract change requests, follow-ups.
