---
id: FIX-12
milestone: M2
depends: [FIN-3, APP-3]
module: reviewfile
owns: []
sec: true
status: todo
---

**Goal:** the findings of `docs/reviews/waveM2a-review-fable.md` not already passed to FIN-3 and APP-3. Give owned paths when FIN-3 and APP-3 have merged.

- **reviewfile:** R3-1 (current severity in `ReviewFileView`), R3-2 (PR number from the `PR` row), R3-3 (bounded id digits), R3-4 and R3-5 in the editor itself, R3-6 (removing a finding keeps trailing unknown text), R3-7 (Review log heading with a suffix), R3-8 (row disposition against the `Status` line), X-2 (`setVerdict`).
- **findings anchors:** N2-1 (loop instead of recursion in `WhereGrammar`, length and range caps), N2-2 to N2-4 inside `AnchorService` if FIN-3 only worked around them.
- **frontend:** U3-1 ("Large diff not rendered" with the `tooLarge` flag, unmount far files), U3-2 (Monaco out of the entry bundle), U3-3 (TypeScript, CSS and HTML workers), U3-5 (collapse reset on a new head), U6-1 (act on `Problem.code`), U6-2 (one session-token path with one retry), U6-3 (keep following an interrupted export), `AddFindingForm` and the edit form on the skill's fields (X-1).
- **jobs and workflows:** F11-1 (discard drafts on a queued cancel, in the run cleanup, and when a new review of the PR starts), F11-2 (don't discard a draft another resumable job shares), F11-3 (a canary that keeps timing out is recorded after the second time).
- **Earlier leftovers:** F7-3, F7-4, F8-1, F8-2, F9-3, X4-2, the `stdoutFile` cap, `PreflightCanary.run` taking any directory, `MainClone.fetch`'s unused parameter.
