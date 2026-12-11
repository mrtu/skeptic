---
id: FIX-35
milestone: THR
depends: []
module: frontend
owns:
  - "frontend/src/features/thread/**"
  - "frontend/src/features/history/**"
  - "frontend/src/features/edits/**"
  - "frontend/src/features/workspace/components/FindingsPane.tsx"
  - "frontend/src/features/workspace/components/FindingsPane.test.tsx"
  - "frontend/src/features/diff/components/FocusedDiff.tsx"
  - "frontend/src/features/diff/components/FocusedDiff.test.tsx"
  - "frontend/src/features/diff/components/DiffWorkspace.tsx"
  - "frontend/src/features/diff/components/DiffWorkspace.test.tsx"
  - "frontend/src/features/workspace/PrWorkspace.tsx"
  - "frontend/src/ui/bootstrap.tsx"
  - "frontend/src/mocks/threads.ts"
  - "frontend/src/mocks/activity.ts"
  - "frontend/e2e/thread*.spec.ts"
  - "frontend/e2e/history*.spec.ts"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/HistoryJson.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/HistoryController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**/History*Test.java"
sec: false
status: ready
---

**Goal:** the frontend findings of `docs/reviews/waveTHR-review-fable.md`: **T6-1** (high), T6-2 to T6-9, **T7-1** to T7-6, F31-1 and F31-2, plus T5-3 and the served side of T7-2. The most likely daily accident is state that outlives its finding.

**Deliver (each with a test that fails without it):**
- **T6-1 and T7-1:** key `FindingDetail`, the timeline and the rollback dialog by finding key. A draft message, an edit form or a void reason never follows the selection to another finding. **T6-3:** drafts are kept per finding key outside the composer, so they survive tab switches and Escape.
- **T6-2:** on `REOPEN_NEEDS_NEW_ID`, the proposal card offers "Re-add as a new finding", built from the reopen payload, or from the server's `reopenAsNew` if one call serves it, never from a closed finding's empty body.
- **T6-4:** reveal by lines when an anchor has no zone. **F31-1:** the focused editor expands hidden unchanged regions (`showInHiddenAreas`), and a zone with no box isn't counted as landed. **F31-2:** the user's own wheel, key or pointer input ends a pending reveal.
- **T6-5:** `networkMode: 'always'` for mutations. **T6-6:** invalidate the findings when a reply ends, at pane level. **T6-7:** cards ignore `readOnly`, and keep Reject when blocked. **T6-8:** `describePendingEdit` reveals invisible characters.
- **T7-2:** on real data the timeline says what an edit did. Serve the edit's kind and payload on edit events (`HistoryJson`) and render them, and mark these events `revertible` only when that is true. **T7-3:** label `USER` as "you". **T7-4:** edit and thread mutations invalidate history. **T7-5:** fix the rollback dialog's wording cases. **T7-6:** remove the e2e skip guard.
- **T5-3:** give log-only activity keys the entry's ordinal.
- **T6-9 and X-1:** make the thread and activity mocks match the app: record real responses from the app's API tests, or check the mocks against the contract and the app's JSON writers.

**Parallel:** FIX-33 and FIX-34 run in the backend, as do AI-9 and APP-7. Don't touch their files.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-35`.
