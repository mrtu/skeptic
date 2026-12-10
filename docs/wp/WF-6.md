---
id: WF-6
milestone: M4
depends: [OVL-2, WF-2, WF-4, APP-7]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/overlay/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/overlay/**"
  - "modules/workflows/src/test/resources/overlay/**"
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/index/IndexPruner.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/index/IndexPruner*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/OverlayApplyWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/OverlayApply*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "fixtures/workflows/overlay/**"
sec: true
status: todo
---

**Goal:** the `overlay-apply` job and the automatic import of overlay findings at the end of a successful review (DESIGN §5.1, §7.7 step 7, §10). It runs OVL-2's applier, which writes to the overlay checkout and commits to `repo-overlays`, so it is security-sensitive.

**Read:** DESIGN §5, §7.7, §10, §14, IMPLEMENTATION §2-5 and §8, the `workflows` README (review, export's wrapper pattern, index pruning), the `overlay` README (OVL-2's `Proposals` and `OverlayApplier`), `ReviewHandler` (the comment where overlay findings stay queued), `ReviewWiring` and `ExportWiring.ReviewExport.wrap`, APP-7's `OverlayWiring` beans, `CLAUDE.md`.

**Consumes (do not edit):** `overlay`, `jobs`, `review.ReviewHandler`, `core` ports, APP-7's `OverlayWiring`.

**Coordinator grants:** in `ReviewWiring`, only wrapping the registered review handler with your after-review step (next to the export wrap). In `IndexPruner`, only keeping the overlay commit (DESIGN §12: pruning keeps the overlay commit), through its `Ports` additively.

**Deliver:**
- `OverlayApplyHandler` for `JobType.OVERLAY_APPLY`, deterministic, params validated (`{"proposals": [...]}`, `{"findingsOf": "<job id>", "pr": N}` or `{"pushOnly": true}`, anything else `INVALID_PARAMS`). Runs `OverlayApplier` and records each proposal's outcome and the applied commit as events and stage payloads. A dirty tree ends `NEEDS_ATTENTION` with a reason that says the changes are in the checkout only and how to push later. Approve in the API enqueues it, so a burst of approvals is deduplicated into one run.
- Findings at review end: a wrapper (`overlay.OverlayAfterReview.wrap(handler)`) that, when a review ends `SUCCEEDED`, enqueues an `OVERLAY_APPLY` for that job's queued overlay findings. Never on any other ending. The review's own outcome is unchanged whatever the import does.
- Overlay commit: enqueue an `INDEX` of the overlay commit at start-up when it is not `READY`, so flow proposals can be validated, and keep it from pruning.
- `OverlayApplyWiring` registers the handler and the wrapper, using APP-7's overlay beans.

**Acceptance:**
- Integration tests against temporary overlay trees (OVL-2's fixtures, `OVERLAY_CHECKOUT_BASE`, fake `overlay` and `g_commit`): approved proposals applied, pushed and committed, findings imported once after a successful fake-claude review and never after a failed or cancelled one, a dirty tree deferring push then `pushOnly` completing, a restart after the apply stage not applying twice.
- Parameters fuzzed: unknown keys, wrong types and a job id of another PR are refused.
- The pruner keeps the overlay commit.

**Out of scope:** endpoints (APP-7), validators (OVL-2), triage, verify (Phase 5).

**Checks:** `CI=true ./gradlew :workflows:check :app:check`, `bin/check`, `bin/check-ownership WF-6`. A second review by a fresh agent with the diff and DESIGN §14 before merge.
