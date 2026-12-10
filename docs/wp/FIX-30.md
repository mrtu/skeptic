---
id: FIX-30
milestone: M4
depends: [FIX-26]
module: analyse
owns:
  - "modules/analyse/**"
  - "modules/overlay/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/OverlayQueryContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryOverlay.java"
  - "fixtures/overlay/**"
sec: false
status: ready
---

**Goal:** the analyse and overlay findings of `docs/reviews/waveUXb-review-fable.md` (section FIX-26), before ANA-2 and APP-7 build on them.

**Read:** that review, the FIX-26 brief, the `analyse` and `overlay` READMEs, DESIGN §6.3, §9.3, §9.6, `CLAUDE.md`. Never read the user's real overlay repository. FIX-28 and FIX-29 run in parallel.

**Deliver (each with a failing test first):**
- **F26-1 (medium once wired):** pairing indexes head candidates by type and name, and nested ranges are computed once per file, so change analysis is near linear in the symbols of a change. A timing-bounded test at 6,000 methods.
- **F26-2 (medium once wired):** members of a moved type pair by member id, never REMOVED plus ADDED.
- **F26-3:** a line inside a block comment counts as a comment. **F26-4:** shared lines (a record made public, enum constants with arguments) are attributed right, and the tests' fixtures are shaped as the index writes them.
- **F26-5:** `forSymbol` is not entries times findings, caps are per file as the README says (or the README says per entry), `OverlayNote.byName` has a contract case and the README describes it.

**Acceptance:** each item has a test that fails without the fix. `bin/build-slot bin/check` green.

**Checks:** `bin/build-slot ./gradlew :analyse:check :overlay:check`, `bin/build-slot bin/check`, `bin/check-ownership FIX-30`.
