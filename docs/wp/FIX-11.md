---
id: FIX-11
milestone: M1
depends: [FIX-7, FIX-8, FIX-9, FIX-10]
module: findings
owns: []
sec: true
status: todo
---

**Goal:** the findings of the Fable review of wave 4 (`docs/reviews/wave4-review-fable.md`). None blocks the M1 exit check. Split by module and give owned paths when this becomes ready.

**Before M2 builds on the findings store:** F9-1 (a promoted finding inherits anchors and `introduced` from a live draft of a run that promoted nothing, and stale drafts stay listed), F9-4 (live dispositions read across jobs), F9-2 (a job marked INTERRUPTED whose handler finished can only resume into FAILED), F7-2 (a newline in a file name makes blob reads throw).

**Availability:** X4-1 (MCP tokens expire on the wall clock while the run deadline is monotonic, so a Mac that sleeps mid-review loses its read tools), F10-1 (a canary stopped by shutdown or its limit is stored as a failure and the start-up canary is never retried).

**Low:** F7-1, F7-3, F7-4, F8-1, F8-2, F9-3, F9-5, F10-2, X4-2, plus the open tracker follow-ups (`core.process` Javadoc, cap for `stdoutToFile` and `start()`, `PreflightCanary.run` taking any run directory, `PARSE_FAILED` test, `MainClone.fetch`'s unused previous-head parameter).
