# M3 exit check - 2026-12-10

On the installed app (reinstalled from master `8b45c58`), on the user's Mac. Nothing was written to GitHub.

## Indexing

- The nightly index of 2026-12-10 indexed seven netspring commits (the three reviewed PRs' heads and merge-bases, and master's tip). All READY: about 1,860 files, 143 generated, 99.72% strict resolution, about 340,000 call sites, heap peak about 2 GB.
- Their wall times of 12 to 61 minutes were the Mac sleeping: `pmset -g log` shows sleep with a 2 s DarkWake every 16 minutes over the whole window, and each job ended on a DarkWake. JOB-2 takes this up (the user decided Skeptic never keeps the Mac awake).
- Measured awake: re-index of PR 18315's head `c53cd882f9` through the app's child JVM, 21 s wall including the export, 15,969 ms index, heap peak 2,092 MiB. Matches IDX-1's 18 to 32 s.

## Navigation

On PR 18260's head `18f88bd1`, `DatasetPreviewService#previewDataset`: definition from line 98 in 45 ms, callers at depth 2 in 245 ms (2 test callers, resolved, not cut), entry paths in 35 ms (MAIN entry points only until IDX-2, tests from `@Test` annotations). The user waived the comparison with IntelliJ.

## A review with the navigation tools

Re-review of PR 18260 at high effort, with a review context asking for the navigation tools: succeeded in about 4 minutes, 62 turns, 2.17 USD, 6 findings, 2 hints, 5 dispositions, no permission denials. The agent called `callers`, `tests_for`, `symbol`, `call_graph_diff`, `paths_to_entry_points` and `compile_errors` beside `source` and `grep`. The live trace and the run counts (`JobDetail.runCounts`) showed the run as it went.

## Exit criteria (IMPLEMENTATION, M3)

| Criterion | Status |
|---|---|
| Index a real netspring commit within the memory budget | done: 16 s, 2.1 GB heap, 99.72% resolution |
| Code navigation in the UI on a real PR | done through the API and the UI, IntelliJ comparison waived by the user |
| A review where the agent uses the navigation tools | done |

Open from it: JOB-2 (sleep and network loss), entry points beyond MAIN (IDX-2, M4).
