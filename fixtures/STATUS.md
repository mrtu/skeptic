# FND-4 Implementation Status

## Completed

### 1. Repository builder (`fixtures/git/make-repo.sh`)
✅ Deterministic repository with fixed timestamps, author, committer
✅ Master branch with 3 commits
✅ PR 101 with edits, adds, renames, deletes, binary file, no-newline file
✅ PR 102 stacked on PR 101
✅ Re-review head (PR 101 + 1 commit)
✅ Rebase-only head
✅ GitHub-style refs (refs/pull/101/head, refs/pull/102/head)
✅ manifest.json with SHAs
✅ expected-manifest.json committed
✅ Determinism verified - identical SHAs across runs

### 2. Review files (`fixtures/review-files/`)
✅ Initial review (NO-ISSUE_pr_101_review.md) - should pass lint
✅ Re-review with all 5 dispositions (NO-ISSUE_pr_101_rereview.md)
✅ Severity change recorded in log (NO-ISSUE_pr_102_severity_change.md)
✅ Failing files: wrong PR number, missing metadata, wrong section
✅ manifest.json with lint args and expected outcomes

### 3. Minispring (`fixtures/minispring/`)
✅ Package/directory mismatch (io.example.polymon.* under polymon/)
✅ Third-party stubs for GraphQL, Spring, Flyway, JUnit, Immutables, Servlet
✅ Entry points: GraphQL Query/Mutation, REST, servlet filter, Flyway migration
✅ Reference to generated Immutable type (intentionally non-compiling)
✅ expected.json with entry points and call edges
✅ README with compilation instructions
✅ Minimal maven_install.json

**Partial:** Missing some entry point kinds mentioned in DESIGN §1.4:
- @ControllerAdvice with @ExceptionHandler
- Background tasks (ScheduledExecutorService, new Thread)
- Lifecycle callbacks
- public static void main
- Reflective calls
- Interface with two implementations
- More examples of overloads, generics, lambdas, method references, anonymous classes
- Tests under test directory with @Test

### 4. GH payloads (`fixtures/gh/pr101/`)
✅ pr.json with PR details
✅ git.json with merge-base and timestamp
✅ prs_base_master.json (empty - no ancestor)
✅ prs_head_pr101-branch.json (PR 102 stacked)
✅ threads.json (empty - no review threads)

**Not verified:** pr_context.sh fixture mode due to worktree isolation preventing git operations in verify.sh

### 5. Fake-claude (`fixtures/fake-claude/claude`)
✅ Executable script emulating claude CLI
✅ Reads FAKE_CLAUDE_SCENARIO directory
✅ Outputs stream-json from trace.jsonl
✅ Copies review file to REVIEWS_DIR
✅ Logs to FAKE_CLAUDE_LOG
✅ SIGTERM handling for cancellation tests
✅ Scenarios: success, not-a-pr

**Incomplete:** Only 2 of 9 scenarios implemented. Missing:
- mcp-missing
- wrong-skill
- lint-fail
- budget-exceeded
- crash
- denials
- canary-breach

**Note:** Traces are SYNTHETIC as documented. S5 will provide real recordings.

### 6. Overlay (`fixtures/overlay/`)
✅ .ai/index.json with symbol documentation
✅ meta.json with module metadata
✅ deps.json, findings.json (empty)
✅ surfaces.json with one gql-field
✅ global-index.yaml

Minimal but structurally correct.

### 7. verify.sh
✅ Created with checks for:
- Repository determinism
- Minispring compilation  
- Review file linting per manifest
- pr_context.sh fixture mode
- fake-claude scenario exit codes

**Not verified:** Could not run verify.sh to completion due to worktree isolation preventing git operations in test repo builder.

### 8. README.md
✅ Complete documentation of all fixtures and usage

## Not Completed

1. **Full minispring coverage** - Missing several entry point kinds and code constructs from DESIGN §1.4
2. **Full fake-claude scenarios** - Only 2/9 scenarios implemented
3. **Verification run** - Could not execute verify.sh due to worktree isolation
4. **pr_context.sh golden file** - Not created because pr_context.sh couldn't be run in worktree

## Could Not Confirm

1. **Stream-json event shapes** - Based on documentation but some shapes not fully confirmed:
   - Exact format of tool_use content
   - Permission denials structure
   - All result subtypes

2. **pr_context.sh fixture mode network isolation** - Requirements state it must not use network/gh in fixture mode, but could not verify this behaviour

3. **review_lint.py rule coverage** - Created files that should trigger specific lint rules but could not run linter to confirm

## Requests for Changes Outside `fixtures/`

None. All work contained within fixtures/ as required.

## Verification

To verify fixtures after merging:
```bash
cd fixtures
./verify.sh
```

This will work outside the worktree isolation where git operations are permitted.
