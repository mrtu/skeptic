---
id: RVF-1
milestone: M1
depends: [FND-4]
module: reviewfile
owns:
  - "modules/reviewfile/**"
sec: false
status: ready
---

**Goal:** a model, parser and writer for the skill's review files that round-trips every real file byte for byte, while giving typed access to metadata, findings, log entries and dispositions.

**Read:** DESIGN §1.1, §1.2, §7.7-7.8, IMPLEMENTATION §2-5 and §8, `modules/reviewfile/README.md`, `fixtures/review-files/README.md`, `CLAUDE.md`. The skill's format, read only: `~/.claude-optz/skills/code-review/SKILL.md`, its `references/` and `scripts/review_lint.py` (the grammar the linter enforces).

**Consumes (do not edit):** `core.model` (`Severity`, `FindingFileId`, `PrNumber`, `Disposition`, `Introduced`), `fixtures/review-files/`.

**Deliver:**

- **First commit, alone:** the model records in `dev.joao.skeptic.reviewfile` (`ReviewFile`, `Block`, `Metadata`, `FindingBlock`, `LogEntry`, `DispositionRow`, ...). FIN-1 starts from it, so keep it stable after this commit and report any change.
- Block parser: headings and their bodies as blocks, unknown sections and content kept verbatim, including trailing whitespace and line endings.
- Typed views over blocks: metadata, findings with ID, severity, title, `Where`, status, log entries per review, dispositions, verdict.
- Writer that renders the block list back to bytes.
- Parse problems as a result type with line numbers, never an exception for malformed input.

**Acceptance:**

- Every synthetic file in `fixtures/review-files/` round-trips byte-identical, and its typed views match an expected JSON next to it (add those under `fixtures/reviewfile/`).
- A `corpus`-tagged test round-trips every file under `SKEPTIC_CORPUS_DIR` (default the user's `pr-analysis`, read in place, about 215 files) and reports per-file failures. Never copy corpus files into the repo or into test output.
- Hostile content (headings inside code fences, CRLF, no final newline, unknown severities) parses without loss.

**Out of scope:** lint (RVF-2), editor operations (RVF-3), anchors (FIN-2).

**Checks:** `CI=true ./gradlew :reviewfile:check`, `bin/check`, `bin/check-ownership RVF-1`. Run the corpus test once with `./gradlew :reviewfile:corpusTest` (or the tag task) and report the numbers.

**Report:** what was built, corpus round-trip and view results, deviations from the design, contract change requests, follow-ups.
