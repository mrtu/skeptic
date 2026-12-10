---
id: FIX-29
milestone: UX
depends: [FIX-25, FIX-27]
module: app
owns:
  - "modules/app/**"
  - "modules/workflows/**"
  - "modules/findings/**"
  - "modules/reviewfile/**"
  - "modules/jobs/**"
  - "modules/git/**"
  - "modules/ai/README.md"
  - "contracts/openapi.yaml"
  - "fixtures/app/**"
  - "fixtures/workflows/**"
  - "fixtures/review-files/**"
sec: true
status: ready
---

**Goal:** the app and workflows findings of `docs/reviews/waveUXb-review-fable.md` (sections FIX-24 and FIX-27, FIX-25, the UX-7 and UX-9 server sides, and the drift).

**Read:** that review, the FIX-24, FIX-25, FIX-27 briefs, the `app`, `workflows`, `findings`, `reviewfile` READMEs, DESIGN §5, §7.7-7.8, §12, §13, the user's linter `~/.claude-optz/skills/code-review/scripts/review_lint.py` in place (read only, never copy, never edit), `CLAUDE.md`. FIX-28 (frontend) and FIX-30 (analyse, overlay) run in parallel.

**Deliver (each with a failing test first):**
- **F25-1 (medium):** a fence is honoured only when it closes before the next finding heading or level 2 heading, so an unclosed fence never swallows the rest of a file the linter passes. The review's fixture case becomes a test, and the reviewfile corpus round-trip stays byte-identical.
- **F25-2 (medium):** the draft's "untouched" comparison includes the pending edits, so a decision made after the first read reaches the draft.
- **U7-2 (server):** `JobDetail` carries whole-run counts (tool calls, files read, submissions by kind, turns, tokens, cost) so a finished run's header is right. **U7-5:** `JobDetail` sends `permissionDenials`. **U7-6:** finding counts for the queue are one grouped query, not every finding per PR.
- **U9-2 (server):** `ReviewStatus.lastRun` is the newest REVIEW or CARRY_FORWARD run, not an export.
- **F24-1:** a carry dates its pass the later of today and the head's own commit date, so R004 never fails it. **F24-2:** each commit record is bounded in bytes. **F24-3, F24-4:** `AnchorService` says why an anchor is lost, and a diff git cannot compute is not retried per finding under the PR lock. **F24-5:** tests pin the usage seed and the flush at `ReviewHandler.call`.
- **F25-3 to F25-7:** a resumable review behind a cancelled newer one is named, a missing or short `Base SHA` is `noSyncHelps`, `failsLint` survives a restart (persisted or recomputed), the trace endpoint applies the steps' redaction and `~` rule, a REVIEW without `head` is pinned when it starts, not when posted. The status never offers an action the handlers refuse (several review files, a verdict against another base).
- **Smaller:** a trace slice bounded by output, the five test gaps the review names, `UX5-6` 503 test, the 200-comment drop said plainly.
- **Drift:** the `findings` README describes the draft store, the `ai` README the since sections, and `docs/UX.md` drops `forHead` (report the DESIGN §5, §12, §13 additions for the coordinator).

**Acceptance:** each item has a test that fails without the fix. Contract tests green. `bin/build-slot bin/check` and `bin/build-slot ./gradlew :workflows:skillTest` green.

**Checks:** as above, `bin/check-ownership FIX-29`.
