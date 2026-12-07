---
id: FIN-2
milestone: M2
depends: [FIN-1, GIT-2]
module: findings
owns:
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/anchors/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/anchors/**"
  - "modules/findings/src/test/resources/anchors/**"
  - "fixtures/findings/**"
sec: false
status: ready
---

**Goal:** anchors for findings that come only from the review file (DESIGN §7.7 step 5, "In file only"), and remapping of every anchor to a new head.

**Read:** DESIGN §4, §7.7, §7.8, §9, IMPLEMENTATION §2-5 and §8, `modules/findings/README.md`, `modules/git/README.md` (`LineMapper`, `DiffSource`), `modules/reviewfile/README.md` (the `Where` field in the typed view), `CLAUDE.md`.

**Consumes (do not edit):** `core.git` (`LineMapper`, `DiffSource`, `GitObjects`), `reviewfile` view, `core.finding`. Do not edit `SqliteFindings` or `FindingMergerImpl` (FIX-11 changes them in parallel): expose your logic as a public service the merger calls, and say in your report where the merger should call it.

**Deliver:**
- `Where` parsing to anchors: `path:line`, `path:start-end`, several locations, a bare basename resolved within the PR's changed files (ambiguous names reported, never guessed).
- Carried-forward findings anchored at the head of the log entry where their block last changed, then remapped to the current head through `LineMapper`.
- Remapping of all anchors of a PR from an old head to a new one, with each anchor marked mapped, moved, or lost.

**Acceptance:**
- Unit cases for each `Where` form, basename resolution (unique, ambiguous, absent), carry-forward, and remapping (unchanged, shifted, deleted, renamed file).
- A `corpus`-tagged test that reports the resolution rate over the user's real review files (read in place, counts only in the output, never copied).

**Checks:** `CI=true ./gradlew :findings:check`, `CI=true ./gradlew :findings:corpusTest`, `bin/check`, `bin/check-ownership FIN-2`.
