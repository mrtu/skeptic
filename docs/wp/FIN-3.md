---
id: FIN-3
milestone: M2
depends: [FIN-1, FIN-2, RVF-3]
module: findings
owns:
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/edits/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/edits/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/export/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/export/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/AnchorRows.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/FindingsModule.java"
  - "modules/findings/src/main/resources/db/findings/V5__*.sql"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**"
  - "modules/findings/src/test/resources/edits/**"
  - "modules/findings/src/test/resources/export/**"
  - "modules/findings/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
  - "fixtures/findings/**"
sec: false
status: ready
---

**Goal:** human edits of findings and their export into the review file (DESIGN §7.8), and FIN-2's anchoring wired into the merger.

**Read:** DESIGN §4, §7.7, §7.8, §12, IMPLEMENTATION §2-5 and §8, the READMEs of `findings` (including FIN-2's anchors and FIX-11's draft rules), `reviewfile` (RVF-3's `edit` package: `ReviewFileEditor`, its operation order, `idsNeedingRows`, `nextFreeId`), the RVF-3, FIN-2 and FIX-11 rows of `docs/WORK.md`, `CLAUDE.md`.

**Coordinator grants:** additive changes to `core.finding` and its fake and contract.

**Deliver:**
- **Pending edits** stored in SQLite: accept a draft, void, change severity, edit title or body, add a finding at an anchor. Each edit is pending until exported, can be undone, and carries who and when.
- **Export** (`Exporter`): under the per-PR lock, reads the current review file, applies the pending edits through RVF-3's editor in its documented order, allocates new ids at write time, appends one `human pass` log entry with a row for every id, lints, then promotes with the byte check (FIN-1's `Promoter`). On success, marks the edits exported. On lint failure or a promotion conflict, nothing is written and the edits stay pending.
- **Lint-failing files are read-only:** export is refused with the lint errors, and edits stay pending for the next review (they reach the agent through `plan()` later).
- **Merger:** call FIN-2's `AnchorService` for file-only findings before the transaction (anchors marked derived, lost anchors kept with a status), and `remapAll` on a re-review.

**Acceptance:**
- One test per edit kind and per export outcome (success, lint failure, promotion conflict, nothing pending).
- Exported files lint clean with the real `review_lint.py` (tag `skill`). The `human pass` kind needs SKL-2, which waits for the user's approval: until then export as `human pass` in unit tests against the documented rules, mark the real-lint case `@Disabled("SKL-2")`, and also prove the same export lints clean as a `re-review`.
- New ids are unique under concurrent exports (lock test with latches).
- Merger tests: a file-only finding gets derived anchors, a lost anchor is kept and marked.

**Checks:** `CI=true ./gradlew :findings:check :findings:skillTest`, `bin/check`, `bin/check-ownership FIN-3`.
