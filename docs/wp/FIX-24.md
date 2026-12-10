---
id: FIX-24
milestone: UX
depends: [UX-1, UX-2, UX-4, FIX-22]
module: workflows
owns:
  - "modules/workflows/**"
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/internal/edit/**"
  - "modules/reviewfile/src/test/java/dev/joao/skeptic/reviewfile/edit/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/export/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/export/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/merge/**"
  - "modules/findings/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/review/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryRebaseVerdicts.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/RebaseVerdictsContract.java"
  - "fixtures/workflows/**"
  - "fixtures/jobs/trace-steps/**"
sec: true
status: ready
---

**Goal:** the workflows, review-file and export findings of `docs/reviews/waveUXa-review-fable.md` before UX-9 builds on carry forward, "since the last review" and the trace.

**Read:** that review (sections FIX-22 backend, UX-1, UX-2, UX-4, UX contract commit, Cross-cutting X-2), the UX-1, UX-2 and UX-4 briefs, `docs/UX.md` §3 and §4, the READMEs of `workflows`, `reviewfile`, `findings`, DESIGN §7.7-7.8, `CLAUDE.md`. FIX-25 (app API, jobs queue, git, draft store, index, graph, mcp) and FIX-26 (analyse, overlay) run in parallel.

**Deliver (each with a failing test first):**
- **UX-1:** UX1-1 (medium: a review with no finding id can be carried forward), UX1-2 (medium: the carry keeps a `Status` qualifier written without parentheses), UX1-3 (medium: a carry that exported first never overwrites or deletes the only backup of the file as it was), and UX1-4 to UX1-7. A test against the real linter, tagged `skill`, that a carried file lints.
- **UX-2:** UX2-1 (high: after a merge of the base branch into the PR, the file list is the PR's own change since the last review, not the base branch's), UX2-2 (medium: a review again at the same head lists no commits as "since"), UX2-3 (medium: what Skeptic could not read is said plainly to the agent, never "None." or "there are more"), UX2-4 (medium: an anchor git could not map is not reported as `CODE_CHANGED`).
- **UX-4:** UX4-1 and UX4-2 (medium: the live cost and tokens out are right, and usage does not restart from zero at each `claude` call while the result's cost does), and UX4-3 to UX4-7 except what needs `JobsController` (report those for FIX-25).
- **UXC-1:** `forHead` answers the verdict for the right (from, to) pair, not a newer one against another head.
- **F22 (findings and workflows parts):** F22-1 (medium: a file finding of the same id never takes a kept draft at the merge) and the other F22 items in `findings` or `workflows`.
- **X-2:** one shared untrusted-text cleaner for the trace and the addendum (`TraceText`, `UntrustedText`), so the rules are the same.
- **App changes you need:** list them in your report for FIX-25 (for example `NewJobs` or `EditsController` behaviour from UX1-x), do not edit `modules/app`.

**Acceptance:** each item has a test that fails without the fix. `bin/build-slot bin/check` green.

**Checks:** `bin/build-slot ./gradlew :workflows:check :reviewfile:check :findings:check :core:check`, `bin/build-slot bin/check`, `bin/check-ownership FIX-24`.
