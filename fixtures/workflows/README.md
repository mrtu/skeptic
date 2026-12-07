# workflows fixtures

Synthetic fixtures for the review handler tests (WF-2). Nothing here is a real review file or real skill.

- `claude` wraps `fixtures/fake-claude/claude`. With `FAKE_CLAUDE_RESUME_SCENARIO` a `--resume` call (repair, or
  resume after a budget stop) plays a second scenario. `FAKE_CLAUDE_CALLS` logs each call's argv as a JSON line.
  `FAKE_CLAUDE_GATE` holds a first call until a file exists (lock test). `FAKE_CLAUDE_TOUCH` writes to a file at the
  start of a first call (promotion conflict test).
- `skill/` stands in for the user's `code-review` skill: a `SKILL.md` with `Skill version: 2026-09-09` and a stub
  `scripts/review_lint.py` with the real script's arguments and JSON output. Its rules are in its docstring. It
  always adds warning `W900` naming the history flag it got (`--previous` or `--no-previous`).
- `scenarios/` adds fake-claude scenarios the shared set lacks. All write `NO-ISSUE_pr_101_review.md`:
  - `lint-bad`: a successful run whose review file has the right head and base but no Review log or Verdict, so it
    passes the head check and fails lint.
  - `denials`: the shared `denials` trace with a valid review file.
  - `slow`: the `success` scenario with a 60 second pause after the Bash call, for cancellation.
  - `tamper`: a valid review file with the marker `TAMPER-AFTER-RUN`, which makes the lint stub overwrite the file
    in `work/review` after the run, so a test can prove the snapshot is what gets promoted.

The review files of `success`, `repair` and `resume` name head `96c6d84...` and base `b04ea6a...`, the PR 101 head
and merge-base of `fixtures/git/make-repo.sh`, which the tests clone.
