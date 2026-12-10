---
id: FIX-26
milestone: M4
depends: [ANA-1, OVL-1]
module: analyse
owns:
  - "modules/analyse/**"
  - "modules/overlay/**"
  - "fixtures/overlay/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryOverlay.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/OverlayQueryContract.java"
sec: true
status: ready
---

**Goal:** the ANA-1 and OVL-1 findings of `docs/reviews/waveUXa-review-fable.md`, before ANA-2 and APP-7 consume them.

**Read:** that review (sections ANA-1 and OVL-1, and X-2 for `overlay` `Text`), the ANA-1 and OVL-1 briefs, the `analyse` and `overlay` READMEs, DESIGN §6.3, §9.3, §9.6, §10, `CLAUDE.md`. Never read the user's real overlay repository: use `fixtures/overlay`. FIX-24 and FIX-25 run in parallel.

**Deliver (each with a failing test first):**
- **ANA-1:** ANA1-1 to ANA1-6 (medium: more than one symbol may own a line, overloads touched by one hunk are paired by content, not id order, an empty "equal body" never pairs unrelated symbols, a READY index that skipped the file never reads as removed or added symbols, a hunk outside every declaration touches its file or type, no quadratic time in one hunk inside the snapshot) and ANA1-7 to ANA1-10.
- **OVL-1:** OVL1-1 (high once wired: the evidence regex is linear, input is cut before it runs, and nothing heavy runs under the reader's lock), OVL1-2 (a total bound across files and modules, and modules naming one directory), OVL1-3 (a long symbol id never overflows the stack), OVL1-4 (staleness per module's own `sourceHash`), and OVL1-5 to OVL1-11.

**Acceptance:** each item has a test that fails without the fix, including a timing-bounded test for OVL1-1 and ANA1-6. `bin/build-slot bin/check` green.

**Checks:** `bin/build-slot ./gradlew :analyse:check :overlay:check`, `bin/build-slot bin/check`, `bin/check-ownership FIX-26`.
