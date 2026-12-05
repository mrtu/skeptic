# findings

Finding store, merge of file and submissions, anchors, promotion, pending edits and export.

- **Public API:** `dev.joao.skeptic.findings`. Everything under `dev.joao.skeptic.findings.internal` is private to this module.
- **May depend on:** core, store, reviewfile.
- **Test:** `CI=true ./gradlew :findings:check`

## Factory

`FindingsModule.SCHEMA` (order 30), `store(dataSource, git, diffs, ids)` (the SQLite store as a `SubmissionSink` and a `FindingQuery`), `merger(dataSource, ids)` and `promoter()`.
