---
id: RVF-3
milestone: M2
depends: [RVF-1, RVF-2]
module: reviewfile
owns:
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/edit/**"
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/internal/edit/**"
  - "modules/reviewfile/src/test/resources/edit/**"
  - "fixtures/review-files/edit/**"
sec: false
status: ready
---

**Goal:** editor operations on a parsed review file, so exports and human passes change only the blocks they target and the result lints clean.

**Read:** DESIGN §4, §7.7, §7.8, §7.9, IMPLEMENTATION §2-5 and §8, `modules/reviewfile/README.md` (parser, writer, view, lint), the skill's `SKILL.md` Review log section and `review_lint.py` rules in place (`~/.claude-optz/skills/code-review/`, never copy them), `fixtures/review-files/`, `CLAUDE.md`.

**Consumes (do not edit):** `reviewfile` public API (`ReviewFile`, `Block` types, `ReviewFileParser`, `ReviewFileWriter`, `lint.ReviewLint`), `core.finding` types.

**Deliver:** an `edit` API of pure operations from a `ReviewFile` to a new `ReviewFile`:
- append a Review log entry of kind `initial review`, `re-review` or `human pass`, with a row for every finding id (R022) and the disposition rules (R024, R025, R041)
- remove a finding block (a voided finding leaves Findings, DESIGN §7.8)
- insert a finding under its severity section, with the next free id for its letter
- change a finding's severity, keeping its id and section, recorded as a log row (R014)
- update status lines and metadata rows (`Reviewed at head`, `Base SHA`)

Unknown content is kept verbatim. The writer round-trip stays byte-identical for untouched blocks.

**Acceptance:**
- One test per operation, plus a diff test showing only the targeted blocks change.
- Each operation's output lints clean with the real `review_lint.py` (tag `skill`). `human pass` needs SKL-2 (pending the user's approval): until then, test it against the documented rules and mark the lint test for that kind `@Disabled("SKL-2")` with a reason.
- Fixtures are synthetic (`fixtures/review-files/edit/`), never copies of real review files.

**Checks:** `CI=true ./gradlew :reviewfile:check`, `CI=true ./gradlew :reviewfile:skillTest`, `bin/check`, `bin/check-ownership RVF-3`.
