# git

Object reads, refs, fetch, main and per-job clones, index checkouts, diff and hunks, line mapping.

- **Public API:** `dev.joao.skeptic.git`. Everything under `dev.joao.skeptic.git.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :git:check`

## Diff and line mapping (GIT-2)

- **`DiffSource`** (`GitModule.diffs`): `git diff -M --full-index mergeBase...head --` with external diff and textconv off, parsed by `UnifiedDiffParser` into files and hunks. Handles renames, copies, binary files, mode changes, `\ No newline at end of file` and C-quoted paths.
- **`LineMapper`** (`GitModule.lines`): maps a range with the direct diff `from to` (not the merge base), so it works after a force-push. Returns empty when the file is not in `from`, the range runs past its end, or any line in the range changed or was removed. Follows renames.
