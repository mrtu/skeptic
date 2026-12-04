---
id: RVF-2
milestone: M1
depends: [RVF-1]
module: reviewfile
owns:
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/lint/**"
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/internal/lint/**"
  - "modules/reviewfile/src/test/resources/lint/**"
sec: false
status: ready
---

**Goal:** a typed adapter over the skill's `review_lint.py`, so the review workflow can lint a staged file, feed failures to the repair turn and mark lint-failing files read-only.

**Read:** DESIGN §7.7 (steps 2 and 3), §7.8, §7.9 (skill edit 2, `human pass`), IMPLEMENTATION §2-5 and §8, `modules/reviewfile/README.md`, `fixtures/review-files/manifest.json`, `CLAUDE.md`. Read `~/.claude-optz/skills/code-review/scripts/review_lint.py` in place to learn its flags and JSON output. Never copy it or edit it.

**Consumes (do not edit):** `core.process` (`ProcessRunner`, `ProcessSpec`, `ProcessResult`), `core.model.PrNumber`, the RVF-1 public API, `fixtures/review-files/`.

**Fakes:** `ScriptedProcessRunner` for unit tests.

**Deliver:**

- `ReviewLint` in `dev.joao.skeptic.reviewfile.lint`: `lint(Path file, PrNumber pr, LocalDate skillVersion, Optional<Path> previous)` runs `python3 <skill>/scripts/review_lint.py <file> --pr N --skill-version V --json` with `--previous <path>` or `--no-previous`. Skill directory injected. Argv only, timeout, `ProcessRunner` only.
- `LintResult` record: passed, a list of `LintViolation` (rule ID, line when given, message), the raw output for the repair prompt, and a distinct outcome for "linter could not run" (missing python, non-JSON output, timeout) so callers never treat a broken linter as a pass.
- Parsing of the linter's JSON with Jackson, tolerant of unknown fields.

**Acceptance:**

- Unit tests with `ScriptedProcessRunner`: pass, fail with several rules, non-JSON output, non-zero exit with no JSON, timeout. Exact argv asserted for both `--previous` and `--no-previous`.
- A `skill`-tagged test runs the real linter over every entry in `fixtures/review-files/manifest.json` with its `lint_args` and asserts the expected pass or fail, and the expected rules where the manifest lists them.
- Note in your report any manifest entry whose expectation looks wrong rather than editing it.

**Out of scope:** repair prompts and job states (WF-2), export (FIN-3).

**Checks:** `CI=true ./gradlew :reviewfile:check`, `CI=true ./gradlew :reviewfile:skillTest`, `bin/check`, `bin/check-ownership RVF-2`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
