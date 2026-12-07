# workflows fixtures

Synthetic fixtures for the review handler tests (WF-2, FIX-6). Nothing here is a real review file or real skill.

- `claude` wraps `fixtures/fake-claude/claude`. With `FAKE_CLAUDE_RESUME_SCENARIO` a `--resume` call (repair, or
  resume after a budget stop or an interruption) plays a second scenario. `FAKE_CLAUDE_CALLS` logs each call's argv
  as a JSON line. `FAKE_CLAUDE_GATE` holds a first call until a file exists (lock test). `FAKE_CLAUDE_TOUCH` writes
  to a file at the start of a first call (promotion conflict test). `FAKE_CLAUDE_AFTER` is a bash snippet a first
  call runs after the fake wrote its review file, with `REVIEWS_DIR` set: a second file, a symbolic link or a
  renamed file in `work/review`.
- `skill/` stands in for the user's `code-review` skill: a `SKILL.md` with `Skill version: 2026-09-09` and a stub
  `scripts/review_lint.py` with the real script's arguments and JSON output. Its rules and test markers are in its
  docstring. It always adds warnings `W900` (the history flag it got, `--previous` or `--no-previous`) and `W901`
  (the absolute path of the file it linted).
- `scenarios/` adds fake-claude scenarios the shared set lacks. All use the `success` trace:
  - `lint-bad`: a review file with the right head and base but no Review log or Verdict, so it passes the head
    check and fails lint.
  - `lint-huge`: `lint-bad` with the marker `MANY-VIOLATIONS`, so the stub prints over 200 KB of errors.
  - `lint-crash`: a valid review file with the marker `LINT-CRASH`, so the stub exits 3 with a traceback.
  - `lint-input-changed`: a valid review file with the marker `MODIFY-LINT-INPUT`, so the stub changes the file it
    lints.
  - `no-file`: a successful run that writes no review file.
  - `no-init`: `no-file` without its `system/init` line, so the runner aborts with `NO_SYSTEM_INIT`.
  - `other-pr`: a valid review file named for PR 102.
  - `denials`: the shared `denials` trace with a valid review file.
  - `slow`: the `success` scenario with a 60 second pause after the Bash call, for cancellation and interruption.

The review files of `success`, `repair` and `resume` name head `96c6d84...` and base `b04ea6a...`, the PR 101 head
and merge-base of `fixtures/git/make-repo.sh`, which the tests clone.
