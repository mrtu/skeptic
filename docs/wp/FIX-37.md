---
id: FIX-37
milestone: REF
depends: [REF-1]
module: core, workflows, app
owns:
  - "modules/core/src/main/java/dev/joao/skeptic/core/pr/ReviewThread.java"
  - "modules/core/src/test/java/dev/joao/skeptic/core/pr/ReviewThread*.java"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/annotation/**"
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/snapshot/**"
  - "modules/workflows/src/main/resources/db/workflows/V023__*.sql"
  - "fixtures/workflows/sync/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/prs/**"
  - "frontend/src/mocks/prs.ts"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
sec: false
status: ready
---

**Goal:** GitHub review threads keep the commit and side they were written on, so their refs are real and they move or go stale correctly (REF-1's undelivered item). The user approved a skill change on 2026-12-11, with a backup in `skill-backups/code-review.2026-12-11.threads.bak`. `pr_context.sh --json` now prints these on each `review_threads` row:
- `side`: `RIGHT` or `LEFT`, or null
- `commit`, `original_commit`: full oids, or null
- `original_line`

**Deliver (each with a failing test first):**
- `ReviewThread` gains optional `commit`, `originalCommit`, `side` (as `core`'s HEAD or BASE) and `originalLine`. The old constructor stays.
- `SnapshotParser` reads them, bounded, and a missing field from older skill versions is treated as absent. Store them (V023 or the snapshot JSON). Add a fixture with all three present, and one without.
- REF-1's `ThreadAnnotations` and `ThreadPositions` use the stored commit and side for each thread's `CodeRef`, so a thread written on an older commit is carried through `LineMapper` and labelled moved or lost. Drop the reading of the stored script JSON.
- The PR threads endpoint and its mock send the new fields, additive in `openapi.yaml`, with a CHANGELOG row.

**Read:** `docs/design/code-refs-and-annotations.md` (threads in the inventory and §3), REF-1's report notes in `docs/WORK.md`, and the workflows sync code.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-37`.
