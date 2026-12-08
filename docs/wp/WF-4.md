---
id: WF-4
milestone: M3
depends: [IDX-1, FIX-15, JOB-1]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/index/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/index/**"
  - "modules/workflows/src/test/resources/index/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/IndexWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/IndexWiring*.java"
  - "fixtures/workflows/index/**"
sec: false
status: ready
---

**Goal:** the `index` job (DESIGN §5.1, §9.1, §9.2): index a commit with IDX-1 from a temporary checkout, delete it afterwards, keep the index for pinned commits and prune the rest, and index master nightly.

**Read:** DESIGN §5, §9.1, §9.2, IMPLEMENTATION §2-5 and §8, the `index` README (`JavaIndexer`, `IndexStore` lifecycle, `prune`, `failInterrupted`, `SourceExport`), `jobs` README, `workflows` README (sync, review, cleanup), `spikes/s1/REPORT.md` (memory and time budget), `CLAUDE.md`.

**Consumes (do not edit):** `index`, `jobs`, `core.git`, `core.pr`. Ask the coordinator for changes.

**Deliver:**
- `IndexHandler` for `JobType.INDEX`: export the commit with `SourceExport` into a temporary directory under the run root, index it, record the report as job events and stages, always delete the directory. Deterministic, resumable from its stages.
- Which commits to index: the head and merge-base of every synced PR (enqueued after a sync succeeds), plus master's tip nightly. Deduplicated by commit.
- Pruning: keep the commits any snapshot, open review or finding anchor uses (the keep-set), prune the rest, never an `INDEXING` one. `failInterrupted` at start-up.
- Memory: run the index in a way that keeps the app's JVM within budget (S1: about 2 GB). Choose between in-process with a cap and a child JVM through `ProcessRunner`, justify it.
- `IndexWiring` registering the handler and the nightly trigger, using the app's existing beans.

**Acceptance:**
- Fixture-repo integration test (`fixtures/minispring` committed into a temporary repo): a sync enqueues the index, the index ends READY, the temporary checkout is gone, `CodeFacts` answers for the head.
- Interrupted run marked failed at start-up, pruning keeps the keep-set, a failed index leaves the previous READY facts.
- No test needs the network or a netspring clone.

**Checks:** `CI=true ./gradlew :workflows:check :app:check`, `bin/check`, `bin/check-ownership WF-4`.
