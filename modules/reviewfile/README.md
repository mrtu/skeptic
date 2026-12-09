# reviewfile

Review file model, parser, writer, editor operations and lint adapter.

- **Public API:** `dev.joao.skeptic.reviewfile`. Everything under `dev.joao.skeptic.reviewfile.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :reviewfile:check`

## Severity and removal (FIX-13)

- **Current severity (wave M2b review, N12-3):** `Finding.severity()` in the view starts from the `Severity` line the editor writes (`Blocker (changed from Warning on <date>)`), else the id letter. Then each log row of a newer entry, oldest first, that says `Severity changed from X to Y` changes it, if `X` is a severity the finding has had (its letter, the line's two, or one an earlier row gave it). So a newer pass that logged a change and left the line wins, and a rationale that only quotes another change does not count. Newer is by position, as entries are newest first (wave M2c review, F13-7): the entries above the one that wrote the line, which is the newest entry of the line's day with a row changing the finding to the line's severity, the same day's included. When no entry of that day has such a row, only entries of a later day count. A line with no date beats every row. `appendLogEntry` logs a change from this severity, and writes it in the line.
- **Removing a finding (N12-4):** a non-blank line right after a line of the finding is part of it (a field wrapped onto an unindented line). Text after a blank line, written after the finding, stays.
