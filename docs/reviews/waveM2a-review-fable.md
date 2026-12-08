# Wave M2a review

Scope: `ee8731d^..ecd3408` on `master`, read at `b4ac5d2`. I read the five briefs, the wave 4 review and every main source file the wave added or changed. I ran `bin/check` in full (exit 0) and three scratch experiments against the compiled classes, outside the repository. Nothing in the repository was changed.

- **Confirmed by running** means `bin/check` or a scratch experiment showed it.
- **Confirmed by reading** means the path was traced in code but not executed.
- **Suspicion** means it could not be proved either way.

No blocker. Five things matter most:

- **A long line list in a `Where` field crashes the parser with `StackOverflowError` (N2-1, medium).** It is latent until FIN-3 wires the anchors into the merge.
- **A carried-forward finding is anchored on the wrong lines when its `Where` was rewritten two passes ago (N2-2, medium).** The result is marked `MOVED`, not lost.
- **A severity change written by the editor is invisible to the typed view (R3-1, medium).** The next merge sets the finding back to its id letter.
- **Live drafts still outlive a job that is never resumed, or is cancelled while re-queued (F11-1, medium).** This is what is left of F9-1.
- **The light diff renders every line of a file with no cap, and never unmounts it (U3-1, medium).**

## RVF-3 - review file editor

The operations are pure, and a refused edit leaves the input alone. The targeted diff test shows that only the edited blocks change. I could not confirm the lint claim, see "Not checked".

**R3-1 - medium - a severity change is written as a `Severity` line that nothing outside the editor reads**
- **Where:** `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/edit/FindingEditor.java:167-195`, `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/ReviewFileViewBuilder.java:107`
- **Defect:** the current severity lives only in a new `- **Severity:**` line, and the view still reports the id letter.
- **Scenario:** an export promotes `201-W2` to Blocker → the file gets the line and the log row → the file is parsed again → `Finding.severity()` is `WARNING` → `FindingMergerImpl` writes `current_severity = WARNING` at the next merge, so the user's change is undone in the store.
- **Fix:** expose the current severity in `ReviewFileView` (read the line, or the newest "Severity changed" log row), and get the user's sign-off on the line before APP-3 builds on it. The tracker lists the sign-off but not the view gap.
- **Confirmed:** by running (the view of the re-parsed output says `WARNING`).

**R3-2 - low - the PR number of a new id is every digit in the `PR` row**
- **Where:** `internal/edit/Blocks.java:182-193`
- **Defect:** all non-digits are dropped, so any other number in the row becomes part of the PR number.
- **Scenario:** a row `| PR | #201 (stack 2 of 3) |` → `nextFreeId` returns `20123-W3` → the finding is written under another PR's number, and R042 keeps that id for ever.
- **Fix:** take the first run of digits after an optional `#`, and refuse when the file's existing finding ids use another PR number.
- **Confirmed:** by running.

**R3-3 - low - an id-shaped token with a long number makes `insertFinding` and `nextFreeId` throw**
- **Where:** `internal/edit/Blocks.java:172`
- **Defect:** `Integer.parseInt` on the digits of any id-shaped token, with no bound.
- **Scenario:** a review file mentions `201-W99999999999` anywhere (the agent writes the file) → `NumberFormatException` out of a "pure" operation, where the API promises an `EditResult`.
- **Fix:** bound the digits in the pattern (`\d{1,6}`) or catch and reject.
- **Confirmed:** by running.

**R3-4 - low - a Unicode line separator in a title throws, and finding fields accept what rationales refuse**
- **Where:** `internal/edit/Blocks.java:216-224`, `:202-213`
- **Defect:** `singleLineProblem` checks `\n` and `\r` only, while the log rationale is checked with `\R`.
- **Scenario:** a title pasted with U+2028 → the parser's heading pattern stops at it → `reparse` throws `IllegalStateException` ("a bug in the editor") in place of a rejection. In `What` or `Failure` the character is accepted, and a line-aware reader such as Python's `splitlines` would see a new line there.
- **Fix:** refuse `\R` and other control characters in every single-line value.
- **Confirmed:** by running (the throw). How the lint splits lines was not checked.

**R3-5 - low - a `Where` value can carry a second field**
- **Where:** `internal/edit/FindingEditor.java:105-111`, `:27-28`
- **Defect:** values are written as given, the parser keeps the first occurrence of each field, and `Where` is written before `Status`.
- **Scenario:** a new finding with `Where` = `` `a/B.java:3` · **Status:** Fixed `` → the view reports status `Fixed` for a finding the editor wrote as Open, and `setStatus` would edit the `Where` line.
- **Fix:** refuse `**<Word>:**` inside a value, or write `Raised` and `Status` first.
- **Confirmed:** by running.

**R3-6 - low - removing the last finding of a section also removes hand-written text after it**
- **Where:** `internal/edit/FindingEditor.java:125-142`
- **Defect:** a finding block runs to the next heading, so anything between the finding and that heading goes with it.
- **Scenario:** `201-N1` is followed by `---` and a reviewer's note before `## Design notes` → `removeFinding` drops the note. The brief says unknown content is kept verbatim.
- **Fix:** cut the block at its last field line (or last fenced block) and keep the tail as an `UnknownBlock`.
- **Confirmed:** by running.

**R3-7 - low - a Review log heading with any suffix gets a second Review log section**
- **Where:** `internal/edit/Blocks.java:101-103`, `internal/edit/LogEntryAppender.java:178-197`
- **Scenario:** `## Review log (newest first)` → `isReviewLog` needs an exact match → a new `## Review log` is inserted above it, and the new entry sits apart from the older ones.
- **Fix:** match by prefix as the other section tests do, or use the section that holds the first `LogEntryBlock`.
- **Confirmed:** by running (two headings in the output).

**R3-8 - low - a row's disposition and the finding's `Status` line are not compared**
- **Where:** `internal/edit/LogEntryAppender.java:134-147`
- **Scenario:** a `Regressed` row for `201-W1` while its block says `Status: Open` → applied. The Javadoc leaves the order to the caller.
- **Fix:** refuse it, or set the status from the row as severity changes are applied.
- **Confirmed:** by running that it is applied. Whether the lint objects was not checked.

Notes:
- `TargetedDiffTest` compares with a golden file that was produced from the output. The structural assertions beside it can fail on their own, so this is acceptable.
- No operation edits the `## Verdict` section. Every test keeps the verdict the fixture already has. See X-2.

## FIN-2 - anchors

Ambiguous names are never guessed: `PathResolution.within` resolves one exact or one suffix match, and a bare name never leaves the changed files. Every read goes through `GitObjects` by commit and `RepoPath`, so a hostile `Where` cannot read outside the repository. The log entry's SHA is hex only before it reaches `git rev-parse`. Remapping is right for unchanged, shifted, edited, deleted and renamed files in the fake, and the hash check stops a wrong target.

**N2-1 - medium - a long list of line ranges overflows the stack in the `Where` pattern**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/anchors/WhereGrammar.java:17-29`
- **Defect:** `(?:\s*,\s*RANGE)*` recurses once per range in `java.util.regex`, and nothing caps the field.
- **Scenario:** a review file whose `Where` is `src/A.java:1,2,3,...` → 2,000 ranges parse, 4,000 (about 19 KB) throw `StackOverflowError`. It is an `Error`, so the `catch (RuntimeException)` blocks around the merge will not hold it once FIN-3 calls the service, and a re-merge at start-up would hit it again.
- **Fix:** cap the `Where` length and the number of ranges before matching, and read the range list with a loop (`\G`) in place of a repeated group. Add the case to `WhereLocationTest`.
- **Confirmed:** by running.

**N2-2 - medium - a `Where` rewritten in an earlier re-review is read at the head where the finding was raised**
- **Where:** `internal/anchors/CarryForward.java:18-40`
- **Defect:** a `Where` change is seen only against the file of the run before. Older changes fall back to "raised", "regressed" or "reopened" rows.
- **Scenario:** raised at `h1` as `User.java:5`, the re-review at `h2` rewrites it to `User.java:8` (three lines were inserted above), the pass at `h3` leaves it → `lastChange` is the `h1` entry → line 8 is read at `h1` and remapped → the anchor is line 11 with text `user8`, marked `MOVED`. The cited code is `user5` at line 8. The same happens on the first import of a file with several log entries.
- **Fix:** when `previous` has the same `Where`, remap the anchors already stored for the finding instead of deriving them again. Or store the head each `Where` was read at when it is merged.
- **Confirmed:** by running on `AnchorRepo` with one more commit.

**N2-3 - low - an unknown entry head puts old line numbers on the current head as `AT_HEAD`**
- **Where:** `internal/anchors/AnchorServiceImpl.java:65-69`, `:77-81`
- **Scenario:** the previous head is no longer served after a force-push (a case sync already records) → every carried-forward `Where` is read at the new head → anchors on whatever is at those lines now. Only `basis` says `ENTRY_NOT_FOUND`, and `anchors()` returns them like any other. `anUnknownEntryHeadFallsBackToTheCurrentHead` pins this.
- **Fix:** give these their own placement, or return no anchor, so a caller that only reads `anchors()` cannot store a guess.
- **Confirmed:** by reading, and by the test's own assertion.

**N2-4 - low - one failing diff aborts the whole call, and each range costs a blob read**
- **Where:** `internal/anchors/AnchorServiceImpl.java:75-83`, `:174-178`, `:185`, `:203-207`
- **Defect:** only `IllegalArgumentException` is caught. A timeout or a diff over the 16 MiB cap is an `InfrastructureException`.
- **Scenario:** a log entry names a commit far from the merge-base → the diff is over the cap → `anchorFromFile` throws for that finding, and in `remapAll` one such pair loses the answer for every anchor of the PR. Apart from that, a carried `Where` with N ranges reads the target blob N times.
- **Fix:** turn an infrastructure failure into `LOST` (or a reported state) per anchor, and read each (commit, path) once per call.
- **Confirmed:** by reading.

Notes:
- All 92 tests run on `InMemoryGit`. None uses real git, so fidelity rests on `GitContract`.
- Paths with spaces or brackets are not locations for the grammar. The corpus rate covers this.
- The merger does not call the service yet (tracked for FIN-3).

## UI-3 - PR workspace diff

No untrusted string reaches the DOM as HTML. Diff text, paths, titles and authors are text nodes, Markdown goes through `SafeMarkdown`, and no feature code uses `dangerouslySetInnerHTML`. The Playwright smoke passed on the production build with no CSP violation and no request off the app's origin. Monaco's zones are removed before the editor is disposed, and one editor exists at a time.

**U3-1 - medium - the light diff has no size limit and a mounted file never unmounts**
- **Where:** `frontend/src/features/diff/components/LightDiff.tsx:47-55`, `frontend/src/features/diff/useNearViewport.ts:15-18`, `frontend/src/features/diff/model/rows.ts:61-63`
- **Defect:** every added or removed line becomes a table row (only context collapses), and `near` stays true for good.
- **Scenario:** a PR adds a 60,000-line generated file or lock file → scrolling near it mounts 60,000 rows of four cells → the tab stalls. Each file scrolled past stays in the DOM, so memory grows with the files visited. The contract's `FileDiff` has no truncation flag either.
- **Fix:** past a line limit, show "Large diff not rendered" with a button, as GitHub does. Unmount a file's body once it is far from the viewport, keeping its measured height.
- **Confirmed:** by reading. The 40-file mock has small files only.

**U3-2 - low - Monaco is in the entry bundle, so the lazy import saves no download**
- **Where:** `frontend/src/main.tsx:5`, `frontend/src/features/diff/components/FileDiffCard.tsx:9-10`
- **Scenario:** `main.tsx` imports `monaco/setup`, which imports `monaco-editor` → the built entry chunk is 3.8 MB, and the comment "Monaco only loads when a file is focused" holds only for editor instances.
- **Fix:** import `monaco/setup` from `FocusedDiff` (and the other Monaco routes) so it lands in their chunk.
- **Confirmed:** by running (chunk sizes in the `bin/check` build output).

**U3-3 - low - TypeScript, CSS and HTML files get the plain editor worker**
- **Where:** `frontend/src/monaco/setup.ts:7-13`, `frontend/src/features/diff/model/placements.ts:39-62`
- **Scenario:** focusing a `.ts`, `.css` or `.html` file sets a language whose service asks for its own worker label → `getWorker` returns the editor worker → the language service fails in the console. The smoke focuses a `.java` file only.
- **Fix:** register the three workers, or map those extensions to `plaintext` until they are needed.
- **Confirmed:** suspicion, not run.

**U3-4 - low - hints and thread comments are rendered as Markdown where the contract says text**
- **Where:** `frontend/src/features/diff/components/ZoneList.tsx:79`, `:93`, `contracts/openapi.yaml` (`Hint.text`, `ReviewThread.comments.body`)
- **Scenario:** a PR participant's comment with a link or a `data:` image renders as a link (target shown) or an image inside the workspace. DESIGN §11.4 allows sanitised Markdown, the contract says "Render as text".
- **Fix:** make the contract text match DESIGN, or render thread bodies as plain text.
- **Confirmed:** by reading.

**U3-5 - low - an explicit collapse hides a file whose blob changed**
- **Where:** `frontend/src/features/diff/components/FileDiffCard.tsx:51-52`
- **Scenario:** the user collapses a file without marking it viewed, a new head changes it → `openOverride` is still `false` → the file stays closed with no sign that it changed. A viewed file reopens correctly, because the server clears the mark.
- **Fix:** reset the override when `head` changes.
- **Confirmed:** by reading.

Notes:
- `placeZones` walks every line of an anchor's range (`model/zones.ts:109`). It trusts the server to bound ranges.
- `aria-controls` gets `diff-body-<path>`, which is not a valid id reference for a path with spaces.

## UI-6 - finding edits

Every mutating call carries the session token, and only to the app's own origin (the client has an empty base URL). Problem text, pending payloads and job errors are text nodes, and previews go through `SafeMarkdown`. The feature is not mounted in the PR route yet (tracked).

**U6-1 - medium - one refused export disables Export until the page reloads, and any 409 reads as "fails the linter"**
- **Where:** `frontend/src/features/edits/hooks.ts:125-131`, `frontend/src/features/edits/PendingEditsBar.tsx:42-45`
- **Defect:** the refusal is stored per PR and cleared only by a later successful export, which the disabled button prevents.
- **Scenario:** export answers 409 → "Read-only review file" → a review job then repairs the file → Export stays disabled. If APP-3 also answers 409 for a busy PR lock or an export already queued, the bar says the file fails the linter. The contract has no 409 for export yet (tracked).
- **Fix:** act on a `Problem.code` (for example `LINT_FAILED`), not the status alone. Clear the refusal when the review file or findings query refetches, or keep the button enabled with the reason beside it.
- **Confirmed:** by reading.

**U6-2 - low - two session-token implementations with different behaviour**
- **Where:** `frontend/src/features/edits/session.ts:19-55`, `frontend/src/api/client.ts:45-59`
- **Scenario:** after an app restart an edit retries once with a new token and succeeds, while a viewed mark or a job cancel through the shared client fails once and needs a second click. Both caches hold the same static token, so nothing breaks.
- **Fix:** drop `edits/session.ts` and put the one retry in the shared client.
- **Confirmed:** by reading.

**U6-3 - low - an export job that ends `INTERRUPTED` stops being followed**
- **Where:** `frontend/src/features/edits/hooks.ts:70-78`
- **Scenario:** the app restarts during an export → the job is `INTERRUPTED`, recovery queues it again → the bar shows "Export ended interrupted" and never refetches the findings when it later succeeds.
- **Fix:** keep polling a deterministic job that is `INTERRUPTED`.
- **Confirmed:** by reading.

Note: `stops following a job it cannot read` waits 50 ms to show that polling stopped. It can pass wrongly but cannot flake.

## FIX-11 - wave 4 findings

| ID | Verdict | Evidence |
|---|---|---|
| F9-1 | partly fixed | `OtherJobsDraftsTest` (first three tests), `ReviewMergeTest.theLiveDraftsOfAReviewThatPromotedNothing...` for cancelled and needs-attention. Residual in F11-1 |
| F9-4 | fixed | V4 `merged`, set in the merge transaction. `theLatestDispositionsAreThoseOfTheLatestMergedReview`, `aDispositionOfAJobThatNeverMergedIsNotLatest` |
| F9-2 | fixed | `outcomeReached`, `OwnOutcomeAtShutdownTest` (4 tests), `aShutdownAfterThePromotionLetsTheJobEndWithTheReviewsOwnOutcome`. A user's cancel still wins |
| F7-2 | fixed | A one-off `git cat-file` for names with a newline or carriage return, and a `GitContract` case |
| X4-1 | fixed | Token validity on a monotonic `LongSupplier`, compared by difference. `System.nanoTime` is passed directly, which is a stated exception to "time through `Clock`" |
| F10-1 | fixed | `stoppedWithoutEscape`, `Outcome.Stopped`, 503 from the API. Side effect in F11-3 |
| F7-1, F9-5, F10-2 | fixed | Per-line pattern match, `RUN_DIRECTORY_GONE` with a test, `run()` allowed after close |
| F7-4 | documented | `StoredCounts` Javadoc only |
| F7-3, F8-1, F8-2, F9-3, X4-2 | not reached | Logged in the tracker. The `stdoutFile` cap, `PreflightCanary.run` taking any directory and `MainClone.fetch`'s parameter are also still open |

"Fails without the fix" is judged from what the tests assert. I ran no mutation.

**F11-1 - medium - live drafts are discarded only when the handler itself ends the job for good**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewHandler.java:272-292`, `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java:293-308`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/cleanup/RunDirectoryCleanup.java`
- **Defect:** three paths end a job's life without `discardDrafts`.
- **Scenarios:**
  - A review ends `BUDGET_EXCEEDED` or `INTERRUPTED` and the user starts a new review instead of resuming → its drafts stay in `findings(pr)`. The next merge clears only ids that are also in the new file. The rest are listed as "not in file" drafts with anchors from the dead run, and the UI can accept them.
  - The user resumes such a job and cancels it while it is queued → `cancel` sets `CANCELLED`, the handler never runs, the drafts stay and the job can no longer be resumed.
  - The cleanup deletes the run directory after 30 days → nothing is discarded unless someone attempts the resume that fails `RUN_DIRECTORY_GONE`.
- **Fix:** discard in the queue's cancel path for a job that is not running, in the cleanup, and when a new review of the same PR starts (the drafts of every other job that has no promoted file).
- **Confirmed:** by reading. No test covers these endings.

**F11-2 - low - one job's discard removes a draft that a resumable job shares**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/SqliteFindings.java:189-206`
- **Scenario:** job A is interrupted with a draft for `W1`. Job B submits `W1` (same row and key) and ends needs-attention → the row is deleted, though A is still resumable. A's submission is still recorded, so its merge restores the finding under a new key.
- **Fix:** delete only rows that no other resumable job submitted, or accept and document it.
- **Confirmed:** by reading.

**F11-3 - low - a canary that always reaches its time limit is paid for at every start**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/canary/CanaryProbe.java:155-170`, `modules/app/src/main/java/dev/joao/skeptic/app/api/preflight/PreflightService.java:145-160`
- **Scenario:** `claude` hangs to the five-minute limit (a login prompt, a network fault) → `TIMEOUT` is never recorded → `firstRunReason` finds no result at each start and runs it again. F6-3 stopped exactly this for failures.
- **Fix:** record a `TIMEOUT` as a failure after the second in a row, or keep "stopped" for `RUNNER_CLOSED` and a cancel only.
- **Confirmed:** by reading.

## Cross-cutting

**X-1 - medium - the contract's human finding and the editor's finding do not fit**
- **Where:** `contracts/openapi.yaml` (`NewFinding`, `FindingEdit.text`), `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/edit/NewFinding.java:20-27`, `frontend/src/features/edits/AddFindingForm.tsx:41-44`
- **Defect:** the UI sends a title and a Markdown body of up to 20,000 characters. The editor wants one-line `Where`, `What`, `Failure` (required outside Nitpicks, R012) and `Rule`. There is no editor operation for a text edit of an existing finding.
- **Scenario:** the user adds a Warning with a three-paragraph body and exports → the export has to invent `Failure` and `Rule` and flatten the body, or `insertFinding` refuses. "Edit title and text" has no way into the file at all.
- **Fix:** decide before APP-3: either the form asks for the skill's fields, or the editor gets a body form and a `replaceText` operation. Say in DESIGN §7.8 what a `text` edit does at export.
- **Confirmed:** by reading.

**X-2 - low - a human pass cannot change the Verdict section**
- **Where:** `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/edit/ReviewFileEditor.java`
- **Scenario:** the user voids the only Blocker and exports with verdict Approve → the log entry and the metadata row can say Approve, the `## Verdict` section still says Request Changes.
- **Fix:** add a `setVerdict` that updates the row and the section together.
- **Confirmed:** by reading. Whether the lint compares the three was not checked.

**X-3 - low - text a human types can add ids the log must then cover**
- **Where:** `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/edit/LogEntryAppender.java:72-80`
- **Scenario:** a new finding's title says "Same as 17000-B2 in the other PR" → `idsNeedingRows` now includes `17000-B2` → the export must write a disposition row for another PR's finding or be refused.
- **Fix:** refuse or escape id-shaped tokens in human text at the API.
- **Confirmed:** by running (`idsNeedingRows` lists `17000-B2`).

**Conventions - hold.** Each commit touches only its brief's paths. The new packages are `@NullMarked`, public API is outside `.internal`, no cross-module `.internal` import was added, and no process is started outside `ProcessRunner`.

## Test counts observed

From `modules/<m>/build/test-results/*/*.xml` after `bin/check` (exit 0, every module's XML rewritten by this run).

| Module | Suites | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| core | 9 | 148 | 0 | 0 | 1 |
| cli | 8 | 106 | 0 | 0 | 0 |
| git | 11 | 132 | 0 | 0 | 0 |
| ai | 27 | 264 | 0 | 0 | 0 |
| mcp | 30 | 311 | 0 | 0 | 0 |
| jobs | 9 | 102 | 0 | 0 | 0 |
| findings | 12 | 168 | 0 | 0 | 0 |
| workflows | 18 | 166 | 0 | 0 | 0 |
| app | 50 | 366 | 0 | 0 | 0 |
| analyse | 8 | 54 | 0 | 0 | 0 |
| reviewfile | 12 | 116 | 0 | 0 | 0 |
| store | 2 | 26 | 0 | 0 | 0 |
| graph, index, overlay | 1 each | 22 each | 0 | 0 | 0 |

Frontend, from the `bin/check` output: Vitest 19 files and 207 tests passed, Playwright 4 passed, the CSP check and the OpenAPI lint passed (2 warnings), MCP schemas valid.

Older XML that this run did not refresh: `ai` skill test (4 December), `workflows` skill test (7 December), `reviewfile` corpus test (4 December). There is no XML for `reviewfile` `skillTest` or `findings` `corpusTest`.

## Not checked

- **Lint cleanliness of the editor's output.** `EditLintSkillTest` needs the skill under `~/.claude-optz`, which matches the `~/.claude*` path I was told not to read, and `skillTest` is not among the commands the prompt allows. No XML of it exists. The claim "11 lint-checked" is unverified, and so is whether the lint accepts the `Severity` line, compares status lines with rows, or compares the three verdicts.
- **The corpus resolution rate (81.9%).** `corpusTest` reads the user's real review files. Not run.
- **`human pass` against the lint.** Disabled until SKL-2, as the brief allows.
- **Mutations.** I could not edit, so "able to fail" is judged from the assertions.
- **N2-1 and N2-2 through the merge.** Reproduced on the service alone. The merger does not call it yet.
- **F11-1.** Traced in code, not reproduced. A harness needs SQLite and the queue.
- **U3-1 and U3-3.** No large-file or TypeScript-file run in a browser.
- **Real git under the anchors.** Only the fake was exercised.
- **Live behaviour.** No `claude`, `gh` or network. The sleep behaviour of `System.nanoTime` is taken from the code comment.

## Verdict

- **RVF-3: sound with fixes.** Settle R3-1 and X-1 before APP-3 writes exports. R3-2 to R3-5 are small input checks. The lint claim needs a run of `:reviewfile:skillTest` by someone allowed to.
- **FIN-2: sound with fixes.** Fix N2-1 and decide N2-2 before FIN-3 calls the service from the merge. N2-3 and N2-4 can ride with FIN-3.
- **UI-3: sound with fixes.** The security side holds. Add a large-diff limit (U3-1) before the workspace is used on real netspring PRs.
- **UI-6: sound with fixes.** U6-1 needs the contract's refusal code, which APP-3 owns.
- **FIX-11: sound with fixes.** Ten of the assigned findings are closed. F9-1 needs the three remaining discard paths (F11-1) before the UI offers "accept" on drafts.
