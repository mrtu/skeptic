# Skeptic Test Fixtures

Shared deterministic fixtures for testing Skeptic modules. Everything here requires no network, gh, linear, or claude.

## Directory Structure

- **git/** - Deterministic repository builder (`make-repo.sh`) with manifest-driven SHA consistency
- **review-files/** - Synthetic review files covering all lint rules and edge cases  
- **minispring/** - Small Java 21 project with netspring patterns (GraphQL, REST, filters, migrations, overloads, generics, etc.)
- **gh/** - Synthetic GitHub API payloads for `pr_context.sh --fixture`
- **fake-claude/** - Fake claude executable for AI runner tests (stream-json scenarios)
- **overlay/** - Synthetic overlay checkout mirroring netspring `.ai/` structure
- **verify.sh** - Run all fixture verification checks (exits 0 on success)
- **generate-from-manifest.sh** - Regenerate GH payloads and overlay from git manifest

## Usage

### Repository Builder

```bash
fixtures/git/make-repo.sh <target-dir>
```

Creates deterministic repository (fixed author, dates, SHAs) with:
- Master branch with 4 commits
- PR 101 with base and head (edits, adds, renames, deletes, binary, no-newline, mode change, nested .md)
- PR 102 stacked on PR 101  
- Re-review and rebase-only heads
- GitHub-style refs (`refs/pull/101/head`)

Output: `<target-dir>/manifest.json` mapping logical names to SHAs.

**Single source of truth:** All GH payloads, review files, and overlay metadata are generated from `git/expected-manifest.json` via `generate-from-manifest.sh`.

### Review Files

Located in `review-files/` with `manifest.json` listing each file, lint args, and expected pass/fail status.

Variants:
- Initial reviews, re-reviews, severity changes, human pass, rebase-only
- Bare-basename Where, Blocker severity  
- Lint-failing files for each rule

Lint with:
```bash
python3 $SKEPTIC_SKILL_DIR/scripts/review_lint.py <file> --pr <N> --skill-version YYYY-MM-DD [--no-previous | --previous <file>]
```

### Minispring

Small Java 21 project under `minispring/` with every entry point kind from DESIGN §9.5:
- GraphQL wiring with `sync(this::m)` and factory fetchers
- REST `@RestController` and `@RestControllerAdvice`
- Servlet filter extending `OncePerRequestFilter`
- Flyway migration
- `@Scheduled`, `main`, `@PostConstruct`, `@Test`
- Interface dispatch, overloads, generics, nested types, lambdas, anonymous classes
- Immutables `@Value.Immutable` (references generated type, doesn't compile)

Compile:
```bash
cd fixtures/minispring
javac --release 21 -d out -sourcepath . \
  $(find . -name "*.java" ! -path "*/polymon/model/Experiment.java" ! -path "*/polymon/model/ImmutableExperiment.java")
```

See `expected.json` for entry points and call edges.

### GH Payloads

Synthetic payloads for `pr_context.sh --fixture` in `gh/pr101/`:
- pr.json, git.json, threads.json, checks.json, prs_stack_*.json

Use:
```bash
cd <repo built by make-repo.sh>
pr_context.sh 101 --fixture fixtures/gh/pr101 --markdown --reviews-dir /tmp
```

### Fake Claude

Executable at `fake-claude/claude` emulating `claude -p ... --output-format stream-json`.

Reads `$FAKE_CLAUDE_SCENARIO` (directory) containing:
- scenario.json - exit code, review file name, optional canary
- trace.jsonl - stream-json events (**PROVISIONAL shapes pending S5**)
- review.md - optional review file

Scenarios: success, resume, repair, with-skill-text, not-a-pr-failure, reviewed-at-head, budget-exceeded, canary-breach, crash, denials, lint-fail, mcp-missing, wrong-skill

Parses: `-p`, `--resume`, `--output-format`, `--max-budget-usd` (logs to `$FAKE_CLAUDE_ARGS_LOG`).

Handles SIGTERM promptly via background sleep.

### Overlay

Minimal overlay checkout in `overlay/.ai/` mirroring netspring structure:
- index.json - symbol documentation
- deps.json, surfaces.json, findings.json
- global-index.yaml - module list

Synthetic content matching minispring.

## Verification

```bash
fixtures/verify.sh
```

Checks:
1. Repository determinism (rebuild and compare manifest)
2. Minispring compilation  
3. Review file linting per manifest (with exact rule code comparison)
4. pr_context.sh with fixture payloads (normalized golden comparison)
5. fake-claude scenario exit codes
6. fake-claude success/review.md lints clean
7. SHA consistency across git manifest, GH payloads, review files, overlay
8. Inversion test (proves failure detection works)

Exits 0 if all pass, non-zero on failure.

## Notes

- **No network required** - all data is synthetic
- **Read-only skill scripts** - via `$SKEPTIC_SKILL_DIR` (default `~/.claude-optz/skills/code-review`)
- **Never copy real data** - all content is fictional
- **Provisional stream-json** - shapes in fake-claude traces will be replaced by S5 recordings
