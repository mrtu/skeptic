# git

Object reads, refs, fetch, main and per-job clones, index checkouts, diff and hunks, line mapping.

- **Public API:** `dev.joao.skeptic.git`. Everything under `dev.joao.skeptic.git.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :git:check`

## Object reads

- **`GitObjects.blob`** reads a whole file through one long-lived `git cat-file --batch`. A caller with a size limit calls **`blobSize`** first: it reads only the object header through a second long-lived `git cat-file --batch-check`, so a 100 MB file is refused without being loaded. Empty for a missing path, a directory or an unknown commit. The answer header is matched as `<sha> <type> <size>` and anything else is absent, so a missing path with spaces is `missing`, not a parse error (F1-2). A `missing` answer longer than the 512-byte header limit is read to its end and kept in step.
- **`GitObjects.grep(commit, pattern, glob, limit)`** runs `git grep -E -n -z -I --max-count=<limit>` through `ProcessRunner.start` and stops reading, and kills git, once it has `limit` matches, so memory is bounded by the limit and not by the repository. `-z` output is unquoted and NUL-separated, so paths with colons, spaces or non-ASCII come back as they are. Binary files are skipped. A match's text is the first `GrepMatch.MAX_TEXT_BYTES` (4 KiB) of the line, cut at a character boundary. `limit` below 1 is an `IllegalArgumentException`. Exit 1 is no match, an empty list. Any higher exit is a `GrepFailedException` (core.git, F1-3): `INVALID_PATTERN` when git's stderr is its regex error for this pattern (`fatal: -e option, '<pattern>': <reason>`, with the reason in `detail()`), `INVALID_GLOB` for a pathspec error, `FAILED` otherwise (an unknown commit, a corrupt object). Matches printed before a failure are not returned. A search past its 30 s timeout is an `InfrastructureException`.
- **`files`** uses `git ls-tree -r -z`, so names git would quote come back decoded.
- **Path policy (F1-1):** `RepoPath` holds every name git stores, a backslash included (an ordinary byte on POSIX, never a separator), so a PR with `a\b.txt` diffs, lists and greps like any other. What `RepoPath` still refuses (empty, `.` or `..` segments, NUL, a leading `/`) git refuses too. `files` and `grep` skip such a name if a hand-made tree ever holds one, and the diff parser refuses it, so a file is never silently left out of a review.

## Diff and line mapping (GIT-2, FIX-1)

- **`DiffSource`** (`GitModule.diffs`): `git diff -M --full-index --src-prefix=a/ --dst-prefix=b/ mergeBase...head --` with external diff and textconv off, parsed by `UnifiedDiffParser` into files and hunks. Handles renames, copies, binary files, mode changes and `\ No newline at end of file`.
- **Paths:** git has no `-z` form for patch output, so the parser takes each path from the unambiguous lines: `rename from/to` and `copy from/to`, then `---`/`+++` (where git adds a tab after a plain name containing a space). Only entries with neither (a mode change, an empty file, a binary file) use the `diff --git` header, split where both halves are equal, which holds for everything but renames and copies. An ambiguous header is an error, never a guess. Quoted paths are C-unquoted fully: `\a \b \t \n \v \f \r \" \\` and octal escapes, the octal bytes joined and decoded as UTF-8.
- **Modes** come from the mode lines or the `index` line. An exact rename prints neither, so its modes are empty (`InMemoryGit` fills them in, a known difference).
- **Hunks** are read by the counts in their `@@` header, so a truncated or malformed diff is an `IllegalStateException`.
- **Deleted files carry their removed lines** as one hunk `@@ -1,N +0,0 @@`, as git prints them and GitHub shows them (X3). Before FIX-1 they had no hunks, so a deletion counted `-0` in sync's diff summary and the size facts, and a finding anchored on a removed line of a deleted file failed the "touches the diff" check. `InMemoryGit` does the same, and `GitContract.diffIncludesDeletedFile` pins it.
- **Failures:** an unknown commit, or two commits without a merge base, is an `UnknownCommitException` (an `IllegalArgumentException`, as `DiffSource` promises). A timeout, a failing `git diff` between known commits and output over `RealDiffSource.MAX_DIFF_BYTES` (16 MiB, below the 64 MiB process default, F1-5) are `InfrastructureException`s.
- **`LineMapper`** (`GitModule.lines`): maps a range with the direct diff `from to` (not the merge base), so it works after a force-push. Returns empty when the file is not in `from`, the range runs past its end, any line in the range changed or was removed, the file was deleted, the file is a changed binary, or a commit is unknown. Every other failure propagates, so a broken diff is never reported as "every anchor changed". Follows renames. The diff of the last 8 `(from, to)` pairs is cached per mapper, so remapping many anchors runs one `git diff`. The cache is also bounded by an estimate of the parsed diffs' heap use, 32 MiB together, least recently used evicted first, and a diff over the whole budget is not cached (F1-5).

## Process output cap (core.process and cli, FIX-1)

Documented here because `modules/cli/README.md` and `core` are outside FIX-1's paths.

`ProcessRunner.run` reads stdout and stderr concurrently, each into a buffer capped at `ProcessSpec.maxOutputBytes()` (default `ProcessSpec.DEFAULT_MAX_OUTPUT_BYTES`, 64 MiB, set with `ProcessSpec.Builder.maxOutputBytes`). When a stream would exceed it, the runner keeps the first `maxOutputBytes` bytes, stops reading, terminates the process tree (SIGTERM, then SIGKILL after 5 s) and returns a `ProcessResult` with `truncated()` set. A truncated result never `succeeded()`, whatever the exit code. Output of exactly the cap is not truncated. Stdout redirected with `stdoutToFile` is not capped. `start` ignores the cap, since its caller reads the streams. `JdkProcessRunner` writes stdin bytes on their own thread, so a process that writes before it reads cannot deadlock with it. `ScriptedProcessRunner` applies the same cap to scripted answers, and `ProcessRunnerContract` checks both.

## Tests

- `src/test/resources/diff/` holds real `git diff` output made by `generate.sh` there (non-ASCII, tab, quote, a ` b/` directory with an edit, a mode change, an empty file and a binary, a renamed non-ASCII file, a deleted file, a binary). `DiffParserGoldenTest` compares whole `FileDiff`s.
- `LineMappingPropertyTest` makes random deletions, edits and insertions of unique lines, so the expected mapping is known exactly. It prints its seed; replay with `-Dskeptic.mapping.seed=<seed>`.
