# M2 exit check - 2026-12-11

On the installed app, on the user's Mac. Nothing was written to GitHub.

## Edit and export as a human pass

PR 18304, finding 18304-N1, with the user's leave ("as long as it doesn't affect the real PRs"):

- Severity Nitpick to Suggestion, exported: the finding gained `Severity: Suggestion (changed from Nitpick on 2026-12-11)`, a `human pass` log entry was added with a row for every id, every other line stayed byte-identical, and the file as it was went to `.skeptic-backups`. The user's linter, run independently with `--previous` against the file as it was: 0 errors, 0 warnings.
- Severity back to Nitpick, exported again: the content is as before, with both `human pass` entries kept as history. Lint clean again.
- The review history (`/api/prs/18304/reviews`) pairs the export jobs with their entries.

## Manual /code-review

- `claude-optz -p "/code-review 18304"` from the netspring checkout ended before any turn, twice, at $0:
  1. "Contains brace with quote character (expansion obfuscation)": the brace group SKL-1 added to the preamble. Fixed with the user's approval: the logic moved into `scripts/pr_preamble.sh` and the preamble is one command. Backup `~/.claude-optz/skill-backups/code-review.2026-12-11.preamble.bak`, the skill's tests pass.
  2. "A variable in this command can't be checked before it runs": `$CLAUDE_CONFIG_DIR`, which the preamble used before SKL-1 too. Headless runs need an allow rule in the user's settings. Skeptic's runs are not affected (`Bash` is allowed inside its OS sandbox).
- An interactive `/code-review` asks for approval instead. The user runs it to close this step.

## Exit criteria (IMPLEMENTATION, M2)

| Criterion | Status |
|---|---|
| Findings anchored in the diff on real PRs | done (M1 PRs on the installed app, UX-8 workspace) |
| A human pass exports and lints clean | done |
| A manual /code-review still works | open: the user's interactive run |
