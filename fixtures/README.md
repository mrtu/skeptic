# Skeptic Test Fixtures

Shared fixtures for testing Skeptic modules. Everything here is deterministic and requires no network access, `gh`, `linear`, or `claude`.

## Directory structure

```
fixtures/
  git/              Deterministic repository builder
  review-files/     Synthetic review files for parser/linter tests
  minispring/       Small Java project mimicking netspring quirks
  gh/               Synthetic GitHub API payloads for pr_context.sh --fixture
  fake-claude/      Fake claude executable for runner tests
  overlay/          Synthetic overlay checkout
  verify.sh         Run all fixture verification checks
```

## Usage

### Repository builder

```bash
fixtures/git/make-repo.sh <target-dir>
```

Creates a deterministic repository with:
- Master branch with 3 commits
- PR 101 with base and head (edits, adds, renames, deletes, binary, no-newline file)
- PR 102 stacked on PR 101
- Re-review head (PR 101 + 1 commit)
- Rebase-only head (PR 101 rebased onto newer master)
- GitHub-style refs (refs/pull/101/head, refs/pull/102/head)

Output: `<target-dir>/manifest.json` mapping logical names to SHAs.

Determinism: Fixed author/committer names, emails, timestamps. SHAs are identical across runs.

### Review files

Located in `review-files/` with a `manifest.json` listing each file, its lint arguments, and expected pass/fail status.

Variants:
- `NO-ISSUE_pr_101_review.md` - Initial review (passes lint)
- `NO-ISSUE_pr_101_rereview.md` - Re-review with all 5 dispositions (passes)
- `NO-ISSUE_pr_102_severity_change.md` - Severity change in log (passes)
- `FAIL_*.md` - Files that intentionally fail specific lint rules

Lint with:
```bash
python3 /path/to/review_lint.py <file> --pr <N> --skill-version 2026-09-09 [--no-previous]
```

### Minispring

A small Java 21 project under `minispring/` with:
- Packages not matching directories (e.g., `io.example.polymon.*` under `polymon/`)
- Third-party stubs under `third_party_stubs/`
- Entry points: GraphQL Query/Mutation, REST, servlet filter, Flyway migration
- Reference to generated Immutable type (does not compile, listed in expected.json)

Compile:
```bash
cd fixtures/minispring
javac --release 21 -d out -sourcepath . \
  $(find . -name "*.java" ! -path "*/polymon/model/Experiment.java")
```

See `minispring/README.md` and `expected.json` for entry points and call edges.

### GH payloads

Synthetic payloads for pr_context.sh in `gh/pr101/`:
- `pr.json` - PR details
- `git.json` - Merge base and head timestamp
- `prs_*.json` - Stack walk results
- `threads.json` - Review threads

Use with:
```bash
cd <repo built by make-repo.sh>
pr_context.sh 101 --fixture fixtures/gh/pr101 --markdown
```

### Fake claude

Executable at `fake-claude/claude` that emulates `claude -p ... --output-format stream-json`.

Reads `FAKE_CLAUDE_SCENARIO` (directory) containing:
- `scenario.json` - exit code, review file name, optional canary flag
- `trace.jsonl` - Stream-json events (delay field stripped before output)
- `review.md` - Optional review file copied to `$REVIEWS_DIR`

Logs argv and env to `$FAKE_CLAUDE_LOG` if set. Handles SIGTERM for cancellation tests.

Scenarios:
- `success` - Successful review
- `not-a-pr` - Invalid PR error
- More scenarios (mcp-missing, wrong-skill, lint-fail, budget-exceeded, crash, denials, canary-breach) to be added

Use:
```bash
export FAKE_CLAUDE_SCENARIO=fixtures/fake-claude/scenarios/success
export REVIEWS_DIR=/tmp/reviews
fixtures/fake-claude/claude -p "/code-review 101"
```

**Note:** Traces are SYNTHETIC. Spike S5 will replace them with real recordings.

### Overlay

Minimal overlay checkout in `overlay/` with:
- `.ai/index.json` - Symbol documentation
- `meta.json` - Module metadata
- `deps.json`, `findings.json`, `surfaces.json` - Empty or minimal
- `global-index.yaml` - Module list

Fictional content about the minispring project.

## Verification

Run all checks:
```bash
fixtures/verify.sh
```

Checks:
1. Repository determinism (rebuild and compare manifest)
2. Minispring compilation
3. Review file linting per manifest
4. pr_context.sh with fixture payloads
5. fake-claude scenario exit codes

Exit 0 if all pass, non-zero on any failure.

## Notes

- No network access required
- Read-only use of skill scripts and review_lint.py
- Real review files are NEVER copied - all content is fictional
- Fixture mode in pr_context.sh must not call `gh` or touch the network
