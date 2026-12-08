---
id: FIX-12
milestone: M2
depends: [FIN-3, APP-3]
module: reviewfile
owns:
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/**"
  - "modules/reviewfile/src/test/**"
  - "modules/reviewfile/README.md"
  - "fixtures/review-files/edit/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/anchors/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/anchors/**"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/anchors/**"
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/cleanup/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/git/**"
  - "modules/cli/src/*/java/dev/joao/skeptic/cli/internal/JdkProcessRunner*.java"
  - "modules/cli/src/test/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/process/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/canary/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/canary/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/submit/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/submit/**"
sec: true
status: ready
---

**Goal:** the backend findings of `docs/reviews/waveM2a-review-fable.md` not already passed to FIN-3 and APP-3, and older leftovers. This part runs now. The frontend items (U3-*, U6-*, the form fields) wait for APP-3's contract and go in a later package: don't touch `frontend/`.

**Coordination:** FIN-3 (merger, edits, export in `findings`, `core.finding`), APP-3 (app API, contract, PR page) and IDX-1, GRF-1 run in parallel. Don't touch `FindingMergerImpl`, `findings/edits`, `findings/export`, `modules/app` or `contracts/`. Where a fix needs one of those, ask in your report.

**Read:** `docs/reviews/waveM2a-review-fable.md`, `docs/reviews/wave4-review-fable.md` (for the leftovers), the READMEs of the modules you touch, `CLAUDE.md`. Each finding first gets a failing test.

- **reviewfile:** R3-1 (current severity in `ReviewFileView`), R3-2 (PR number from the `PR` row), R3-3 (bounded id digits), R3-4 and R3-5 in the editor itself, R3-6 (removing a finding keeps trailing unknown text), R3-7 (Review log heading with a suffix), R3-8 (row disposition against the `Status` line), X-2 (`setVerdict`).
- **findings anchors:** N2-1 (loop instead of recursion in `WhereGrammar`, length and range caps), N2-2 to N2-4 inside `AnchorService` if FIN-3 only worked around them.
- **frontend (later package, not this one):** U3-1 ("Large diff not rendered" with the `tooLarge` flag, unmount far files), U3-2 (Monaco out of the entry bundle), U3-3 (TypeScript, CSS and HTML workers), U3-5 (collapse reset on a new head), U6-1 (act on `Problem.code`), U6-2 (one session-token path with one retry), U6-3 (keep following an interrupted export), `AddFindingForm` and the edit form on the skill's fields (X-1).
- **jobs and workflows:** F11-1 (discard drafts on a queued cancel and in the run cleanup: the "new review of the PR starts" path is in the review handler, ask for it in your report), F11-2 (don't discard a draft another resumable job shares), F11-3 (a canary that keeps timing out is recorded after the second time).
- **Earlier leftovers:** F7-3, F7-4, F8-1, F8-2, F9-3, X4-2, the `stdoutFile` cap, `PreflightCanary.run` taking any directory, `MainClone.fetch`'s unused parameter.
