---
id: FIX-22
milestone: M3
depends: [FIX-19, FIX-20, FIX-21]
module: app
owns:
  - "modules/findings/**"
  - "modules/jobs/**"
  - "modules/index/**"
  - "modules/graph/**"
  - "modules/git/**"
  - "modules/cli/**"
  - "modules/workflows/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/nav/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/nav/**"
  - "modules/mcp/README.md"
  - "modules/app/src/**"
  - "modules/app/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/code/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
  - "contracts/openapi.yaml"
  - "contracts/mcp-tools.json"
sec: true
status: ready
---

**Goal:** the backend findings of `docs/reviews/waveM3b-review-fable.md`, the last fix round before the M2 and M3 exit checks.

**Read:** that review, the FIX-19, FIX-20 and FIX-21 briefs, the READMEs of the modules you touch, DESIGN §5, §7.8, §9, §12, §13, `CLAUDE.md`. Nothing runs in parallel with you. FIX-23 (frontend) follows and renders what you change.

**Deliver (each with a failing test first):**
- **N19-1 (medium):** a submission from another job never reuses a live draft that has a pending edit: it gets a new row and the kept draft gives up the file id.
- **NX-1 (medium, backend):** more index readers than `mcp.max-concurrent-calls` (or a reserved share the tools cannot take), `/file` answers without the index state (state `UNKNOWN` or omitted, per the contract) when the index is busy rather than a 503, and the whole-commit diff takes its lock before opening the snapshot.
- **N19-2:** undoing the last pending edit of a draft whose submissions are all discarded deletes the draft.
- **N19-3:** `PrExport.run` and the review's start call the exporter's recovery before the "nothing pending" check.
- **N19-4:** keep the latest two recorded master tips that are `READY`, plus the one being indexed.
- **N19-5:** a test that an export queued after an index runs first when one worker frees.
- **N20-1:** `compile_errors` reads through the snapshot's connection, and a busy pool reports busy.
- **N20-2:** a deadline beside the interrupt check in long searches, ending `truncated`, and the three missed check points.
- **N20-3:** recorded entry points are kept ahead of tests found by annotation when a list is cut.
- **N20-4:** a position at the end of a name (exclusive end) resolves to that name when nothing starts there.
- **N20-5:** the job's condition uses the bound boolean (`on`, `yes`, `1` turn it on).
- **N20-6:** keep `index.log` on failure, under the data directory, bounded in size and count.
- **N20-7:** both harnesses close their git readers, and the two remaining pipe readers use platform threads.
- **N20-8:** tests pinning the nightly's `nextDue()` and the only-`MAIN` note.
- **N21-4:** an `INDEX` job needs a head some synced PR pinned (or one with an index run), and queued `INDEX` jobs are capped.
- **N21-5:** a test building the app's real gate bean that asserts `state().unknown()`.
- **NX-2:** one predicate for "navigation on" (absent means on, as served today) used by `McpWiring` and the addendum, with a test for the empty map.
- **NX-3:** a cancelled or interrupted index run does not count as failed for the scheduler, and skips are logged.
- **NX-4:** a prune and an index child never write `index.db` at once (serialise the prune with the index through the queue, or treat `SQLITE_BUSY` as not failed).
- **NC-1:** the fallback forwards `/dev/**` too, or the dev route is left out of production (say which).
- **Smaller:** `SubmissionSink` Javadoc, `InMemoryFindings` and `SubmissionSinkContract` know the pending-edit exception. `HumanPassProbe` catches any exception from `execute`. Prune old `export_attempt.staged` copies. `nightly-at` documented as UTC (or read in the system zone, say which). `@Order` on `CodeProblems`. `Problem.code` lists `INDEX_BUSY`, `Unavailable` declares `Retry-After`, `tests_for` names `index_busy`, `definition`'s description matches APP4-5. `referenced` uses `EXISTS`. `JdkProcessRunner` opens the stdout file after `buildProcess`. `INDEX` params in the contract are `{reindex}`, and `INDEX_BUSY` for a job beside another index is renamed (for example `INDEX_RUNNING`) so it is not confused with the busy read pool. `IndexProperties` named in the app README.

**Acceptance:** each item has a test that fails without the fix. `bin/check` green.

**Checks:** `CI=true ./gradlew check` for the modules you touch, `bin/check`, `bin/check-ownership FIX-22`.
