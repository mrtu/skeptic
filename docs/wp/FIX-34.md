---
id: FIX-34
milestone: THR
depends: []
module: findings, reviewfile, mcp
owns:
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/export/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/FileText.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/edits/SqliteRollbacks.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/edits/HumanText*.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/events/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/rollback/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/events/**"
  - "modules/findings/src/main/resources/db/findings/V15__*.sql"
  - "modules/findings/src/testFixtures/**"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Export*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Rollback*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Reopen*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Event*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Lint*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Merge*.java"
  - "modules/reviewfile/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/submit/SubmitFindingHandler.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/**/SubmitFinding*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/AppTestSupport*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/NoUnattributed*.java"
  - "contracts/mcp-tools.json"
  - "contracts/CHANGELOG.md"
  - "fixtures/review-files/**"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/events/BackfillTest.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/submit/UntrustedTextTest.java"
sec: true
status: ready
---

**Goal:** the reopen, rollback and history findings of `docs/reviews/waveTHR-review-fable.md`: T2-1, T2-2, T2-3, T2-4, T2-6, T2-8 (decide and document), T1-1, T1-2, T1-3, T5-1 and X-2. Text that the user didn't type (rollback, reopen) never reaches the review file unchecked or stripped. The reviewer's scratch tests (`ScratchRollbackAnchorTest`, `ScratchReopenSectionTest`, `ScratchUnattributedProbe` in `/tmp/skeptic-thr-review`) are regression tests: rewrite them into your owned paths.

**Deliver (each with a test that fails without it):**
- **T2-1:** a reopen goes under the section of the id's letter. Add R014 to `DocumentedRulesLint`, with a probe case with a changed severity.
- **T2-2:** store and hash the block's raw text (`file_text_json` keeps it, `file_block_hash` hashes it) and re-insert it verbatim on reopen and `reopenAsNew`. Until a block has raw text, list the loss as an approximation in the plan.
- **T2-3 and X-2:** one shared inverse-edit writer for rollback and reopen, with the `HumanText` line, marker, id and length checks. `FieldEditor.replace` refuses line breaks. Add a no-line-break pattern to `submit_finding`'s title in `mcp-tools.json` and its handler, with a CHANGELOG row.
- **T2-4:** a rollback re-maps the target anchor to the current head before comparing, and plans no step when it lands where the anchor is.
- **T2-6:** lapse proposals on the export's own closes and when a draft is deleted, and lapse a pending void when a reopen is exported. FIX-33 owns `ProposalLapses` and `SqlitePendingEdits`: use the method it exposes, coordinated through your reports. If you need it before FIX-33 lands, report it.
- **T1-1:** `INSERT OR REPLACE` cannot rewrite `finding_event` or `thread_message`. Use `PRAGMA recursive_triggers = ON` on the connection, or `BEFORE INSERT` triggers in V15.
- **T1-2:** snapshots hold related anchors, or the event says what it changed that the snapshot doesn't hold. Truncated text is never restored.
- **T1-3:** a backfilled `CREATED` is dated from the key's ULID.
- **T5-1:** `NoUnattributedEvents` guards the app suite through the Spring context's `DataSource`.

**Parallel:** FIX-33 (ask, proposals, the app's finding endpoints) and FIX-35 (frontend) run in parallel, as do AI-9 (ai, mcp.auth, app/mcp, JobQueue, Meta) and APP-7 (app overlay, mcp `submit/Overlay*`). Don't touch their files. Resolve CHANGELOG and mcp-tools conflicts by keeping both sides.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-34`.
