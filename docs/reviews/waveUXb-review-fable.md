# Wave UXb review

Scope: `db67298..8078aaf` on `master` (UX-7 to UX-10, FIX-24 to FIX-27 and the coordinator commits between them). Line numbers are valid at `8078aaf`.

**No blocker. One high: the pre-post check can be walked around with one backslash. Twelve mediums, two of them in code that is not wired yet.** What matters most:

- **Pre-post check (UX-10):** it decides what is "code" by its own rules, not CommonMark's, and exempts code from every rule but invisible characters. A hidden comment, a team mention and a remote image inside escaped backticks are copied at once under "Nothing to look at" (U10-1, high). Tag characters, character references and mentions after `.`, `-`, `/` or `_` pass too (U10-2, U10-3).
- **Editor, preview, GitHub:** nothing runs or loads, nothing posts, and the URL carries only `#diff-<sha256>R<line>`. Conflicts and regenerate keep the user's text.
- **Trace endpoint:** never thinking, `system/init`, the prompt or another job's file. It lacks only the steps' secret redaction (F25-6, low).
- **Queue and trace UI (UX-7):** `r` can start a paid review of another PR after the list reorders (U7-1). A finished run's header counts only its last 50 events (U7-2). `Meta.reviewModels` is served and never read (U7-3).
- **Workspace (UX-8, UX-9):** scroll sync, URL state and the lazy tree hold on forty files. A click on a far file lands up to five files short (U8-1). The page keeps one PR's followed job when the route moves to another PR (U9-1).
- **Carry forward and history (FIX-24, FIX-27):** the trust chain holds. A review with no finding carries and lints with the real linter, twice in a row. Lows only.
- **Fence-aware parser (FIX-25):** an unclosed fence now swallows the rest of a review file that the linter still passes (F25-1).
- **Analyse and overlay (FIX-26):** the overlay's linear-time claim and bounds hold. Change analysis is linear in a hunk's lines and still quadratic in its symbols (F26-1).
- **`bin/build-slot`:** never over the limit with 8 and 30 waiters, nesting works. A killed holder frees the slot while its build runs on (CO-6).

How the work ran:
- **Seven passes:** six sub-reviewers, one per area, and my own over the pre-post check, the trace endpoint, `bin/build-slot`, the e2e rules, conventions and the seams. I re-read the code behind every high and medium.
- **Builds:** in clean clones of `8078aaf` under the scratchpad, never in the repository, each through `bin/build-slot`. Scratch tests and 108 mutations ran in scratch clones, restored after each batch.
- **Not touched:** `~/.skeptic`, launchd, the installed app, the overlay repository. No `claude`, `gh` or network.
- **One side effect, undone.** My ownership script imported `bin/check-ownership`, and Python wrote `bin/__pycache__/check-ownershipcpython-311.pyc` into the repository at 21:11. I deleted that file and its directory at 21:23. `git status` is clean again.
- **A caveat on "(M)":** one sub-reviewer's blanket `git checkout` and two overlapping batches touched the shared scratch clone. A caught mutation names the test that failed, so it stands. Treat a lone "survived" as likely, not proven.

Marks: **run** (confirmed by running), **read** (confirmed by reading), **suspicion**. "(M)": a mutation made the named test fail. Shorthand: `wf/`, `app/`, `fnd/`, `rvf/`, `ana/`, `ovl/`, `ai/`, `git/`, `idx/`, `graph/`, `mcp/` are each module's main package root, `fe/` is `frontend/src/`. Evidence: `A.md` to `F.md` and `main.md` in `/private/tmp/claude-502/-Users-joao-rodrigues-IdeaProjects-skeptic/c8015f0c-9059-4e46-a4da-0666e77dc0f3/scratchpad/notes/`.

## Fix verification

88 rows: 71 fixed (seven with a caveat in the row), 16 partly fixed, 1 not fixed.

| ID | Verdict | Evidence |
|---|---|---|
| **FIX-24, FIX-27: workflows** | | |
| UX1-1 | fixed | `wf/internal/carry/CarriedFile.java:137-139`, `rvf/internal/edit/LogEntryAppender.java:243-245`. `CarryForwardFixesTest` (M), `CarrySkillTest` on the real linter |
| UX1-2 | fixed | `rvf/internal/edit/FindingEditor.java:251-263` (M) |
| UX1-3 | fixed | `wf/carry/CarryForwardHandler.java:427-430`, `fnd/export/ExportBackups.java:45-50` (M, two) |
| UX1-4 | fixed | `CarryForwardHandler.java:350-353` (M) |
| UX1-5 | fixed | Re-read check `:391-400` (M), `CarrySkillTest`. The lock test asserts only `writesReviewFile()` |
| UX1-6 | fixed | `:274-279`, code `ALREADY_CARRIED` (M) |
| UX1-7 | fixed | `core/review/RebaseRecord.java:26`, V012, `CarryForwardHandler.java:293-301` (M). A row without a base skips the check |
| UX2-1 | fixed | `wf/internal/since/Interdiff.java:68-76`. `SinceLastReviewsTest.aMergeOfTheBaseIntoThePr...` (M) |
| UX2-2 | fixed | `wf/internal/since/GitCommitLog.java:65-67` (M) |
| UX2-3 | fixed | Addendum `ai/internal/rundir/AddendumGenerator.java:256-290`, API `app/api/prs/SinceController.java:56-57` (M, both). Residue F24-2 |
| UX2-4 | partly fixed | `wf/since/SinceLastReviews.java:225-241` (M). The probe is not the mapper's diff: F24-3 |
| UX4-1 | fixed, as an estimate | `wf/internal/trace/TraceSteps.java:261-265`, `TraceFixesTest.tokensOutCount...` |
| UX4-2 | fixed, wiring unpinned | `TraceSteps.java:392-399`, seeded at `wf/review/ReviewHandler.java:1160-1174`. Seed removed at the call: 196 tests green (F24-5) |
| UX4-3 | fixed | `wf/text/UntrustedText.java:96-98`, possessive patterns, input cut first (M) |
| UX4-4 | partly fixed | Steps redact: `wf/internal/trace/RunPaths.java:75-100` (M). `/trace` serves the same strings whole: F25-6 |
| UX4-5 | fixed | `UntrustedText.java:134-145` (M) |
| UX4-6 | fixed, wiring unpinned | `StepRate.java:63-69`, `ReviewHandler.java:1183`, `:1190`. Both calls removed: green (F24-5) |
| UX4-7 | fixed | `app/api/jobs/JobsController.java:216-221` (M), prune `app/wiring/JobsWiring.java:44-83` |
| UXC-1 | fixed | `forPair` in the store, the carry and `app/api/prs/ReviewStatuses.java:277-282`. Three tests (M) |
| F22-1 | fixed | `fnd/internal/FindingMergerImpl.java:151-166`, `KeptDraftMergeTest` (M) |
| X-2 | partly fixed | One rule set now, in three implementations (`wf/text/UntrustedText`, `AddendumGenerator.java:374`, `ovl/internal/read/Text.java:57`): `ai` and `overlay` sit below `workflows` |
| `review-log-entry` | fixed | `wf/internal/review/LogEntryEvents.java`, three call sites (M each), read at `ReviewStatuses.java:362-390`, kept by the prune |
| **FIX-25: app, jobs, draft store, code side** | | |
| UX3-1 | fixed | `app/api/jobs/NewJobs.java:68-73`, `ReviewStatuses.java:335-338` (M, both). Side effect F25-7 |
| UX3-2 | partly fixed | `ReviewStatuses.java:288-291` (M). Still `SYNC` for ever when `Base SHA` is not a full SHA: F25-4 |
| UX3-3 | partly fixed | `:284-287`, `:445-455` (M). Open: F25-3, F25-5 |
| UX3-4 | fixed for new jobs | `app/api/prs/ReviewHistory.java:290-322` (M, three). Older jobs are still guessed, and no row says which it is |
| UX3-5 | fixed | `git/internal/RealGitObjects.java:219-223`, real git (M) |
| UX3-6 | partly fixed | One directory listing and one events read per request. Still per PR: a file read and hash, a verdict, and now every finding (U7-6) |
| UX5-1 | fixed | `fnd/internal/draft/SqliteReviewDrafts.java:190-215` (M). Residue U10-6 |
| UX5-2 | fixed | `:109-131` (M) |
| UX5-3 | fixed | `:323-327`, `fe/features/draft/ReviewDraftPanel.tsx:466-481` (M) |
| UX5-4 | partly fixed | `fnd/internal/draft/DraftGenerator.java:122-128` (M). A decision after the first read changes nothing: F25-2 |
| UX5-5 | fixed | `DraftGenerator.java:116-119` (M) |
| UX5-6 | partly fixed | 503 from `app/api/drafts/DraftProblems.java:41-51`, no test (handler removed: green). A failed diff still runs again on each call |
| UX5-7 | fixed | `rvf/internal/ReviewFileParserImpl.java:33-58`, `FencedHeadingsTest` (M). New risk F25-1 |
| UX5-8 | partly fixed | `DraftGenerator.java:337-348` (M). With no metadata row, a Verdict section `**Approve** once ...` is still `APPROVE` (`:315-329`, run) |
| UX-5 smaller | partly fixed | Lone surrogate and the posted tick fixed (M). The 200-comment drop is still silent, no way back from an edited agent comment |
| X-1 | fixed | `app/api/jobs/TraceController.java:64-101`, `TraceSlices.java:215-262`, `TraceControllerTest` |
| UX-7 requests | served, unused | `MetaController.java:49-52`, `/trace`, `/canary`. No frontend code reads the three `Meta` fields: U7-3 |
| X-3 | partly fixed | app, git and workflows READMEs done. Open: findings README (no draft store), ai README (no addendum sections), DESIGN §5, §12, §13 |
| F22-2 | fixed, test partial | `idx/JavaIndexer.java:323-336`. The test calls `failure()` itself, `index()` storing the old text survives |
| F22-3 | fixed | `JobsController.java:148-170` (M) |
| F22-4 | fixed | `mcp/nav/NavTools.java:122-135`, `app/api/code/CodeIntelController.java:276-280`. The REST pre-call is unpinned |
| F22-5 | fixed | `graph/GraphCodeIntel.java:324-356`, interruptible `tryLock`, a cut diff kept one minute. `DiffLockTest` |
| F22-6 | fixed | `mcp/internal/nav/DefinitionHandler.java:63-72` (M) |
| F22-7 | fixed | `mcp/internal/nav/PathsHandler.java:44-49` (M) |
| F22-8 | partly fixed | Pinned: the `tests_for` interrupt, the log cap (M), the cut diff. `CallerSearch.java:113` and `EdgeDiff.java:193` still survive 150 graph tests |
| N21-3 | fixed | `CodeIntelController.java:245-248`, `CodeIntelApiTest.java:645-648` (read) |
| **FIX-26: analyse, overlay** (neither has a caller in main code yet) | | |
| ANA1-1 | fixed | `ana/internal/changes/SideFacts.java:137-194` (M). The tests' siblings are not shaped as the index writes them: F26-4 |
| ANA1-2 | fixed | `ana/internal/changes/SymbolChanges.java:234-240`. The equal-body preference is unpinned (survived) |
| ANA1-3 | fixed, overshoots | `SymbolChanges.java:323-327`, three tests (M). Members of a moved type: F26-2 |
| ANA1-4 | fixed | `ChangeComputation.java:54-58`, `:88-90` (M). A base-only skip reads right |
| ANA1-5 | fixed | `SymbolChanges.java:158-173` (M). Block comments: F26-3 |
| ANA1-6 | partly fixed | Linear in a hunk's lines (`:49-63`, `oneHugeHunkIsMappedInLinearTime`, one method). Quadratic in its symbols: F26-1 |
| ANA1-7 | fixed | `Annotations.java:18-31` (M) |
| ANA1-8 | fixed | `SymbolChanges.java:375-380` (M). An annotation after a modifier is still BODY |
| ANA1-9 | fixed | `layers.json`, `changes/LayerRules.java:37-45` (M) |
| ANA1-10 | fixed | The six tests exist, two (M), four read |
| OVL1-1 | fixed | Hand scan `ovl/internal/read/OverlayParser.java:464-509`, cut first (`:277`, `:287`, `:317`), `tryLock` at `ovl/read/OverlayReader.java:92`. Three tests (M) |
| OVL1-2 | fixed | `ovl/internal/read/OverlayLoader.java:104-108`, `:148-170`, four tests (M). Flags per entry: F26-5 |
| OVL1-3 | fixed | `OverlaySymbolName.java:79-97` (M) |
| OVL1-4 | fixed | `OverlayReader.java:215`, `:254`, `:281` (M, two) |
| OVL1-5 | fixed | `OverlayLoader.java:87-93` (M) |
| OVL1-6 | fixed | `OverlayParser.java:116-146` (M) |
| OVL1-7 | fixed | `OverlayLoader.java:282`, `:306`, one `hash^{commit}` per distinct hash (M) |
| OVL1-8 | fixed | `OverlayReader.java:129-132` (M) |
| OVL1-9 | fixed | `OverlayParser.java:152-162` (M) |
| OVL1-10 | fixed | `OverlayReader.java:358-365` (M) |
| OVL1-11 | fixed | `SymbolJoin.java:91-97`, `OverlayNote.byName` (M). The README still denies it |
| **UX-9: frontend lows** | | |
| F23-1 | fixed | `fe/features/review/markdown/dropHtml.ts:24-56`, text nodes only (M). New cost U9-6 |
| F23-2 | fixed | `fe/features/code/api.ts:188-217` (M) |
| F23-3 | fixed | `fe/features/code/providers.ts:138-173` (M) |
| F23-4 | fixed | `SymbolPanel.tsx:445-462`, `CompareEditor.tsx:17-33` (M). `CallHierarchy.tsx:39-43` has no test (survived) |
| UX6-1 | fixed | `fe/ui/Dialog.tsx:56-63`, `Tooltip.tsx:48-52` (M). Three dialogs close on the first Escape in Chromium. Residue U7-7 |
| UX6-3 | fixed | `fe/ui/SplitButton.tsx:69` (M) |
| UX6-4 | fixed | `fe/ui/shortcuts.ts:194-198` (M) |
| UX6-5 | fixed | `shortcuts.ts:146-166`, `:249-260` (M for the dialog) |
| UX6-6 | fixed | `shortcuts.ts:132-135` (M) |
| UX6-7 | fixed | `Dialog.tsx:94-103` (M) |
| UX6-9 | fixed | `fe/ui/theme.ts:81-85` (M) |
| **UX-10** | | |
| UX6-2 | fixed | `e2e/theme.spec.ts:29-44` collects in Node, negative control `:156-173`. Other specs keep the old collector: CO-7 |
| UX6-8 | not fixed | `frontend/index.html` has no head script. `docs/WORK.md:167` records it open |
| UX6-10 | fixed | `fe/features/diff/diff.css:198-212`, composited pairs in `tokens.test.ts:107-125` |
| **Coordinator** | | |
| CO-1 | fixed | `bin/build-slot:41-51`, `flock(2)`. 8 waiters on 2 slots and 30 on 3: never over, all ran (run) |
| CO-2 | partly fixed | A slot cannot leak. A killed holder leaves its build running outside any slot: CO-6 |
| CO-3 | fixed | `bin/build-slot:24-27`, three nested calls on one slot run at once (run). `SKEPTIC_BUILD_SLOTS=0` still waits for ever |
| CO-4 | partly fixed | `frontend/playwright.config.ts:6-8`, range 17780 to 19779. Still no probe for a free port |
| CO-5 | partly fixed | `retries: 0` in the csp, theme, rereview and draft specs. Five specs that assert CSP keep two retries: CO-7 |

## New findings

### UX-10 - the Review tab and the pre-post check

**What holds:**
- **Run or load:** no `innerHTML` in `features/draft` or CodeMirror's view. Paste and drop take plain text only. The preview is `SafeMarkdown` in escape mode: raw HTML is text, remote images are blocked.
- **GitHub:** a plain `https` link to `{githubUrl}/pull/{n}/files`, the line link adds only `#diff-<sha256>R<n>`. No query, no post, no `fetch` beyond the app (the e2e asserts it).
- **The user's text:** the check is computed from the current text on every render and the copy takes that same text. A 409 keeps the local edits and "Reapply" puts them on the current draft. Regenerate is disabled while dirty, the server keeps every edited and human part. Unsaved text survives a tab switch.

**U10-1 - high - the check's "code" is not CommonMark's, and code is exempt from every rule but invisible characters**
- **Where:** `fe/features/draft/check.ts:85-129`, `:217-218`, `fe/features/draft/ReviewDraftPanel.tsx:230-234`
- **Defect:** code spans are paired by backtick runs within a "paragraph" and fences by line, ignoring escapes and block structure.
- **Scenario:** ``Looks fine \`<!-- hidden note --> @org/sec-team ![](https://evil.example/p.png)\` here`` → no item, "Nothing to look at", and the copy runs at once with no dialog. The same with one backtick in a list item and one in the next, across a heading or two table cells. An unclosed fence inside a list item masks the rest of the text. The app's own parser renders none of these as code.
- **Fix:** take `code`, `inlineCode`, `html`, `link`, `image` and `definition` nodes from the mdast the preview already builds, and run the mention and URL rules on text nodes.
- **Confirmed:** run, in two passes (a Node probe over the shipped `check.ts`, Vitest through `SafeMarkdown`, the panel on MSW). GitHub itself not run. The text stays in plain sight in the editor and the preview: what is lost is the warning, which is the feature.

**U10-2 - medium - invisible characters outside a fixed list, and character references, pass unflagged and unseen**
- **Where:** `check.ts:43`, `fe/features/draft/editor/setup.ts:50`, `fe/features/review/markdown/SafeMarkdown.tsx:112`
- **Scenario:** tag characters U+E0020 to U+E007F ("ASCII smuggling"), variation selectors, U+206A to U+206F, U+3164 → no item, no marker in the editor, nothing in the preview. `&#x202E;txt.exe` and `&#64;user` → no item, and the preview's DOM holds a real U+202E, since `revealBidi` runs before the parser decodes.
- **Fix:** `\p{Cf}`, the tag and selector ranges and the fillers, in the check and in `MORE_SPECIALS`. Decode references before the rules, and reveal bidi on text nodes after parsing.
- **Confirmed:** run.

**U10-3 - medium - the mention and HTML rules are narrower than GitHub's**
- **Where:** `check.ts:209-212`
- **Scenario:** `thanks.@alice`, `cc -@org/team`, `see/@alice`, `_@bob_` → no item: the lookbehind refuses `.`, `-`, `/`, `_` and a backtick. `<?hidden?>`, `<!X hidden>`, `<![CDATA[hidden]]>` and a block tag with no `>` → no item.
- **Fix:** any non-alphanumeric before `@`. Flag every `<` followed by a letter, `/`, `!` or `?` outside code.
- **Confirmed:** run for the check. GitHub's side is read from its open-source mention filter (`(?:^|\W)@` on text nodes) and CommonMark's HTML rules, not verified live.

**Lows:**
- **U10-4 - links by reference or with a decorated label are plain links.** `check.ts:163`, `:183-191`, `:273-278`. `![b][r]` with `[r]: https://evil.example/p.png` is one link, not an image. `[https://github.com/org/repo][1]`, `[**github.com/login**](https://evil.example)` and `[Visit github.com](...)` get no "says one host, goes to another". Fix: resolve references, look for a host anywhere in the label. Run.
- **U10-5 - "Copy all as one comment" adds a `path:line` heading per comment that no rule reads.** `fe/features/draft/github.ts:37-55`. A PR file named with a backtick, a mention or a bidi override is copied with no dialog. Fix: check the text that is copied. Run.
- **U10-6 - a comment added on an outdated draft keeps its typed lines when it goes with the move.** `SqliteReviewDrafts.java:192-199`, `ReviewDraftPanel.tsx:393-396`. Fix: disable Move while dirty. Run, at the store.
- **U10-7 - a save that fails with no problem body says nothing.** `ReviewDraftPanel.tsx:163-181`. App stopped → "Saving..." then "1 unsaved change". The text is kept. Run.
- **Smaller:** a comment made from a finding with one click is `HUMAN` though every word is the agent's (`AddComment.tsx:21-37`, UX §1.5). UX §5's inline editing from the diff zone is not built.

### UX-7 - queue, jobs, live trace

**What holds:** trace and job text are text nodes and `<pre>` only. One stream per page, duplicates dropped by sequence, a pruned `Last-Event-ID` resumes. The context counts code points as the server does, a 400 shows. `findingCounts` counts OPEN and REGRESSED only.

**U7-1 - medium - the queue keeps its selection by position, so `r` can start a review of another PR**
- **Where:** `fe/features/jobs/QueueScreen.tsx:194`, `:205`, `:354`
- **Scenario:** select #18302. Another PR's job ends and the refetch (5 s while a review runs) lists that PR first → the highlight moves to #18301 while focus stays on #18302 → `r` posts a paid `REVIEW` of #18301 with no confirmation.
- **Fix:** keep the selected PR number, not its index.
- **Confirmed:** run (Vitest).

**U7-2 - medium - a finished run's header counts only its latest 50 events**
- **Where:** `fe/features/jobs/trace.ts:89-201`, `useJobEvents.ts:21`, `app/api/jobs/JobsController.java:53`
- **Scenario:** a review with 240 tool calls, 234 files and 6 findings, opened after it ended (the job page, or the Agent tab's "Last run") → "Tool calls 16, Files read 15, 1 finding". Every real review is longer than 50 events.
- **Fix:** send the counts in `JobDetail`, or read the whole stream once for an ended job.
- **Confirmed:** run (Vitest).

**U7-3 - medium - `Meta.reviewModels`, `reviewEfforts` and `reviewBudgetUsd` are served and never read**
- **Where:** `fe/features/jobs/StartReviewDialog.tsx:99-104`, `LiveTrace.tsx:27`
- **Scenario:** "Review with options" on a first review → Model offers "App default" only. The trace never shows the budget (UX §4).
- **Fix:** read them from `/api/meta`.
- **Confirmed:** run (Vitest), and no reference in `frontend/src`.

**Lows:**
- **U7-4 - the queue does not know `resumeJob` or `failsLint`.** `QueueScreen.tsx:114`, `:248-255`, `:296-303`. `VIEW` always reads as a running review, and the menu offers "Carry forward..." over a lint-failing file and "Review again" over a resumable review, both of which end as failed jobs. Read.
- **U7-5 - "Permission denials" is always 0 against the real app.** `JobsController.java:366-389` sends no `permissionDenials`, `JobDetailScreen.tsx:243` counts them. The mocks hide it. Read.
- **U7-6 - the queue list loads every finding of every PR.** `app/api/prs/PrsController.java:277-289`, `fnd/internal/SqliteFindings.java:388-397`. About 930 queries for 30 PRs on each refetch. Fix: one grouped count. Read.
- **U7-7 - focus after a dialog.** `fe/ui/Dialog.tsx:56-74`. Opened from a row menu, focus ends on `<body>`. Opened by keyboard, an Escape within about 300 ms is taken by the trigger's tooltip. Run (Playwright).
- **Smaller:** a running row shows no turns or cost until a call ends (UX §1.4). The cost stays at the first result through a repair call (`trace.ts:124`, run).

### UX-8 - the PR workspace

**What holds, on the forty-file PR:** no feedback loop. Scrolling sets the selection only and writes nothing to the URL. Finding jumps land far down. 33 `/tree` requests on load, one per ancestor. `validateWorkspaceSearch` drops traversal, absolute paths, unknown tabs and malformed keys. One tab stop in the tree. Hostile paths, titles and bodies are text nodes with bidi shown.

**U8-1 - medium - a jump to a far file lands one to five files short**
- **Where:** `fe/features/diff/components/DiffWorkspace.tsx:162`, `FileDiffCard.tsx:195-198`
- **Defect:** a file reveal scrolls once, while the files between are placeholders that grow as they mount.
- **Scenario:** 1440×720, click file 38 in the tree → its card sits 944 px down a 575 px pane and the top is file 23, while the tree and the URL say 38. `?file=<file 37>` → the top is file 12. Near jumps and finding jumps land right.
- **Fix:** scroll again until the layout settles, as the zone path does, and count context lines in the estimate.
- **Confirmed:** run (Playwright on the production build, two rounds).

**Lows:**
- **U8-2 - the tree misses selections it did not make.** `fe/features/workspace/tree/RepoTree.tsx:95-101`, `:134-143`. A `?file=` link never scrolls the tree to its row. A folder the user closed re-opens when the diff scrolls into it. Run.
- **U8-3 - "Back to diff" returns to another file.** `FileDiffCard.tsx:75-78`. Hidden bodies reserve no height, so the same `scrollTop` shows file 12 where it showed file 02. Run.
- **U8-4 - every `j`, `k`, `n`, `p` and every zone focused by Tab pushes a history entry.** `PrWorkspace.tsx:278`, `:411`, `:422`. Five `j`, five Backs to leave. Fix: `replace`. Run.
- **U8-5 - header counts are not re-read after an export or an added finding.** `PrWorkspace.tsx:174`, `fe/features/edits/hooks.ts:176-183`. Read.
- **Smaller:** Enter on a nested "Try again" closes the folder instead (`RepoTree.tsx:146`, run). `1` to `4` reach four of five tabs, no `e` for export (UX §1.7).

### UX-9 - re-review on the PR page

**What holds:** each `next` maps to an action the API accepts (the refusals come later, in the handlers: U7-4, F25-3 to F25-5), and `r` does nothing while a review runs. No older run's data is shown as current: the errors run the other way (U9-1, U9-2). A job that ends, fails or is cancelled refreshes the PR (M). UNREAD lists say "Git could not list...". New colour pairs are at least 4.5:1 in both themes, bar U9-5.

**U9-1 - medium - the page's state is not keyed by PR, so another PR's running review shows as this one's**
- **Where:** `fe/routes/prs.$number.tsx:33`, `fe/features/rereview/RereviewPage.tsx:98-108`
- **Defect:** a change of `$number` keeps the component, and with it `followed` and the open dialogs.
- **Scenario:** start a re-review on #18301, open #18287 from the header input → #18287, current with nothing running, reads "Review running, turn 37", dims its findings as "previous run" and shows #18301's job in its Agent tab.
- **Fix:** `key={number}` on `RereviewPage`.
- **Confirmed:** run (Vitest through the router).

**U9-2 - medium - after an export the "last run" is the export**
- **Where:** `RereviewPage.tsx:104-105`, `app/api/prs/ReviewStatuses.java:292-297`, `ReviewHistory.java:54`
- **Scenario:** export edits → the Agent tab reads "Last run: EXPORT, Succeeded" with an empty trace, and the review dialog loses its model and effort defaults.
- **Fix:** take the newest REVIEW or CARRY_FORWARD row.
- **Confirmed:** run for the tab, read for the server.

**Lows:**
- **U9-3 - `followed` is never cleared.** `RereviewPage.tsx:98-121`. After a job started here ends, a review started elsewhere shows with the ended job's turns and no stream. Run.
- **U9-4 - a failed sync is silent, and "3+ new commits" shows when only the files were cut.** `RereviewPage.tsx:122-127`, `FreshnessBar.tsx:133-135`. Run.
- **U9-5 - the dimmed previous run is below AA for the minutes a review runs.** `fe/features/workspace/workspace.css:427-436`. Opacity 0.55: text 3.6:1 and muted 2.3:1 in light, muted 2.7:1 in dark. Run (arithmetic and computed style).
- **U9-6 - `html="drop"` runs quadratic regexes on thread text.** `dropHtml.ts:18-21`. A 65 KB comment of `<div <a<a...` takes 0.7 s per render. Fix: scan with `indexOf('>')`. Run (the regexes, in Node).

### FIX-24 and FIX-27 - carry forward, since, trace steps

**What holds:**
- **No findings:** the carry writes the heading, an opening and no table, which is what R022 now accepts. The real linter also passes a second such carry, a second carry with an id, and a file whose only id is Fixed. `CarrySkillTest` is a real proof (three cases with `--previous`, a missing script fails), but only `skillTest` runs it, not plain `bin/check`.
- **Verdict pairs:** `forPair(pr, Reviewed at head, latest synced head)`, read when the job runs, `REBASE_ONLY` required. Another PR, pair or base cannot authorise a carry. A to B to A reads `current`.
- **"Not read":** an empty complete list says "None.", a cut one names its list, an unread one uses fixed words with no git text.
- **`review-log-entry`:** emitted only after a promote or an `Exported` result, under the PR lock, from the written file.

**Lows:**
- **F24-1 - a carry fails R004 when the new head's commit date, in its own zone, is after the UTC date.** `wf/internal/carry/CarriedFile.java:114-125`, `wf/carry/CarryForwardHandler.java:401`. Head committed `2026-12-08 01:00 +09:00`, carry at 16:30 UTC on the 7th → `LINT_FAILED`, on offer and failing until UTC midnight. An hour a day for a `+01:00` committer. Fix: date the pass the later of today and the head's own date. Run, real linter.
- **F24-2 - one commit with a zero-width subject blanks the commit list.** `wf/internal/since/GitCommitLog.java:35-37`. `%<(1000,trunc)` counts columns, and 5 MiB of U+0301 has none → over the cap → `UNREAD`. It fails safe, but the PR author decides whether the list shows. Fix: bound each record in bytes. Run (git 2.56.1).
- **F24-3 - `mappingRan` probes another diff than the mapper ran.** `wf/since/SinceLastReviews.java:233-240`, `git/internal/mapping/RealLineMapper.java:104`. The mapper's direct diff over the cap and a small three-dot diff → `CODE_CHANGED` beside `filesListed: UNREAD`. Fix: let `AnchorService` say why an anchor is lost. Run, real git.
- **F24-4 - a diff git cannot compute runs again for every finding.** `fnd/internal/anchors/AnchorServiceImpl.java:208-211`. Eight findings and a diff that times out: 8 × 30 s under the PR lock. Read.
- **F24-5 - test gap: the usage seed and the flush at `ReviewHandler.call` are pinned by no test.** `wf/review/ReviewHandler.java:1160-1174`, `:1183`, `:1190`. Both removed: 196 tests green.
- **Suspicion:** `TraceSteps.java:378-399` adds the seed to `modelUsage`. If that is cumulative on resume, the result's tokens count twice.

### FIX-25 - app, jobs, draft store, parser

**What holds:**
- **Trace endpoint:** only `assistant` text and tool use and `user` tool results are rebuilt, each string through the shared cleaner and cut to 4,096 bytes. Thinking, `system/init`, the prompt, images and `result` never leave. One `trace.jsonl` per job, appended across repair and resume, found by ULID under the run root, no link followed, non-AI jobs 404. An invented offset answers whole rebuilt lines from the next line start.
- **Status:** `CARRY_FORWARD` is never offered without a `REBASE_ONLY` verdict for exactly (reviewed head, head) (M). `rebase` is only ever the pair's. History pairs by date, kind, sha and position.
- **Tree and `/since`:** traversal, absolute paths and NUL are 400, an unpinned commit 404, 2,000 entries with `truncated`.
- **Contract:** 43 served and 7 pending operations are the 50.

**F25-1 - medium - an unclosed fence swallows the rest of a review file that the linter still passes**
- **Where:** `rvf/internal/ReviewFileParserImpl.java:33-58`, `:155-161`, against `review_lint.py:146-150`
- **Defect:** UX5-7's fix makes every line after an opening fence text until a closing one, and the linter matches headings on every line.
- **Scenario:** a finding quotes Markdown that holds a fence, or leaves one open → every later finding, the Review log and `## Verdict` become that finding's text (the shipped fixture less one closing fence: 2 findings → 1). The file lints and is promoted.
- **Fix:** honour a fence only when it closes before the next finding or level 2 heading.
- **Confirmed:** run for the parser, read for the linter. The effect on the merge is a suspicion.

**F25-2 - medium - a decision made after the draft's first read is not in the draft**
- **Where:** `fnd/internal/draft/SqliteReviewDrafts.java:109-131`, `:535-544`
- **Scenario:** open the Review tab, void 101-W1 in Findings, come back → W1 is still a line comment and `reviewChanged` is false, since only the file's bytes and the head are compared.
- **Fix:** count the pending edits in what "untouched" compares, and refresh the draft query after an edit.
- **Confirmed:** run, at the store.

**Lows:**
- **F25-3 - a resumable review behind a newer review job that never started is not named.** `app/api/prs/ReviewStatuses.java:346-354`. A review ends BUDGET_EXCEEDED, a new one is cancelled while queued → `next: CARRY_FORWARD`, no `resumeJob`, and the carry answers `REVIEW_RESUMABLE`. Run.
- **F25-4 - `next: SYNC` for ever when the file's `Base SHA` is not a full SHA.** `ReviewStatuses.java:288-291`, `wf/internal/sync/PreviousReviews.java:49-53`. Sync records a verdict only with both SHAs full. Fix: treat a missing base as `noSyncHelps`. Run.
- **F25-5 - `failsLint` comes from a 32-entry in-memory cache.** `ReviewStatuses.java:285-287`, `app/api/findings/ReviewFileLint.java:51`. After a restart a rebased lint-failing file is offered a carry that ends `FILE_FAILS_LINT`. Read.
- **F25-6 - the trace endpoint does not apply the steps' redaction or `~` rule.** `app/api/jobs/TraceSlices.java:285-287`, `:338-368` against `wf/internal/trace/RunPaths.java:75-107`. A step shows `Authorization: [redacted]`, its detail shows `Bearer tok-123`. Run.
- **F25-7 - a REVIEW without `head` is pinned when posted, not when it starts.** `app/api/jobs/NewJobs.java:68-73`, `ReviewHandler.java:518-527`. Queued behind another review while a sync moves the head → a paid review of the old head. A carry ends `HEAD_MOVED`, a review has no such check. Read.
- **Smaller:** several review files or a verdict against another base still get `RE_REVIEW` or `CARRY_FORWARD`, which the handlers refuse. A slice is bounded by what it reads, not by 4 KB (8.4 MB for one line of 1,020 blocks). Five test gaps (`CallerSearch.java:113`, `EdgeDiff.java:193`, `GraphCodeIntel.java:351`, `JavaIndexer.java:102`, `CodeIntelController.java:279`).

### FIX-26 - analyse and overlay

Nothing here reaches the installed app yet. **What holds:** the overlay has three simple regexes on at most 1,024 characters, the cut precedes the evidence scan on every path, no lock is held over I/O, parse or git, and the total bounds refuse 2.5 million flags in 0.25 s. Both timing tests have 50 times headroom, so they are safe under load. The analysis is deterministic.

**F26-1 - medium once wired - change analysis is still quadratic in the symbols of a change, inside the index snapshot**
- **Where:** `ana/internal/changes/SymbolChanges.java:195-198`, `:227-250`, `SideFacts.java:60-78`, `:224-234`
- **Defect:** `match` tries every unpaired head symbol for every base one, four times, and `nestedMembers` walks the whole file per declaration.
- **Scenario:** 6,000 one-line methods deleted and 6,000 others added: 3.7 s (1,500: 0.28 s). 6,000 methods of one class in one hunk: 3.6 s. Over an hour near the 16 MiB diff cap, by extrapolation. The shipped bound holds one method.
- **Fix:** index head candidates by type and name, compute nested ranges once per file.
- **Confirmed:** run (13 to 16 times the time for 4 times the size).

**F26-2 - medium once wired - members of a moved type read as REMOVED plus ADDED**
- **Where:** `SymbolChanges.java:301-313`
- **Scenario:** interface `a.Repo` deleted and added as `b.Repo` → the type is `[MOVED]`, yet `findAll()`, `count()` and an uninitialised field are each REMOVED and ADDED. ANA1-3's fix overshoots.
- **Fix:** pair by member id when the types are in `movedTypes`.
- **Confirmed:** run.

**Lows:**
- **F26-3 - a line inside a block comment above the types counts as code.** `SymbolChanges.java:166`. A licence year bump → every top-level type `[BODY]`. Run.
- **F26-4 - shared lines.** `SideFacts.java:197-201`, `Declarations.java:229-245`. `record P(int x, int y) {}` made `public` lists nothing. `A(Other.B), B(1);` → `B(2)` lists nothing (first whole-word match). The tests' `Scenario.java:118-123` nests a sibling in the first, so three ANA1-1 tests never take the sibling path. Run.
- **F26-5 - overlay.** `forSymbol` is entries times the module's findings (`OverlayReader.java:257-260`: 4,000 of each, 10.7 s, run). Flags and evidence are capped per entry, silently, where the README says per file (`OverlayParser.java:259-262`). `OverlayNote.byName` has no reader and no contract case.

### Coordinator commits

- **CO-6 - low - a killed or terminated holder frees the slot while its build runs on.** `bin/build-slot:55-63`. Signals go to the direct child only. `kill -9` of the holder, or `TERM` when the command is a shell (as `bin/check` is) → the Gradle or yarn grandchild lives and the next waiter takes the slot. A wrapper killed on a tool timeout is that case. Fix: run the command in its own process group and signal the group. Run, in a private slot directory.
- **CO-7 - low - two specs read CSP violations from the page once, after several `page.goto`.** `frontend/e2e/jobs.spec.ts:10-18`, `:28-64`, `workspace-smoke.spec.ts:16-23`. Only the last page counts (run: a violation on `/jobs` is gone after the next `goto`). The running job's live trace is checked by no other spec, and both keep two retries. Fix: the Node collector of `theme.spec.ts`.
- **Smaller:** no fairness among waiters (of 30, the second to arrive was served 24th).

### Cross-cutting

- **X-4 - low - the mocks hide what the real app does not send.** U7-2, U7-3, U7-5 and F25-5 pass every Vitest and Playwright test. Nothing in the gate drives the built UI against the real app.
- **Accessibility:** contrast holds in both themes, bar U9-5 and three badges on a hovered jobs row (4.2 to 4.3:1). Every pane, tab, tree and dialog is reachable by keyboard, and the first Escape closes a dialog, bar U7-7. No editor sits in a dialog.
- **Conventions hold:** no `.internal` import across modules, `@NullMarked` on all 117 packages, no process start outside `cli`, no wall clock outside `Clock`, Spring outside `app` is `jdbc` and `transaction`, no Jackson 2 `databind`, the CSP unchanged. Each package commit touches only its brief's `owns` paths.
- **Drift:** `frontend/README.md` names none of workspace, rereview or draft. `docs/UX.md:179`, `:298` still say `forHead`. `modules/findings/README.md` has no draft store, `modules/ai/README.md` no since section. DESIGN §5, §12 and §13 have no `CARRY_FORWARD`, draft, trace or `/tree`.

## Test counts observed

Clean clone of `8078aaf`, each step through `bin/build-slot`, all exit 0, no rerun needed:
- **Backend:** `CI=true ./gradlew --offline check`, 15 modules, 3,744 tests, 1 skipped, in 8 min 23 s. `:workflows:skillTest`: 7 tests. `:app:bootJar` builds: the entry chunk (878 KB, 271 KB gzip) holds no Monaco or CodeMirror, which is its own chunk (104 KB gzip, UX §2.1 said 50 to 60).
- **Frontend:** Vitest 781 tests in 63 files. Playwright 27 passed, twice, no flaky test. `lint`, `prettier`, `ts-lint`, `lint:openapi` (2 warnings), `check-csp` and the MCP schema check pass.
- **This review:** 108 mutations (94 caught, 14 survived), about 70 scratch tests and probes, 10 `bin/build-slot` scenarios.

## Not checked

- **GitHub itself** (no network): how it renders or notifies for U10-1 to U10-4.
- **The real app with the built UI,** a real `claude` stream and a real REVIEW or CARRY_FORWARD job end to end.
- **The installed app.** `ps` shows its process started at 20:57:32, 48 s after the last commit. I did not look under `~/.skeptic`, so I cannot say which build it runs.
- **Other browsers** (U8-1 may differ where scroll anchoring differs) and screen readers.
- **The real overlay and the user's reviews directory:** how common a short `Base SHA` (F25-4) or a fence inside a finding (F25-1) is.

## Verdict per package

- **UX-7:** U7-1 and U7-2 are the two to fix first, U7-3 soon after. The screens are otherwise sound and inert.
- **UX-8:** solid. U8-1 is the one thing a forty-file PR shows.
- **UX-9:** U9-1 is a one-line fix and should not wait. The rest is polish.
- **UX-10:** safe to run, nothing posts. The check is not yet the guard UX §5 promises: fix U10-1 to U10-3 by taking structure from the parser.
- **FIX-24, FIX-27:** done well. Every assigned finding is fixed or has a small residue.
- **FIX-25:** the trace endpoint and the status are sound. F25-1 is a regression risk from UX5-7's fix and needs a guard.
- **FIX-26:** the overlay side is done. The analysis needs F26-1 and F26-2 before ANA-2 builds on it.
- **Coordinator:** `bin/build-slot` does its job. CO-6 matters only when a build is killed.

## Ready to reinstall?

**Yes, for daily reviewing, with two habits until the fixes land.** Nothing found loses data, writes to GitHub or weakens the sandbox, and the gate is green. Until U7-1 is fixed, start reviews with the mouse or from the PR page, not with `r` on the queue. Until U10-1 to U10-3 are fixed, read the Markdown source of a review before pasting it, and do not take "Nothing to look at" as proof. U7-1, U7-2, U9-1 and U10-1 are small and worth one fix package before the next round.
