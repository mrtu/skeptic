---
id: FIX-27
milestone: UX
depends: [FIX-24, FIX-25, FIX-26]
module: workflows
owns:
  - "modules/workflows/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/prs/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/**"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/internal/rundir/AddendumGenerator.java"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/rundir/RunSpec.java"
  - "modules/ai/src/test/java/dev/joao/skeptic/ai/rundir/Addendum*.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/overlay/OverlayNote.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryGit.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryOverlay.java"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/**"
  - "contracts/openapi.yaml"
  - "modules/app/src/test/resources/api/*.txt"
  - "fixtures/workflows/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/TraceText.java"
  - "modules/app/README.md"
sec: true
status: ready
---

**Goal:** the leftovers of the wave UXa fix round (FIX-24, FIX-25, FIX-26 reports), and the carry forward of a review with no finding ids now that the user's skill allows it.

**Read:** `docs/reviews/waveUXa-review-fable.md`, the FIX-24, FIX-25 and FIX-26 rows and the change log in `docs/WORK.md`, the `workflows`, `app` and `overlay` READMEs, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **R022 skill change (user, 2026-12-10):** the user's `review_lint.py` now accepts a newest log entry without a table when no id was ever raised. Turn `CarrySkillTest` (tag `skill`, real linter) round: a review with no finding id now carries forward and lints. Run `bin/build-slot ./gradlew :workflows:skillTest`.
- **UXC-1 in the app:** `ReviewStatuses` uses `RebaseVerdicts.forPair(pr, reviewedHead, head)` rather than `forHead`.
- **UX2-3 in the API and the addendum:** `SinceController` exposes per-list completeness (`SinceLastReview.Listed`: COMPLETE, CUT, UNREAD) in the contract (additive), and `AddendumGenerator` says plainly when a list was not read, rather than leaving the section out.
- **Exact history pairing:** the review, carry and export handlers emit the `review-log-entry` events (date, kind, sha, position) that FIX-25's history pairing reads, so pairing never falls back to a guess for new jobs.
- **OVL1-11:** `OverlayNote` gains a marker that a join was a by-name guess (from `SymbolOverlay.join()`), filled by the reader and the in-memory fake.
- **`InMemoryGit.resolve`** accepts the `^{commit}` suffix as real git does, and the overlay tests drop their proxy.
- **The shared cleaner:** the app's `TraceText` reuses FIX-24's `UntrustedText` once it is public, so the trace endpoint and the trace steps clean the same way.

**Acceptance:** each item has a test that fails without the fix. `bin/build-slot bin/check` green, the `skill` test green.

**Checks:** `bin/build-slot bin/check`, `bin/build-slot ./gradlew :workflows:skillTest`, `bin/check-ownership FIX-27`.
