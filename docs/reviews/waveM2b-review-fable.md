# Wave M2b review

Scope: `2d72dc6^..40d4514` on `master`, read at `b63f366`. I read the six briefs, the M2a review, DESIGN §5, §7.7-7.9, §13 and §14, the module READMEs and the main sources the wave added or changed. Nothing in the repository was changed.

What I ran:
- `CI=true ./gradlew check` (exit 0).
- A scratch harness against the compiled `findings` classes and test fixtures (FIN-3 and X-1).
- Scratch harnesses against the compiled `index`, `graph` and `reviewfile` classes.

How findings are marked:
- **Confirmed by running** - the Gradle run or a scratch experiment showed it.
- **Confirmed by reading** - the path was traced in code but not executed.
- **Suspicion** - it could not be proved either way.

No blocker. Six things matter most:

- **Every export fails the real linter until SKL-2 lands, and a pending edit then blocks every review of its PR (W-1, high).** The app is wired with `human pass` and the user's `review_lint.py`, which does not accept that kind yet.
- **One unresolved type name with an annotation fails the index of a whole commit (I-1, high).**
- **The merge never closes a finding, so the UI offers edits on findings the agent already fixed, and such an edit makes every later export and review refuse (X-1 and W-2, medium).**
- **The PR page is mounted against an API its forms do not fit (A-1, medium).** Add and accept answer 400, and a body edit is dropped with a 200.
- **A text edit can delete half a fenced code block from the review file, with no backup (E-1, medium).**
- **The F11-1 fix has no effect in the running app (N12-1, medium).** The hook exists, but the review handler does not implement it and the cleanup gets no sink.

## FIN-3 - pending edits, export, merger anchors

**What holds:**
- An export is all or nothing on the normal paths. A lint failure, a conflict, an undone edit and a refused edit each write nothing and leave the edits pending. I read the tests for each, and they can fail.
- New ids come from the file as read under the per-PR lock, and the byte check covers writers outside it. `ConcurrentExportTest` fails without the lock: the second export would get a `Conflict`.
- User text is checked before it is stored: one line, no control characters, no field markers, length caps. The void reason has `|` replaced. I found no way for an edit to add a heading, a table row or a second field.

**E-1 - medium - a text edit deletes the lines under a field, including half of a fenced block**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/FieldEditor.java:97-100`, `:112-115`
- **Defect:** every non-blank line after the edited field that is not a field or a heading is removed as a "continuation", up to the first blank line.
- **Scenario:** `301-W1` has a fenced Java block with a blank line in it directly under `What`. The user edits `What` and exports → the block's opening fence and first line are gone, `return v;` and the closing fence stay. The export succeeds and passes the documented-rules lint. The dangling fence now opens a code block over the rest of the finding.
- **Fix:** remove only indented lines that are not a fence, or refuse a text edit of a field followed by a fence. Keep the pre-export bytes somewhere: an export job has no run directory, so DESIGN §7.7's "`previous.md` stays as the backup" does not hold for it.
- **Confirmed:** by running.

**E-2 - medium - a finding added on a newer head is logged at the old head, so the next merge reads its `Where` at the wrong commit**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExportPass.java:313-337`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java:315-339`, `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/EditsController.java:121-123`
- **Defect:** the add anchors at the latest synced head, but the `human pass` entry is written `@ <Reviewed at head>` of the file, and the export does not store `merged_where`.
- **Scenario:** the file was reviewed at `h1`, the PR moves to `h2` and is synced. The user adds a finding on `Foo.java:120` of `h2` and starts a re-review → the export writes `human pass @ h1` → after the review, the merge finds the finding only in the file, takes the human pass entry as where it was raised, reads line 120 at `h1` and remaps it to `h2` → the anchor sits on other code, marked mapped or moved. The user's stated anchor is replaced.
- **Fix:** keep the stated anchor of a `HUMAN` finding while its `Where` is unchanged (set `merged_where` in `ExporterImpl.store`), or refuse an add at a head other than the file's.
- **Confirmed:** by reading.

**E-3 - low - text may name the id of an agent draft that no file has, and the export is then refused until the edit is undone**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/edits/SqlitePendingEdits.java:403-414`
- **Defect:** `checkIds` treats every `file_id` in the store as known, drafts included.
- **Scenario:** a draft `301-W9` exists. The user retitles `301-W1` to "Same root cause as 301-W9" → recorded → export answers `Refused: no earlier disposition for 301-W9 to carry into the new log entry`. Every later export of the PR does too, and through WF-3 every review ends `EXPORT_REFUSED`.
- **Fix:** count as known only ids that are not `DRAFT`, or check against the file at edit time.
- **Confirmed:** by running.

**E-4 - low - a value with a middle dot does not read back as itself on the next edit**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/FieldEditor.java:92-95`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/edits/HumanText.java:28-44`
- **Scenario:** `What` is set to `first half · second half` and exported. A second edit sets it to `replaced` → the file says `**What:** replaced · second half`.
- **Fix:** refuse `·` in a value, or cut at `·` only when a field marker follows it.
- **Confirmed:** by running.

**E-5 - low - the file is renamed into place before the transaction commits**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExporterImpl.java:154-184`
- **Defect:** a failed commit, or a process killed between the rename and the commit, leaves the file exported and every edit still `PENDING`.
- **Scenario:** launchd stops the app in that window → the export job is re-run at start-up (a deterministic job) → an added finding is written a second time under a new id, and a void is refused as "no longer in the Findings section".
- **Fix:** record the staged file's hash with the edits before promoting, and on the next export treat a file that already has that hash as exported.
- **Confirmed:** by reading.

**E-6 - low - an agent's `submit_disposition` replaces the human disposition row when the review job did the export**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/SqliteFindings.java:233-238`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExporterImpl.java:218-228`
- **Scenario:** a review exports a void of `301-W1` under its own job id (`by = human`, `merged = 1`), then the agent submits a disposition for `301-W1` → delete and insert on the same `(file_id, job_id)` → the row is the agent's, unmerged. If the review is then cancelled, the void has no merged disposition at all.
- **Fix:** key the human rows by a separate id (the edit id), or have the sink leave a `human` row alone.
- **Confirmed:** by reading.

**E-7 - low - an export never changes the verdict**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExportPass.java:314`, `:336-338`
- **Scenario:** the user voids the only Blocker → the human pass entry, the metadata row and `## Verdict` all still say Request Changes. FIX-12 added `setVerdict`, but nothing calls it and no edit kind carries a verdict.
- **Fix:** add a verdict edit, or say in DESIGN §7.8 that a human pass keeps the verdict.
- **Confirmed:** by reading.

## APP-3 - workspace API, contract, PR page

**What holds:**
- `/api/code/{sha}/file` reads only commits a synced snapshot pinned, and the path is a `RepoPath`. `CodeApiTest` covers both refusals.
- Every `POST`, `PUT` and `PATCH` passes `SessionTokenFilter`, which checks by method on the decoded path. Only `POST /api/session` and `/mcp` are exempt.
- Untrusted text leaves as JSON strings only.
- The export endpoint only enqueues. No request thread runs the exporter.

**A-1 - medium - the mounted forms do not fit the API they now call**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/EditsController.java:236-250`, `:252-283`, `contracts/openapi.yaml:1372-1376`, `:1405-1409`, `frontend/src/features/edits/AddFindingForm.tsx:42`, `frontend/src/features/edits/FindingActions.tsx:34`, `:81`
- **Defect:** the page sends `{title, body, anchor}`, `{accept: true}` and `{text: {title, body}}`. The contract keeps `body` as "ignored" so the forms compile.
- **Scenario:**
  - Add a finding → 400 (`where is required; what is required; rule is required`).
  - Accept a draft → 400.
  - Edit a finding's body → 200, and a title-only text edit is recorded with the body discarded. The bar shows a pending text edit, and the export writes a "Text edited by the reviewer" row that changes nothing.
- **Fix:** answer 400 when `body` is present, until the form moves to the skill's fields. Hide add, accept and the body editor on the PR page until then.
- **Confirmed:** by reading. The Vitest and Playwright runs use mocks.

**A-2 - low - a PR whose diff is over 16 MiB has no workspace**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/diff/PrDiffs.java:48`, `modules/app/src/main/java/dev/joao/skeptic/app/api/diff/DiffController.java:112-114`
- **Defect:** the `tooLarge` flag is per file, after the whole diff was read. `RealDiffSource` throws `InfrastructureException` past `MAX_DIFF_BYTES`, which reaches the advice as a 500 "Unexpected failure".
- **Scenario:** a PR regenerates a large lock file or golden data → `/files`, `/diff` and `/viewed` all answer 500, and nothing is cached, so every request runs `git diff` again to the cap.
- **Fix:** serve the file list from `git diff --numstat` or `--raw`, and read hunks per file with a path filter. At least map the failure to a problem with a code the UI can show.
- **Confirmed:** by reading.

**A-3 - low - work per request grows with history**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/diff/DiffController.java:118-121`, `:221-229`, `modules/app/src/main/java/dev/joao/skeptic/app/api/prs/PrHeads.java:60-70`
- **Scenario:** `/files` reads the size and the whole blob of every file marked viewed, on every call. Each `/api/code/{sha}/file` loads the history of every PR ever synced to build the pinned set.
- **Fix:** fingerprint by blob id from the tree, and look the sha up in the snapshot store with one indexed query.
- **Confirmed:** by reading.

**A-4 - low - a lint verdict can be cached under the wrong content, and outlives a linter change**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/ReviewFileLint.java:62-76`
- **Scenario:** the key is the hash of the bytes the caller read, but `exporter.refusal` reads the file again. A promotion between the two caches the new file's verdict under the old hash. After SKL-2 changes `review_lint.py`, a cached `FAILED` stays until the app restarts.
- **Fix:** pass the bytes to the exporter, and add the skill version or the script's hash to the key.
- **Confirmed:** by reading.

Notes:
- `POST /export` answers `PR_BUSY` while a review is queued or running. DESIGN §5.3 says a second writer queues. The queue would handle it.
- `/hints` serves an empty list, and `ViewedStore` creates its table outside a `ModuleSchema`. Both are in the tracker.
- `WorkspaceReviewFiles` repeats the review-file name rule of `workflows.internal.review.ReviewFiles`. The two agree today.

## WF-3 - export job, export before a review

**What holds:**
- The export runs inside the review job, before the review's prepare stage, under the queue's writer lock. A first run therefore always copies the exported file as `previous.md`. `ExportReReviewTest` checks the bytes.
- `ExportLockTest` uses the real queue and latches, and fails without `EXPORT` in the writer lock.
- Each ending has a test.

**W-1 - high - before SKL-2, every export fails the linter and a pending edit blocks every review of its PR**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/ExportWiring.java:34-36`, `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/FindingsApiConfig.java:32-35`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/export/ExportBeforeReview.java:115-120`
- **Defect:** the app exports as `HUMAN_PASS` and lints with the user's real `review_lint.py`. The READMEs and the tracker say the script accepts that kind only after SKL-2, which is `todo`.
- **Scenario:** the user changes a severity on the PR page (this works, see A-1) → an export job ends `NEEDS_ATTENTION: LINT_FAILED` → the user starts a review → `ExportBeforeReview` ends it `EXPORT_LINT_FAILED` before `claude` starts. No review of that PR can run until every edit is undone.
- **Fix:** gate export and the edit endpoints on a start-up probe of the linter (lint a tiny `human pass` file once). Until SKL-2, let a review run with the edits pending, as it does for `READ_ONLY`.
- **Confirmed:** by reading. I could not run the real linter, so its rejection of the kind is taken from the documents.

**W-2 - medium - one stale edit fails every later review of the PR**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/export/ExportBeforeReview.java:121-122`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExportPass.java:164-172`
- **Scenario:** during a 20-minute re-review the user voids `301-W2`. The re-review marks it Fixed and removes it from Findings → the next export is `Refused` ("no longer in the Findings section: undo its edits") → every later review ends `FAILED: EXPORT_REFUSED` until the user finds and undoes that edit. X-1 makes this common, because the store still says `OPEN`.
- **Fix:** let an edit of a finding the file has closed lapse (mark it `REPLACED` with a reason) and go on with the rest.
- **Confirmed:** by reading. `ExportTest.anEditOfAFindingALaterReviewRemovedRefusesTheExport` pins the refusal.

**W-3 - medium - an export can run between a review's interruption and its resume**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/EditsController.java:192-195`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/export/ExportHandler.java:98-131`
- **Defect:** "busy" means queued or running. `INTERRUPTED` and `BUDGET_EXCEEDED` are terminal for `JobStatus.isTerminal`, and the writer lock is free.
- **Scenario:** a review ends `BUDGET_EXCEEDED`. The user exports an edit, then resumes the review → the session read the old `previous.md`, the promotion compares the file with it → `PROMOTION_CONFLICT` after the rest of the budget is spent. `ExportBeforeReview` skips its own export on a resume for exactly this reason.
- **Fix:** refuse an export (API and handler) while the PR has a resumable review run, or say in the refusal that the user must restart, not resume.
- **Confirmed:** by reading.

Note: the WF-3 commit also changed `FindingsApiConfig`, `EditsApiTest` and removed `ExportJobHandler`, which are APP-3 paths outside its `owns` list. The changes are right (one handler, one exporter).

## IDX-1 - Java index

**What holds:**
- Symbol ids follow §9.3 for overloads, generics (erased to the bound), arrays, varargs, nested, anonymous and local types, constructors, fields and lambdas.
- I found no way to read or write outside the repository:
  - the tree walk does not follow links
  - a sha is used as a path only when it matches `[0-9a-f]{64}`
  - link names are sanitised and live under the run's work directory
- I found no way to run code from the indexed repository:
  - `-processorpath` is only the pinned Immutables jar, taken by Skeptic's sha and re-hashed
  - the style pre-compile uses `-proc:none`
  - JDT runs no processors
  - arguments go through `ProcessRunner` with one argfile and absolute paths
- SQL uses bound parameters only, and search uses `instr`.

Paths below are under `modules/index/src/main/java/dev/joao/skeptic/index/`.

**I-1 - high - an id built from source text can hold whitespace, and the exception fails the whole commit**
- **Where:** `internal/extract/FactExtractor.java:566-583`, `:304-313`, `:829-833`, `JavaIndexer.java:127`
- **Scenario:** a file has `Object o = new @T Missing();` with `Missing` unresolved → the fallback name is `@T Missing` → `IllegalArgumentException: whitespace in symbol id` → the commit is `FAILED` with no rows. A type declared in two files with an annotated array parameter fails the same way. One line in a PR removes code intelligence for its head.
- **Fix:** build fallback names from the name node only, and catch per unit so one bad unit becomes a note.
- **Confirmed:** by running both inputs.

**I-2 - medium - an `Error` from JDT escapes `index()`**
- **Where:** `JavaIndexer.java:92`
- **Scenario:** a file chains `.a()` 20,000 times → `StackOverflowError` in the bind → the commit is marked `FAILED` and the Error reaches the caller's thread. The class says it never throws for a bad tree.
- **Fix:** catch `StackOverflowError` around the bind, record the reason and return the report. Consider a thread with a larger stack.
- **Confirmed:** by running.

**I-3 - medium - no override edge for an interface method implemented by inheritance**
- **Where:** `internal/extract/Overrides.java:22-48`, `internal/extract/FactExtractor.java:290-294`
- **Scenario:** `interface I { void m(); }`, `class B { public void m() {} }`, `class C extends B implements I {}` and a call `i.m()` → no edge from `B#m` to `I#m` → dispatch expansion never reaches `B#m`, so its callers through `I` are missing. The GRF-1 review reached the same gap from the graph side.
- **Fix:** per source type, resolve the inherited implementation of each abstract super-interface method and emit an edge from it.
- **Confirmed:** by running.

**I-4 - medium - the super-constructor reference of an anonymous class uses substituted types**
- **Where:** `internal/extract/FactExtractor.java:541-542`
- **Scenario:** `class G<T> { G(T t) {} }` and `new G<String>("x") { }` → the target is `p.G#G(java.lang.String)`, while the declaration is `p.G#G(java.lang.Object)`. The reference dangles.
- **Fix:** take the id from the superclass constructor's declaration.
- **Confirmed:** by running.

**I-5 - low - a qualified name declared in two files is merged silently**
- **Where:** `internal/db/IndexWriter.java:202`, `internal/extract/FactExtractor.java:228-231`
- **Scenario:** `a/X.java` and `b/X.java` both declare `p.X` → the second type is dropped by `INSERT OR IGNORE`, and its methods are stored with unqualified parameter names under the first file's type.
- **Fix:** skip the second declaration with a note, and use the erasure format in the fallback.
- **Confirmed:** by running.

**I-6 - medium - `prune` can delete a commit that is being indexed**
- **Where:** `IndexStore.java:150-156`, `:79-80`, `:106-107`, `modules/index/src/main/resources/db/index/V1__index.sql:5`
- **Scenario:** prune runs with a `keep` set without the commit in flight → its rows go, the writer keeps inserting orphans, then `ready` and `failed` both throw on the missing row. The id is reused (no `AUTOINCREMENT`), so the next commit's first run hits a key conflict.
- **Fix:** skip `INDEXING` rows in `prune`, tolerate a missing row, use `AUTOINCREMENT`.
- **Confirmed:** by reading. No index job is wired yet.

**I-7 - medium - a failed `git ls-tree` gives a `READY` index of zero files**
- **Where:** `SourceExport.java:22-27`, `modules/git/src/main/java/dev/joao/skeptic/git/internal/RealGitObjects.java:152-166`
- **Scenario:** `ls-tree` passes its 30 s timeout under load → `files` is empty → the commit is `READY` with resolution 1.0 and every query answers "no callers".
- **Fix:** fail the export when the listing fails, or treat zero files as failed.
- **Confirmed:** by reading.

**I-8 - low - re-indexing drops a `READY` commit before the new run succeeds**
- **Where:** `IndexStore.java:45-47`
- **Scenario:** a re-index of a good commit fails (I-1, I-2) → the commit is `FAILED` and the good facts are gone.
- **Fix:** write under a new row and swap on `ready`.
- **Confirmed:** by reading.

**I-9 - low - link names and the artefact count from the PR's `maven_install.json` are unbounded**
- **Where:** `internal/classpath/ClasspathBuilder.java:75-79`
- **Scenario:** an artefact key over 255 bytes with a cached sha → the link and the copy both fail → `UncheckedIOException` → the commit fails. A million keys on one sha make a million links.
- **Fix:** truncate names with a hash suffix and cap the count.
- **Confirmed:** by reading.

**I-10 - low - two acceptance checks are weaker than they read**
- **Where:** `modules/index/src/test/java/dev/joao/skeptic/index/NetspringSmokeTest.java:132`, `modules/index/src/test/java/dev/joao/skeptic/index/MinispringIndexTest.java`, `IndexReport.java:23`
- **Defect:**
  - The heap assertion cannot fail under `-Xmx2g`.
  - `MinispringIndexTest` compares through `normalise()`, because `fixtures/minispring/expected.json` still uses simple parameter names. It checks 4 call edges and that 21 entry points exist, and it does not read the `compilation` and `examples` sections. A wrong package in an erasure would pass.
  - `heapPeakBytes` is documented as a sum of pool peaks, which it is not.
- **Fix:** align `expected.json` with §9.3 ids (already requested in the tracker) and compare without normalising.
- **Confirmed:** by reading.

## GRF-1 - `CodeIntel` queries

**What holds:**
- Dispatch is transitive.
- Diamonds and cycles terminate.
- The depth clamp has no off-by-one.
- A lambda's caller is its enclosing method.
- Unresolved targets stay `NAME` and are not expanded.
- `EntryPaths` runs from the entry point down, as the coordinator's contract fix expects.
- The tests assert exact tuples.

Paths below are under `modules/graph/src/main/java/dev/joao/skeptic/graph/`.

**G-1 - medium - `super.m()` is expanded as a virtual call**
- **Where:** `internal/query/CallGraph.java:75`
- **Scenario:** `A#m` and `B#m` override `Base#m` and each call `super.m()`. `E#e` calls `B#m` → `callers(A#m)` lists `A#m` itself and `B#m` as `DISPATCH via Base#m`, and `pathsToEntryPoints(A#m)` returns `E#e → B#m → A#m`, which cannot execute.
- **Fix:** mark super calls in the facts (a `core.code` change), then skip expansion for them.
- **Confirmed:** by running.

**G-2 - medium - the result cap bounds the output, not the work**
- **Where:** `internal/query/CallerSearch.java:74-79`, `:106`
- **Scenario:** a symbol with 20,000 direct callers under `GraphLimits(16, 2, 5)` → 2 sites returned after 40,005 `CodeFacts` calls. A path search with the defaults makes 80,005 calls and returns nothing.
- **Fix:** check the cap while filling the level, and close over containers only for the sites kept.
- **Confirmed:** by running.

**G-3 - medium - truncation is computed and then dropped**
- **Where:** `GraphCodeIntel.java:87`, `:125`
- **Scenario:** a symbol with 1,500 callers returns exactly 1,000. A path search that stops at `maxNodes` returns no path. Both read as complete answers, which DESIGN §9.4 says must never look like dead code.
- **Fix:** carry `truncated` in the result (a `core.code` change).
- **Confirmed:** by reading.

**G-4 - medium - the graph diff reports unchanged calls as removed and added when a lambda is inserted**
- **Where:** `internal/diff/EdgeDiff.java:45`
- **Scenario:** the base has `M#m$lambda1 → H#h`. The head adds a lambda above it → `removed: $lambda1 → H#h`, `added: $lambda2 → H#h`.
- **Fix:** for the diff, attribute lambda and anonymous-class edges to the nearest named method.
- **Confirmed:** by running.

**G-5 - medium - the diff loads every call edge of both commits, even with a symbol filter, and has no cap**
- **Where:** `internal/diff/EdgeDiff.java:45`
- **Scenario:** a graph diff for one symbol on a netspring-sized index scans the reference table twice and builds two sets of about a million edges in the app JVM.
- **Fix:** with a symbol, start from `referencesFrom` and `referencesTo`. Cap the result.
- **Confirmed:** by reading. The size is an estimate.

**G-6 - low - `callees` dead-ends at an anonymous class**
- **Where:** `GraphCodeIntel.java:91`
- **Scenario:** `run()` creates `new Runnable(){ run(){ helper(); } }` → `callees(run)` is `[O$1]` and `callees(O$1)` is empty.
- **Fix:** list the class's methods for a `CONTAINS_CLASS` target.
- **Confirmed:** by running.

**G-7 - low - every `callers` and path query loads the commit's whole entry-point list**
- **Where:** `GraphCodeIntel.java:85`
- **Fix:** cache the set per `READY` commit.
- **Confirmed:** by reading.

**G-8 - low - the README names a test file that ff47342 moved**
- **Where:** `modules/graph/README.md:30`
- **Confirmed:** by reading.

**G-9 - suspicion, low - an unindexed or failed commit gives an empty diff**
- **Where:** `internal/diff/EdgeDiff.java:27`
- **Scenario:** the head index is `FAILED` (I-1 makes this likely) → the diff is empty, which reads as "no calls changed". No consumer exists yet to show that the status is checked first.

## FIX-12 - M2a backend findings

| ID | Verdict | Evidence |
|---|---|---|
| R3-1 | fixed, one gap (N12-3) | `ReviewFileViewBuilder.java:66-97`: the `Severity` line, else the newest "Severity changed" row, else the letter |
| R3-2 | fixed | `Blocks.java:36`, and `FindingEditor.java:75-77` refuses another PR number |
| R3-3 | fixed | `Blocks.java:187-195`. Ran: no throw. Side effect in N12-6 |
| R3-4 | fixed | `Blocks.java:39`: `\R` or any control character but tab, on every single-line value |
| R3-5 | fixed | `Blocks.java:41-42`, `FindingEditor.java:63-68`. Ran: `**Status**` in `Failure` is refused |
| R3-6 | fixed, one gap (N12-4) | `FindingEditor.java:151-189` keeps the tail |
| R3-7 | fixed | `Blocks.java:112-115` matches by prefix |
| R3-8 | fixed | `LogEntryAppender.java:155-173` sets `Status` from the row |
| X-2 | fixed in the editor, unused | `VerdictEditor.java:22-52`. See E-7 |
| N2-1 | fixed | `WhereGrammar.java:17-20` (loop), length cap 16,384, 100 ranges per location |
| N2-2 | worked around in the merger | `FindingMergerImpl.java:311-316`. The service is unchanged |
| N2-3 | fixed | `AnchorServiceImpl.java:123-132`: `ENTRY_NOT_FOUND` gives no anchor |
| N2-4 | mostly fixed | Per-file failures are held. The current-head diff and `git.resolve` still throw, and the merger catches both |
| F11-1 | **not fixed in the app** | N12-1 |
| F11-2 | not fixed | `SqliteFindings.java:189-206` unchanged, not documented as accepted |
| F11-3 | fixed | `PreflightCanary.java:137-142`, `FilePreflightLedger.java:76-110` |
| F7-3 | not fixed | `DiffCache` and `CachedDiffs` untouched |
| F7-4 | fixed, latent | `FindingQuota.java:57-67`. The app still passes `StoredCounts.NONE` |
| F8-1 | fixed | `Leftovers.java:204-207` |
| F8-2 | **mechanism only** | N12-2 |
| F9-3, X4-2 | not fixed | No change in this wave |
| `stdoutFile` cap | fixed, latent | `JdkProcessRunner.java:51-73`. See N12-5 |
| `PreflightCanary.run` directory | fixed | `PreflightCanary.java:153-167` |
| `MainClone.fetch` parameter | fixed | `MainClone.java:47` |

The tracker row lists what was done, not what stayed open (F11-2, F7-3, F9-3, X4-2 and the two hooks that are not wired).

**N12-1 - medium - the F11-1 fixes have no effect in the app**
- **Where:** `modules/jobs/src/main/java/dev/joao/skeptic/jobs/JobHandler.java:42`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/export/ExportBeforeReview.java:138-140`, `modules/app/src/main/java/dev/joao/skeptic/app/wiring/WorkflowsWiring.java:104-110`
- **Defect:** `ReviewHandler` does not override `abandoned`, so the wrapper forwards to a no-op. The app builds the cleanup's ports without the drafts sink.
- **Scenario:** a review ends `INTERRUPTED` with live drafts, is resumed and cancelled while queued → `abandoned` runs and discards nothing. After 30 days the cleanup deletes the run directory and discards nothing. The drafts stay listed and can be accepted, as F11-1 described.
- **Fix:** implement `ReviewHandler.abandoned` with `discardDrafts(job)`, pass the sink in `WorkflowsWiring`, and add a wiring test in `app`.
- **Confirmed:** by reading (no `abandoned` in `ReviewHandler`). `AbandonedJobTest` and `RunDirectoryCleanupTest` use stubs and cannot see this.

**N12-2 - low - the F8-2 start-up sweep has no caller**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/runner/RunLeftovers.java:22`
- **Scenario:** a process that escaped the run survives a restart and the resume, as before.
- **Fix:** call it for each interrupted review's run root at start-up.
- **Confirmed:** by reading.

**N12-3 - low - a `Severity` line beats a newer severity change in the log**
- **Where:** `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/ReviewFileViewBuilder.java:84-86`
- **Scenario:** an export sets `201-W2` to Blocker. A later pass logs `Severity changed from Blocker to Warning` and leaves the line → the view says `BLOCKER`. On a finding with no line, any rationale that starts with "Severity changed from Nitpick to Blocker" sets the severity.
- **Fix:** prefer a row from an entry newer than the line, and require the row's "from" to match.
- **Confirmed:** by running both cases.

**N12-4 - low - removing a finding whose last field wraps leaves a fragment**
- **Where:** `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/edit/FindingEditor.java:166-189`
- **Scenario:** the `Rule` line continues on an unindented next line → `removeFinding` leaves that line under the section heading.
- **Fix:** treat non-blank lines directly after a field line as part of the finding.
- **Confirmed:** by running.

**N12-5 - low - a failed write to the `stdoutFile` stalls the child and is reported as a timeout**
- **Where:** `modules/cli/src/main/java/dev/joao/skeptic/cli/internal/JdkProcessRunner.java:186-193`, `:95-98`
- **Scenario:** the disk fills → the reader thread ends, the pipe fills, the child blocks for the whole timeout, and the write error is lost.
- **Fix:** on a sink failure, kill the tree and throw `InfrastructureException` with the cause.
- **Confirmed:** by reading. Latent: nothing in main uses `stdoutToFile`.

Suspicions:
- **N12-6 - low.** One id-shaped token with more than six digits after the letter blocks every insert of that letter and every `appendLogEntry`, so the file can never be exported until it is edited by hand. Ran the refusal. Whether the linter counts such a token was not checked.
- **N12-7 - low.** Canary timeout notes never expire, so two timeouts months apart record a failure.
- **N12-8 - low.** The sweep still kills a launchd-parented process that names the run root in its arguments, such as an editor opened on a run log.

## Cross-cutting

**X-1 - medium - the merge never closes a finding, and this wave makes the store's status decide what the user may edit**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java:237`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/edits/SqlitePendingEdits.java:61-64`, `:134`, `:162`, `:209`
- **Defect:** the upsert keeps any status that is not `DRAFT`, and nothing visits findings that left the file. Only a human void ever sets a closed status. No production code writes `FIXED`: the one test that needs it sets it with SQL.
- **Scenario:** a re-review marks `301-W2` Fixed and removes it from Findings → after the merge its status is still `OPEN` → the workspace lists it as open, counts it on its file, and `PendingEdits` accepts a severity change, a text edit or a void → the export refuses (W-2). The other way round, a finding the user voided that the agent raises again under the same id stays `VOIDED` while the file says Open.
- **Fix:** in the merge, set the status of every finding of the PR from the file: in Findings means `OPEN` or `REGRESSED`, else the newest log disposition.
- **Confirmed:** by running (status `OPEN` after merging a file without the finding, and the edit was recorded).

**Conventions - hold, with notes.**
- New packages are `@NullMarked`, public API is outside `.internal`, and I found no `.internal` import across modules.
- Jackson is `tools.jackson` throughout. `FindingJson` and `CodeController` use `com.fasterxml.jackson.annotation`, which is the annotations artefact Jackson 3 keeps.
- `findings` and `index` use `org.springframework.jdbc` as a library, as earlier waves do. No Spring annotations outside `app`.
- No new process start outside `ProcessRunner`, and time goes through `Clock`.

## Test counts observed

From `modules/<m>/build/test-results/*/*.xml`. My Gradle run re-ran only `app` and `workflows`. The other modules were up to date, so their XML is from the coordinator's run earlier on 8 December.

| Module | Suites | Tests | Failures | Errors | Skipped | Written by |
|---|---|---|---|---|---|---|
| core | 9 | 148 | 0 | 0 | 1 | earlier run |
| cli | 8 | 110 | 0 | 0 | 0 | earlier run |
| git | 12 | 133 | 0 | 0 | 0 | earlier run |
| ai | 27 | 271 | 0 | 0 | 0 | earlier run |
| mcp | 30 | 313 | 0 | 0 | 0 | earlier run |
| jobs | 10 | 107 | 0 | 0 | 0 | earlier run |
| findings | 18 | 224 | 0 | 0 | 0 | earlier run |
| reviewfile | 14 | 146 | 0 | 0 | 0 | earlier run |
| index | 12 | 101 | 0 | 0 | 0 | earlier run |
| graph | 8 | 87 | 0 | 0 | 0 | earlier run |
| analyse | 8 | 54 | 0 | 0 | 0 | earlier run |
| store | 2 | 26 | 0 | 0 | 0 | earlier run |
| overlay | 1 | 22 | 0 | 0 | 0 | earlier run |
| workflows | 23 | 201 | 0 | 0 | 0 | this review |
| app | 59 | 412 | 0 | 0 | 0 | this review |

Older XML not refreshed: `ai` skill test (4 December), `workflows` skill test (7 December, 2 tests), `reviewfile` corpus test (4 December). There is no XML for `findings` `skillTest` or `index` `netspringTest`.

## Not checked

- **The real linter.** `skillTest` needs the skill under a `~/.claude*` path I was told not to read. Unverified: that exported files lint clean as a `re-review`, that `human pass` is rejected today (W-1 rests on the documents), and how the linter treats E-1's dangling fence or N12-6's long id.
- **The frontend gate.** I ran `./gradlew check`, not `bin/check`, so the frontend lint, Vitest, Playwright and the OpenAPI lint were not run. A-1 is from reading the forms and the controller.
- **Netspring.** No `netspringTest` run. The tracker's time, heap and resolution figures, and the graph's query counts on a real index (G-2, G-5, G-7), are unverified.
- **E-2, E-5, E-6, W-3, I-6, I-7, N12-1.** Traced in code, not reproduced. Each needs git, the queue or a crash at a chosen point.
- **Mutations.** I could not edit, so "able to fail" is judged from the assertions.
- **The Immutables processor against hostile sources.** Only the argument and path handling was read.
- **Live behaviour.** No `claude`, `gh` or network, and the installed app was not touched.

## Verdict

- **FIN-3: sound with fixes.** The export's core guarantees hold. Fix E-1 before users edit real files, and E-2 before human findings are trusted across heads.
- **APP-3: sound with fixes.** The security side holds. A-1 should be closed, or the forms hidden, before the PR page is used.
- **WF-3: sound with fixes.** The design choice (export inside the review job) is right. W-1 must be settled before the installed app is updated. W-2 and W-3 need a rule for stale edits and for resumable reviews.
- **IDX-1: sound with fixes.** The security side holds and ids are right on the normal paths. I-1 and I-2 let one file fail a commit, and I-3 loses real dispatch edges. Fix them before the index feeds the MCP tools.
- **GRF-1: sound with fixes.** G-1 to G-5 before the queries are exposed. G-1 and G-3 need `core.code` changes.
- **FIX-12: sound with fixes.** The reviewfile and anchor items are fixed. F11-1 and F8-2 are mechanisms without wiring (N12-1, N12-2), and five items were not reached and are not logged as open.
