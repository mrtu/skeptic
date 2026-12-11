# Wave THR review - THR-1 to THR-7, FIX-31, FIX-32

Reviewed at `460bb2ef` (scope `c236c31c..ce0dd182`). I read the backend paths myself and gave three slices to sub-reviewers (THR-6, THR-7 with FIX-31's frontend, and the findings export, merge and backfill), then re-read their main claims at the cited lines. Builds and experiments ran in a clean clone, `/tmp/skeptic-thr-review`, each under `bin/build-slot`. Nothing in the repository, `~/.skeptic` or the installed app was touched.

**Confirmed how:** *run* = I ran something that shows it. *read* = I read the path end to end. *read (sub)* = a sub-reviewer read it and I checked the cited lines. *suspicion* = not confirmed.

**Paths:** `R/` = `/Users/joao.rodrigues/IdeaProjects/skeptic/`. `F/` = `R/modules/findings/src/main/java/dev/joao/skeptic/findings/`. `W/` = `R/modules/workflows/src/main/java/dev/joao/skeptic/workflows/`. `A/` = `R/modules/app/src/main/java/dev/joao/skeptic/app/`. `J/` = `R/modules/jobs/src/main/java/dev/joao/skeptic/jobs/`. `AI/` = `R/modules/ai/src/main/java/dev/joao/skeptic/ai/`. `S/` = `R/frontend/src/`.

## Summary

No blocker. Two high:
- **T4-1:** a reply that Skeptic stops (timeout, cancel, abort, shutdown) is charged 0 USD, so the PR cap does not see the costliest replies.
- **T6-1:** the open finding detail is not keyed by finding, so a draft message, an edit form or a void reason typed for finding A is sent to finding B.

The "proposals only" rule holds on every path I traced: the sink, the seal, the export, the merge and the rollback never turn a `PROPOSED` row into a change. The per-job limits are enforced in the store. The sandbox and token scoping are sound. The weak spots are money accounting, what a reopen and a rollback write into the review file, and frontend state that outlives its finding.

## THR contract (coordinator)

**C-1 - low** - `A/api/findings/ProposalsController.java:58`, `F/internal/edits/SqlitePendingEdits.java:556` - `confirmStale` is a bare boolean, not bound to the differences the user was shown (the rollback has a plan hash, the accept has nothing). Scenario: the dialog lists "its severity was warning, it is nit", a merge then rewrites the text, "Accept anyway" accepts over both. Fix: send a digest of `staleChanges` and answer `PROPOSAL_STALE` again when it moved. *read*

**C-2 - low** - `R/docs/design/finding-threads.md:61` and §8 still say `--effort low` and 1 USD, while the Decisions, the code and `/api/meta` say medium and 2 USD. Fix: update §2.2 and §8. *read*

## THR-1 - event log

**T1-1 - low** - `R/modules/findings/src/main/resources/db/findings/V12__finding_history.sql:52-60` (and V14 for `thread_message`) - the append-only triggers stop `UPDATE` and `DELETE`, but not `INSERT OR REPLACE`: with `recursive_triggers` off (the JDBC URL does not set it) a replace deletes the old row without firing the delete trigger. Scenario: `INSERT OR REPLACE INTO finding_event` with an existing id, or a new id on an existing `(finding_key, seq)`, rewrites history silently. No code does this today. Fix: `PRAGMA recursive_triggers = ON` on the connection, or a `BEFORE INSERT` trigger that raises on an existing id or seq. *run* (sqlite3 on V12's DDL: update, delete and upsert abort, both replaces succeed)

**T1-2 - low** - `F/internal/events/SnapshotJson.java:46-68` - the snapshot leaves out verdict, introduced, related anchors and flows, and a `before` built from a trigger row over 8,000 bytes loses What, Failure and Rule. Scenario: an accepted evidence proposal is exported, and its `EXPORTED` event shows no change and cannot be reverted. Fix: add related anchors, or say on the event that it changed something the snapshot does not hold. *read*

**T1-3 - low** - `F/internal/events/EventBackfill.java:101-112` - a file-only finding's backfilled `CREATED` is dated at its first merged disposition's job, or at migration time, and credited to `REVIEW_JOB` whoever wrote the row. Scenario: the timeline shows the finding created after its own edits. Fix: date it from the finding key's ULID. *read*

**T1-4 - low** - `F/internal/thread/SqliteAskSink.java:209`, `F/internal/edits/SqlitePendingEdits.java:446` - `PROPOSAL_MADE` and the agent's `MESSAGE_POSTED` carry no head though the scope pins one, and a scope keeps one note per finding, so two lapses of one finding in one export give one event with one edit ref. Fix: pass the head, and keep a list of refs. *read*

Checked and sound: every column of every watched table is in its capture trigger after V14 (*run*: a script compared `PRAGMA table_info` with each trigger, only `finding_submission.discarded` is left out, by design). No main code updates, deletes or replaces `finding_event` or `thread_message`. Every write to a watched table runs inside `EventScopes.within` in a transaction with a sensible actor (*read (sub)*, and my probe under T5-1 found none unattributed). A read of the log sweeps orphan changes, so `GET .../events` and `.../activity` can write: by design, noted.

## THR-2 - threads, proposals, rollback

**T2-1 - medium** - `F/internal/export/ExportPass.java:617-622` - a reopen inserts the block under the section of the stored severity, not of the id's letter. Scenario: the user makes `301-S1` a Warning and exports (the id keeps its section, DESIGN §95 R014 and §675), the finding is later closed, a reopen then writes `##### 301-S1` under `#### Warnings`. `DocumentedRulesLint` has no R014 and passes it. The real linter is documented to fail it (`R/fixtures/review-files/manifest.json:139`), which refuses the export and holds every other pending edit of the PR, and `ExportBeforeReview`, until the reopen is undone. Fix: insert under the id's letter, add R014 to `DocumentedRulesLint` and a probe case with a changed severity. *run* for the placement (scratch test), the real linter was not run

**T2-2 - medium** - `F/internal/FileText.java:25-34`, `R/modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/ReviewFileParserImpl.java:302-345` - the "stored block" is the parsed fields: the marker line only, with backticks, bold and link targets stripped. Scenario: (a) a reopen and `reopenAsNew` write the finding back without continuation lines, fenced code, backticks or URLs (my reopen run wrote `Where` without its backticks). (b) A rollback's `TEXT` edit puts the stripped old value over a formatted field. (c) `file_block_hash` hashes the same fields, so a re-review that rewrites a code block or a second line leaves proposals "not stale" and gives an empty rollback plan. Fix: store and hash the block's raw text, re-insert it verbatim, and list the loss as an approximation until then. *run* for the backticks, *read* for the rest

**T2-3 - medium (security)** - `F/internal/edits/SqliteRollbacks.java:313-328`, `F/internal/export/FieldEditor.java:67` - rollback edits are stored through `record` with none of the `HumanText` checks, and the title is written raw. Scenario: `submit_finding` accepts a title with a line break (the contract's validation is length only, `R/modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/SubmitFindingHandler.java:87`), so a draft's `CREATED` snapshot can hold `X\n- **Where:** Evil.java:1`. "Revert to here" on that event plans `TEXT{title}`, the export writes two lines, the read-back check compares only block count and id, and the parser's `putIfAbsent` lets the injected `Where` win. The user must confirm the previewed plan, so it is contained, but agent text reaches the file unchecked. Fix: run the line, marker, id and length checks in `create`, refuse line breaks in `FieldEditor.replace`, and add a no-line-break pattern to the contract's title. *read*

**T2-4 - medium** - `F/internal/edits/SqliteRollbacks.java:207-222` - a rollback restores the old primary anchor at its old commit, where §5.1 says "re-mapped to the head". Scenario: a re-review only carries the anchor (`h1:5` to `h2:8`, moved). "Revert to here" on the earlier event, with nothing else changed, plans an `ANCHOR` edit back to `:5` at `h1`. Reverting a severity edit made before the re-review adds the same step. The stored anchor goes back to a stale commit and the file keeps old line numbers. Fix: re-map the target anchor to the current head before comparing, and plan no step when it lands where the anchor is. *run* (scratch test, both cases)

**T2-5 - low** - `F/internal/edits/SqlitePendingEdits.java:748-756` - the basis holds status, severity, block hash and pending ids only. Scenario: an `ANCHOR` or evidence proposal made at head H1 is accepted without a stale warning after a carry to H2 moved the lines (§3.2 says such proposals go stale). A draft has no hash at all, so a resubmission that rewrites its title leaves its proposals "not stale". Fix: add the primary anchor and, for drafts, the title to the basis. *read*

**T2-6 - low** - `F/internal/edits/ProposalLapses.java:67-71`, `F/internal/export/ExportPass.java:221-223`, `:359-367` - lapses follow only a merge's open-to-closed transition. Scenario: the user's own exported void leaves the finding's other proposals `PROPOSED`. A deleted draft leaves its proposals listed with "the finding is gone". A reopen exported with a pending void marks the void `EXPORTED` without writing it. Fix: lapse by the same rule in the export's `storeChanges` and in the three paths that delete a draft, and lapse the void with a reason. *read (sub)*

**T2-7 - low** - `F/internal/thread/SqliteAskSink.java:80`, `:112` - the sealed check runs outside the transaction that stores the reply or the proposal. Scenario: a `propose_*` call in flight when the job is stopped passes the check, the seal commits, and the proposal lands after it with no message. Fix: check `ask_seal` inside the write's transaction. Also `SqliteRollbacks` ignores `truncated` on the target snapshot and would restore cut text. *read*, the race is a *suspicion*

**T2-8 - low** - `F/internal/FindingMergerImpl.java:320-350` - accepted and exported evidence anchors are replaced by the next review's merge. Behaviour *read (sub)*, whether intended is a *suspicion*.

Checked and sound: at most five proposals a job and one per kind, counted in the store inside the insert's transaction, whatever their state. The proposal goes to the scope's finding only, and the finding must be of the scope's PR. A reopen's text comes from the store, never from the agent. Accept and reject need state `PROPOSED`, so a lapsed, rejected or decided proposal cannot be applied. Every read of pending edits filters `state = 'PENDING'`, and `markExported` names its source state, so the export never writes a proposal. `apply` re-plans inside its transaction and compares the hash. A rollback of a rollback restores the state between them (traced for pending and exported severity edits). `REOPEN` with a `SEVERITY` edit from a rollback exports correctly when severity and letter agree.

## THR-3 - ask tools, run directory, start-up checks

**T3-1 - low** - `W/ask/AskHandler.java:376`, `:481` - the token is valid for `maxDuration` from its issue in prepare, the run's deadline is `maxDuration` from the start of `claude`. Both use monotonic clocks, so sleep is not counted, but the token dies first by the time prepare takes. Scenario: a `thread_reply` in the last seconds of the run gets 401, the job ends `NO_REPLY` with the money spent. Fix: issue with `maxDuration` plus a margin, as the review's separate `tokenValidity` does. Revocation at the end already bounds it. *read*

Checked and sound: a token resolves to one kind only, an ask registry answers only its own scope, and the sink refuses a sealed job. `--tools Read,Grep,Glob`, the deny list, an empty config directory and exact start-up assertions for built-in and MCP tools. `ask-bash` and `ask-edit` abort. The context files fence every untrusted text with bounds, and the prompt is a fixed string that `RunRequest` enforces. The ask tools' limits are in the contract's `validation` blocks.

## THR-4 - the ASK job and its lane

**T4-1 - high** - `W/ask/AskHandler.java:518-536`, `AI/internal/runner/RunExecution.java:680` - the cost recorded is `callCostUsd`, which comes from the `result` event only, and is 0 when Skeptic kills `claude` before it. Scenario: a reply runs to the 5 minute limit, is stopped, and `recordCost` gets 0.000000. The same holds for cancel, abort and shutdown. An ask is never resumed, so unlike a review the cost is never recovered. Each such reply spends up to 2 USD that the PR cap does not count. Fix: charge `max(callCostUsd, streamedCostEstimateUsd)` when no result arrived, and assert amounts in the tests (`R/modules/workflows/src/test/java/dev/joao/skeptic/workflows/ask/AskHandlerTest.java:163`, `:228` assert only `isPresent`). *run* (scratch test: `TIMED_OUT` and `ABORTED` after several assistant turns both recorded 0.0)

**T4-2 - medium** - `W/ask/AskHandler.java:211-234`, `W/ask/AskOutcome.java:60` - the seal runs whatever the ending, so a run aborted by a safety check keeps its reply and proposals. Scenario: the agent replies and proposes twice, then trips the canary. The job ends `ABORTED: SANDBOX_INACTIVE`, the reply is posted as the agent's message, both proposals stay `PROPOSED` with Accept offered, and the system message says "Skeptic stopped the agent before it replied", which is false. A review discards its drafts on the same ending. Fix: on `ABORTED`, lapse the job's proposals with a reason and word the message for a reply that was posted. *run* (scratch scenario: `ask-propose-101` plus a canary line)

**T4-3 - medium** - `W/ask/AskHandler.java:320-335`, `A/api/findings/ThreadsController.java:173`, `S/features/thread/Composer.tsx:56` - a note posted while the ask is still queued kills it silently. Scenario: Send on a finding while the lane is busy, then a Note (the composer says "The agent is replying. A note still posts."). At prepare the ask fails `NOT_LATEST_MESSAGE` before `turn.answering` is set, so the thread gets no reply and no system message, and no `ask_run` row. Fix: compare only with later messages that were asked, or set `answering` before the check so the thread is told. *run* (scratch test) and *read* for the UI hint

**T4-4 - medium** - `J/internal/JobQueueImpl.java:1143-1158`, `W/ask/AskHandler.java:567-571` - the remainder is the cap less recorded spend, and a running job records only at its end. Scenario: 3 USD remain, a review is claimed with all of it, and during its 20 minutes each reply is still granted up to 2 USD. The head ends over its cap by what the replies spent. Fix: reserve a running job's grant in the remainder, or settle for the bound and say so in the design. *read*

**T4-5 - low (the tracker has the follow-up)** - `W/internal/ask/AskRunRepository.java:92` - after a crash the job is swept to `INTERRUPTED`, but `ask_run` stays `RUNNING`, the thread gets no system message, the job's proposals stay unattached, and the spend is lost. The thread is not blocked, since "running" comes from the queue. Fix: the planned start-up sweep should also seal and post the system message. *read*

**T4-6 - low** - `W/ask/AskHandler.java:494-495`, `:521-535` - `listener.finish()` and `runs.recordCall` run before `context.recordCost`, so an exception in either skips the charge. Fix: charge first, in a `finally`. *read*

Checked and sound: a reply starts only from a POST with the session token. The budget is `min(budget-usd, remainder)` rounded down to cents, and nothing left ends `NO_BUDGET` before `claude` starts. System messages use fixed words, and the code is shown only when it matches `[A-Z][A-Z0-9_]{0,63}`. One ASK worker, so two replies never run at once. One per finding and three per PR are checked under `queueLock`. An ask is not a writer and runs beside a review. It is never resumed. The deadline is on the monotonic clock, so sleep does not count.

## THR-5 - API and wiring

**T5-1 - low** - `R/modules/findings/src/testFixtures/java/dev/joao/skeptic/findings/testing/NoUnattributedEvents.java:112` - the extension reads only the files `TestDatabase` makes, and the app's Spring contexts run on other databases, so in the app suite it checks nothing. Only `ThreadsApiTest` and one assertion in `AskEndToEndTest` look for `UNATTRIBUTED`. Fix: a Spring-aware `afterEach` that queries the context's `DataSource`. *run*: a scratch probe doing that across all 758 app tests found no unattributed event and no orphan change, so the app's tested paths are attributed today.

**T5-2 - low** - `A/api/findings/AskRequests.java:123` - `POST /api/jobs` with `type: ASK` and a `head` pins and charges the job to that head, while the budget check reads the latest head. Scenario: the latest head's cap is spent, a POST naming an older synced head still gets up to 2 USD from that head's cap. Needs the session token. Fix: ignore `head` for ASK. *read*

**T5-3 - low** - `A/api/findings/HistoryController.java:234-245` - a log-only run's key hashes kind, date and head. Scenario: two human passes on one day at one head share a key, and a page boundary between them skips one. Fix: add the entry's ordinal to the key. *suspicion*

Checked and sound: the check, the post and the submit are one synchronised step, and a refusal posts nothing. MCP routing serves each token kind its own tool set and 401s a revoked token. Proposals are served apart from `pendingEdits`. Thread and proposal text leaves as JSON strings. The rollback endpoint re-plans, validates the hash format, and answers `ROLLBACK_PLAN_CHANGED` with the new plan. Activity paging by event id is stable.

## THR-6 - finding detail, thread, composer, proposal cards

**T6-1 - high** - `S/features/workspace/components/FindingsPane.tsx:181`, `S/features/thread/Composer.tsx:42-44`, `S/features/edits/FindingActions.tsx:35`, `:165`, `:208` - `<FindingDetail finding={selected}>` has no `key`, and it follows the selection (`n`, `p`, focus in a diff zone). Scenario: draft a message on finding A, click into B's zone in the diff. With B's thread cached, the composer keeps A's draft and ⌘Enter posts it to B and starts a paid reply there, on an append-only thread. An open edit form saves A's changed fields onto B, and "Confirm void" voids B with A's reason. Fix: `key={selected.key}`, with drafts kept per finding key. *read* (I checked each cited state)

**T6-2 - medium** - `S/features/thread/ProposalCard.tsx:257-264`, `S/features/edits/readd.ts:29` - `REOPEN_NEEDS_NEW_ID` comes from the accept (`F/internal/edits/SqlitePendingEdits.java:582`), but the card acts only on `PROPOSAL_STALE`, so it shows the error with no "Re-add as a new finding". The re-add itself builds from `finding.body`, which a closed finding does not have, so What becomes "Reopens <id>. As in <id>". Fix: offer the re-add on the card, built from the reopen payload or one server call over `reopenAsNew`. *read (sub)*, the missing body is inferred from R024

**T6-3 - medium** - `S/features/thread/Composer.tsx:42`, `S/ui/Tabs.tsx:25` - the draft lives in the composer, which unmounts on the Proposals and Timeline tabs, on "All findings", on another right-pane tab and on a page-wide Escape. Scenario: write a long message, look at the Timeline, come back to an empty box. Fix: keep the draft per finding key outside the component. *read (sub)*

**T6-4 - medium** - `S/features/thread/FindingDetail.tsx:67`, `S/features/workspace/PrWorkspace.tsx:205-216` - an evidence or move anchor that is not yet the finding's gets `index: -1`, its zone `finding:<key>:-1` does not exist, and the reveal reports a miss. Scenario: click a proposal's evidence link, the file opens at its top with "Its lines could not be shown in this diff". Fix: reveal by lines when there is no zone. *read (sub)*

**T6-5 - low** - `S/ui/bootstrap.tsx:23` - the default `networkMode` pauses a mutation while the browser is offline and replays it on reconnect. Scenario: Send during a Wi-Fi drop does nothing visible, then starts a paid reply minutes later, perhaps after the detail was closed. Fix: `networkMode: 'always'`, the API is loopback. *read (sub)*, not run in a browser

**T6-6 - low** - `S/features/thread/ThreadView.tsx:219` - only the mounted Thread tab invalidates the findings when a reply ends, so the list's thread count and proposals dot stay stale after "All findings". Fix: invalidate when `thread.running` goes away, at pane level. *read (sub)*

**T6-7 - low** - `S/features/thread/ProposalCard.tsx:250` - `readOnly` (a thread of 199 messages) and `blocked` hide both Accept and Reject, though the app's accept and reject have no such rule and reject has no gate. Fix: ignore `readOnly` on cards and keep Reject when blocked. *read*

**T6-8 - low** - `S/features/edits/pending.ts:61-79` - `describePendingEdit` returns reason and where without invisible-character markers, in text nodes. Scenario: a void proposal's reason with U+202E reorders its line in the decided list. Fix: `revealInvisible` inside it. *read (sub)*

**T6-9 - low** - `S/mocks/threads.ts` - the mocks differ from the app: the SSE never sends the ending event, a closed finding keeps its `body`, accept never answers `REOPEN_NEEDS_NEW_ID`, the thread is full at 200 (app: 199). *read (sub)*

Checked and sound: no `dangerouslySetInnerHTML`, message text and rationale go through `SafeMarkdown` with raw HTML shown as text, and the only built links are `/jobs/<encoded id>`. `confirmStale: true` is sent only from the dialog after it listed the differences, and a `PROPOSAL_STALE` answer reopens the dialog with the app's reasons, never a silent retry. Enter alone never sends. Budget, effort and cap come from the thread and `/api/meta`. Limits are counted in code points. Proposals are never counted as pending. `thread.css` uses tokens only.

## THR-7 - timeline, Activity, rollback dialog

**T7-1 - medium** - `S/features/thread/FindingDetail.tsx:255`, `S/features/history/Timeline.tsx:83-84` - the same missing key as T6-1. Scenario: revert finding A, press `n`, and B's timeline shows "Rollback requested: 2 pending edits added" with A's edits. With the dialog open and browser Back to B, Confirm posts A's event and hash to B's endpoint, which only the server's `finding_key` check stops. Fix: key the timeline by finding and add the finding key to the dialog's effect. *read (sub)*

**T7-2 - medium** - `A/api/findings/HistoryJson.java:37-48`, `S/features/history/describe.ts:164-212` - the served snapshot has no pending edits, and a pending edit does not change the store, so `EDIT_MADE`, `EDIT_REPLACED`, `EDIT_UNDONE`, `PROPOSAL_ACCEPTED` and `ROLLBACK_REQUESTED` arrive with equal `before` and `after`, yet `revertible: true` (`F/events/FindingEvent.java:37`). Scenario: on the real server the row reads "Edit made" with no field change, against §9's "severity Warning → Nit". The mocks hide it with telling reasons, and `S/features/history/Timeline.test.tsx:131` compares the component with its own helper. Fix: resolve `refs.edit` against the finding's edits and show `describePendingEdit`, or put the edit's kind and payload on the event. *read*

**T7-3 - low** - `S/features/history/describe.ts:96` - the app writes the user as `user` (`A/api/findings/EditsController.java:58`), the mocks send `you`, so real rows read "user". Fix: label `USER` "you" whatever the id. *read*

**T7-4 - low** - `S/features/history/hooks.ts:57-63` - only a rollback invalidates the history queries. Scenario: with the Timeline open, an undo, an accept or a finished review leaves it as it was. Fix: call `historyChanged` from the edit and thread mutations. *read (sub)*

**T7-5 - low** - `S/features/history/RollbackDialog.tsx:227-229`, `:264` - an empty plan with approximations says "Nothing to revert" above "cannot be reopened". An undo-only plan is confirmed as "Add 1 pending edit" and reported as "0 pending edits added". A reopen step lists unchanged text as fields it puts back. *read (sub)*

**T7-6 - low** - `R/frontend/e2e/history.spec.ts:105` - the Activity e2e still skips itself when the tab is not found at once. It ran in my run. Remove the guard. *read*

Checked and sound: the preview is a mutation, so nothing refetches it. Confirm sends the `planSha256` of the plan on screen and is off while it loads. A changed plan is shown with an alert and needs a fresh click. Every step, approximation and "not reverted" note is shown. Reasons, snapshots and payloads are text nodes. `6` and Escape do not fire in inputs or under dialogs.

## FIX-31 - PR body and reveals

**F31-1 - medium (the tracker has part of it)** - `S/features/diff/components/FocusedDiff.tsx:196`, `S/features/diff/components/FileDiffCard.tsx:140-143` - in the focused editor a finding inside a hidden unchanged region is not expanded, and the reveal counts its zero-height zone as landed. Scenario: the brief's S1 case, lines far from a change: no finding on screen, no flash, and no "could not be shown" either. Fix: `showInHiddenAreas: true` on the view zones, and treat a zone with no box as not landed. *read (sub)* against Monaco's source, not run in a browser

**F31-2 - low** - `S/features/diff/components/DiffWorkspace.tsx:49`, `:258-272` - a pending reveal is not ended by the user's own input. Scenario: select a finding in a slow file, scroll away, and the diff pulls the pane back when it arrives. If the card unmounted meanwhile, "could not be shown" appears up to 60 s later. Fix: end the reveal on wheel, key or pointer input. The 60 s limit itself is sane as a last resort, since the reveal waits on the card's ready event. *read (sub)*

Backend, checked and sound: the body is cut at 64 KiB of code points with a note (`W/internal/sync/SnapshotParser.java:39`), an absent body reads as empty, the API serves it as a JSON string, the UI renders it through `SafeMarkdown html="drop"`. Note: the body now also reaches the review and ask agents through `github_pr`, as a data field within the 64 KiB output budget. It was always empty before, so this is new untrusted text in the agents' input, framed as data. The large-file Playwright test passed.

## FIX-32 - run time counted once

No defect found. `QueueDowntimeTest` passed 15 of 15 with `--rerun` while the Mac was awake. Lock order is always run-time lock then connection, never under `queueLock` in reverse, and the lock is released first after the commit, before listeners. No `onSleep` listener exists, and both production job-event listeners hand off to executors. One note (*suspicion*, `J/internal/JobQueueImpl.java:1062`): listeners run in `afterCommit` with the single connection still bound, so a future listener that reads another running job synchronously would take that job's lock while holding the connection, the reverse of a live read, and stall until Hikari's 30 s timeout. A comment on `subscribe` would do.

## Cross-cutting

**X-1 - medium** - tests that pass on something unreal hid four findings here: cost asserted as present, not as an amount (T4-1). A timeline test that compares the component with its own helper, over mock events the server never sends (T7-2, T7-3). `DocumentedRulesLint` without R014 (T2-1). No test of an aborted run that had already replied (T4-2). Fix: check THR-6 and THR-7 mocks against recorded app responses, as the tracker already plans, and add the four cases.

**X-2 - low** - rollback and reopen are the two places where text reaches the review file without the user typing it. Both skip `HumanText` (T2-3) and both write approximations the dialog does not name (T2-2, T2-4). One shared "inverse edit" writer with the user-edit checks would close all three.

## Test counts observed

In the clean clone at `460bb2ef`, `CI=true ./gradlew :<module>:check`, all green:
- findings 511 (2 skipped), jobs 171, mcp 517, ai 355, workflows 592 (2 skipped), app 758.
- frontend `yarn test` (Node 24): 87 files, 1,112 tests.
- Playwright on the production build with mocks, `thread`, `history` and `diff-large-reveal` specs: 8 of 8, both themes.
- `QueueDowntimeTest`: 15 runs of 18 tests, all passed. No sleep during any run (`pmset` shows the last wake at 12:33 UTC, before the first build).

Scratch tests, left in the clone and not in the repository, usable as regression tests:
- `/tmp/skeptic-thr-review/modules/findings/src/test/java/dev/joao/skeptic/findings/internal/ScratchRollbackAnchorTest.java` (T2-4)
- `/tmp/skeptic-thr-review/modules/findings/src/test/java/dev/joao/skeptic/findings/export/ScratchReopenSectionTest.java` (T2-1, T2-2)
- `/tmp/skeptic-thr-review/modules/workflows/src/test/java/dev/joao/skeptic/workflows/ask/ScratchAskAbortTest.java` with `/tmp/skeptic-thr-review/fixtures/workflows/scenarios/scratch-ask-propose-then-canary` (T4-1, T4-2, T4-3)
- `/tmp/skeptic-thr-review/modules/app/src/test/java/dev/joao/skeptic/app/ScratchUnattributedProbe.java` (T5-1)

## Not checked, and why

- The user's real linter (R014 on a reopened id, backticks in `Where`): the skill lives under `~/.claude*`, which the constraints close. T2-1's lint failure rests on DESIGN and the fixture manifest.
- Live `claude`, `gh`, the network, and `live`, `corpus`, `netspring` and `skill` tests.
- Whether real `claude` prints a `result` line when signalled. T4-1 was shown with fake-claude and by reading `RunExecution`.
- The full `bin/check` (lint, prettier, ts-lint, OpenAPI lint) and the other Playwright specs.
- Contrast and focus in a real browser. Colours were judged from tokens, spot values by the sub-reviewers.
- T6-5, F31-1 and T2-3 were not executed.
- The installed app and its database.
- The Gradle daemon the clone started was left alone, since stopping it could stop other agents' builds.

## Verdict per package

- **THR contract:** sound. One loose boolean (C-1) and a stale design paragraph.
- **THR-1:** solid. The log is complete and attributed on every path I could exercise. Lows only.
- **THR-2:** the proposal rules are right and well enforced. Reopen and rollback need work before they write to a real file (T2-1 to T2-4).
- **THR-3:** solid, the strongest package of the round. One low.
- **THR-4:** the sandbox and the wording hold. The money accounting does not yet (T4-1, T4-4), and two endings mislead the user (T4-2, T4-3).
- **THR-5:** sound. The history guard it installed does not guard the app suite (T5-1).
- **THR-6:** rendering and the accept flow are careful. State that outlives its finding is the round's most likely daily accident (T6-1).
- **THR-7:** the plan hash path is right. On real data the timeline says little about edits (T7-2).
- **FIX-31:** the body is done. The reveal is fixed for the light diff and not yet for the focused editor.
- **FIX-32:** done.

## Ready for daily use?

Not yet, but close. Asking, reading replies, and accepting or rejecting severity, text and void proposals are safe to use now, with two cautions until fixed: look at the header before sending when the selection may have moved (T6-1), and do not trust the "left" figure after a reply that timed out or was cancelled (T4-1). Reopen and "Revert to here" should wait for T2-1 to T2-4, since they can write a stale anchor, stripped text or an unchecked title into the review file, or block the PR's export. Fixing T4-1, T6-1 with T7-1, T4-2 and T4-3 would make threads ready for daily use. The T2 group would make rollback ready.
