---
id: FIX-11
milestone: M1
depends: [FIX-7, FIX-8, FIX-9, FIX-10]
module: findings
owns:
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/SqliteFindings.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/CachedDiffs.java"
  - "modules/findings/src/main/resources/db/findings/**"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/internal/**"
  - "modules/findings/README.md"
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/cleanup/**"
  - "modules/workflows/src/main/resources/db/workflows/V008__*.sql"
  - "modules/git/**"
  - "modules/mcp/**"
  - "modules/cli/src/*/java/dev/joao/skeptic/cli/internal/JdkProcessRunner*.java"
  - "modules/cli/src/test/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/process/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/git/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/canary/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/canary/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/preflight/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/mcp/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/preflight/**"
sec: true
status: ready
---

**Goal:** the findings of the Fable review of wave 4 (`docs/reviews/wave4-review-fable.md`). M2 runs in parallel: FIN-2 adds `findings/anchors` (don't touch it), RVF-3 `reviewfile/edit`, UI-3 and UI-6 the frontend.

**Read:** `docs/reviews/wave4-review-fable.md`, `docs/reviews/m1-exit.md`, the FIX-7 to FIX-10 rows in `docs/WORK.md`, the READMEs of the modules you touch, `CLAUDE.md`. Each finding first gets a failing test, then the fix.

**Before M2 builds on the findings store:** F9-1 (a promoted finding inherits anchors and `introduced` from a live draft of a run that promoted nothing, and stale drafts stay listed), F9-4 (live dispositions read across jobs), F9-2 (a job marked INTERRUPTED whose handler finished can only resume into FAILED), F7-2 (a newline in a file name makes blob reads throw).

**Availability:** X4-1 (MCP tokens expire on the wall clock while the run deadline is monotonic, so a Mac that sleeps mid-review loses its read tools), F10-1 (a canary stopped by shutdown or its limit is stored as a failure and the start-up canary is never retried).

**Low:** F7-1, F7-3, F7-4, F8-1, F8-2, F9-3, F9-5, F10-2, X4-2, plus the open tracker follow-ups (`core.process` Javadoc, cap for `stdoutToFile` and `start()`, `PreflightCanary.run` taking any run directory, `PARSE_FAILED` test, `MainClone.fetch`'s unused previous-head parameter).
