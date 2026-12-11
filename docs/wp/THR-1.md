---
id: THR-1
milestone: THR
depends: []
module: findings
owns:
  - "modules/findings/**"
  - "fixtures/findings/**"
sec: false
status: ready
---

**Goal:** the append-only event log per finding (`docs/design/finding-threads.md` §4): every change to a finding, from every source, recorded in the change's own transaction with actor, operation, reason, head, before and after, and a database-level guarantee that a change path which forgets to say who made it is caught by the tests. Starts after the coordinator's THR contract commit (§10), in parallel with THR-3.

**Read:** `docs/design/finding-threads.md` (all, §4 closely), DESIGN §7.7-7.8 and §12, IMPLEMENTATION §2-5 and §8, `modules/findings/README.md` (merge, submissions, drafts, pending edits, export, recovery), `findings.edits` (`PendingEdits`, `ClosedEdit`, `EditState`), `FindingMerger`, `findings.export` (`Exporter`, `ExportBackups`), the migrations V1 to V11, `store`'s data source (one connection, WAL), `CLAUDE.md`.

**Consumes (do not edit):** `core` (`FindingKey`, `JobId`, `CommitSha`, `UlidGenerator`, `Clock`), `store`, `reviewfile`, the contract's `FindingEvent`, `Actor` and `FindingSnapshot` schemas.

**Deliver:**

- **Spike first (half a day, a test that stays):** on the project's sqlite-jdbc, prove that an `AFTER UPDATE` trigger on a main-schema table can read a row another statement of the same transaction wrote to `finding_event_scope`, and that `json_object` and `json_extract` are available. If either fails, build the fallback of §4.1 (one internal writer, plus a source test that fails on SQL touching the watched tables outside it) and say so in the report.
- **Migration V12:** `finding_event` (id ULID, finding key, PR, seq per finding, at, actor kind and id, operation, reason, head, before JSON, after JSON, refs JSON, backfilled), `finding_change` (scope id or null, table, finding key, op, old and new JSON), `finding_event_scope` (one row while a scope is open), indexes by (finding, seq) and (PR, at). Triggers on `finding`, `finding_anchor`, `pending_edit`, `disposition` and `finding_submission`. `thread_message` gets its triggers in THR-2. Old and new values capped so a row never exceeds 16 KiB of JSON.
- **`findings.events`:** `Actor` (`USER`, `ASK_JOB`, `REVIEW_JOB`, `EXPORT_JOB`, `CARRY_JOB`, `SYSTEM`, `UNATTRIBUTED`, with an id), `EventOperation` (the table in §4.2, `FILE_RESTORED` included for THR-8), `FindingSnapshot`, `FindingEvent`, and `FindingEvents` (`of(key, before, limit)`, `ofPr(pr, before, limit, filter)`, newest first, paged by id).
- **`EventScope`** (internal): opened by every public mutating method of the module in its transaction, writing the scope row, closed before commit, folding the scope's `finding_change` rows into one `finding_event` per finding touched, with `before` from the first change and `after` from the finding's state at close. Attribute every existing path: submission (draft created), merge and `remergePromoted`, anchor carry (`REANCHORED`), carry forward's merge, every `PendingEdits` method, export (`EXPORTED`, `LAPSED`, `ID_ASSIGNED`), recovery (`Exporter.recover`), `discardDrafts`, undo. Methods with no actor argument attribute `SYSTEM` with their operation. Add actor-taking overloads where the caller has one, and a merge overload that takes the operation (for THR-8's restore), keeping the old signatures.
- **Unattributed changes:** a sweep at scope close and on read folds orphan `finding_change` rows into `UNATTRIBUTED` events, logged as a warning.
- **Completeness tests (test fixtures, for THR-4 and THR-5 to install):** `NoUnattributedEvents`, a JUnit 5 extension that fails a test leaving any `UNATTRIBUTED` event in its database, auto-registered for this module's tests. `EventCoverageTest`: every findings table with a finding key column has the three triggers or an allow-list entry with a reason (`review_draft` is one: the draft is not finding state).
- **Backfill** in the migration's Java step or at first start, idempotent: `BACKFILLED` events from each finding's first submission or merge, each pending edit's creation and closing, each merged disposition, `before` empty.
- README section "History (THR-1)".

**Acceptance:**

- For each path in Deliver, a test that runs it on a fixture PR and asserts the event's operation, actor, before and after: a review merge changing title and severity, a merge closing a finding (Fixed), a carried anchor moved and one lost, a human add then export (`ID_ASSIGNED`), void then export, an edit lapsing in an export, undo, replace, a discarded draft, a recovered export.
- A test that updates `finding` with raw SQL outside any scope fails under `NoUnattributedEvents` (a negative control, run with the extension's failure asserted), and the same change inside a scope passes.
- `EventCoverageTest` fails when a test migration adds a table with a `finding_key` column and no triggers.
- One scope touching three findings writes three events in one transaction, and a rolled-back transaction leaves no event and no change row.
- Backfill run twice writes each event once.
- Every module test passes with `NoUnattributedEvents` installed.

**Out of scope:** threads and proposals (THR-2), the API (THR-5), any UI.

**Checks:** `bin/build-slot env CI=true ./gradlew :findings:check`, `bin/build-slot bin/check`, `bin/check-ownership THR-1`.

**Report:** what was built, the spike's answer, deviations from the design, contract change requests, follow-ups.
