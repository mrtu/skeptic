# mcp fixtures

- `pr_context_101.json` - synthetic output of `pr_context.sh <N> --json --linear` in the shape WF-1's `SnapshotParser` reads: upper-cased CI conclusions (`ascii_upcase` of `conclusion // state // "PENDING"`), a thread on a line and a PR-level thread with an empty path and a null line, one stack parent. `mcp` tests read it to check `github_pr`, `github_checks` and `github_threads` against real snapshot values. CI totals: 2 passing (`SUCCESS`), 3 failing (`FAILURE`, `TIMED_OUT`, `ERROR`), 2 pending (`PENDING`, `EXPECTED`) and 1 in none of these (`NEUTRAL`).
