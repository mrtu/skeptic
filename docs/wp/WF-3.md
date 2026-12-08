---
id: WF-3
milestone: M2
depends: [FIN-3, JOB-1, WF-2]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/export/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/export/**"
  - "modules/workflows/src/test/resources/export/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ExportWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ExportWiring*.java"
  - "fixtures/workflows/export/**"
sec: false
status: ready
---

**Goal:** the `export` job (DESIGN §5.1, §7.8): run FIN-3's exporter as a deterministic job under the per-PR writer lock, and export pending edits before a re-review so the agent sees the user's decisions in the file.

**Read:** DESIGN §5, §7.7, §7.8, IMPLEMENTATION §2-5 and §8, the READMEs of `findings` (FIN-3's `Exporter`, `PendingEdits`, `ExportResult`), `jobs` (`JobHandler`, `JobOutcomeException`, the PR writer lock for `review` and `export`), `workflows` (the review handler and its reason codes), `docs/wp/FIN-3.md` and its tracker row, `CLAUDE.md`.

**Consumes (do not edit):** `findings` public API, `jobs`, `reviewfile`, the review handler (`workflows.review`: ask in your report if it needs a hook, FIX-12 and others may touch nearby code).

**Deliver:**
- `ExportHandler` for `JobType.EXPORT`: runs the exporter for the PR's review file (the reviews directory from settings), maps each `ExportResult` to a job ending (succeeded, needs-attention for `LintFailed` or `Conflict` with the reason, a clear failure for `Refused`, succeeded with "nothing pending"), emits progress events.
- Export before a re-review (DESIGN §7.8 step 2): when a review job starts for a PR with pending edits, an export runs first under the same lock. Choose between the review handler calling the exporter or the API enqueueing export then review, justify it, and keep the per-PR lock rules of DESIGN §5.3.
- `ExportWiring` registering the handler with the queue, using the app's exporter bean (APP-3 creates one shared exporter: use it, don't build a second).

**Acceptance:**
- Integration test on the fixture repo: record edits, run the export job, the review file changes as expected and lints clean (tag `skill` for the real lint; `human pass` waits for SKL-2, so assert through the documented rules until then), the edits are marked exported.
- A manual-style re-review after the export (a `fake-claude` review run) sees the exported file as `previous.md`.
- Lock: an export and a review of the same PR never run at once. Needs-attention and refusal paths each have a test.

**Checks:** `CI=true ./gradlew :workflows:check :app:check`, `bin/check`, `bin/check-ownership WF-3`.
