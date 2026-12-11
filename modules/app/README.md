# app

Spring Boot wiring, configuration, filters, REST, SSE, MCP transport, poller.

- **Public API:** `dev.joao.skeptic.app`. Everything under `dev.joao.skeptic.app.internal` is private to this module.
- **May depend on:** core, cli, git, store, reviewfile, findings, index, graph, analyse, overlay, ai, mcp, jobs, workflows.
- **Test:** `CI=true ./gradlew :app:check`

## Adding module wiring

Each module that needs Spring beans creates one `@Configuration` class under `app/wiring/<Module>Wiring.java` (e.g., `CoreWiring`, `StoreWiring`). The wiring class:

- Exposes the module's public API as beans, using constructor injection.
- May declare `ModuleSchema` beans for database migrations (see `StoreWiring`).
- Uses `proxyBeanMethods = false` for performance.

Example:

```java
@Configuration(proxyBeanMethods = false)
public class MyModuleWiring {
    @Bean
    MyService myService(Clock clock, DataSource dataSource) {
        return new MyService(clock, dataSource);
    }
}
```

## Configuration

Every `skeptic.*` setting binds into `SkepticProperties` and is checked when the app starts: a bad value stops the start with a message that names the property. The sections are `git` (main clone, fetch URL), `sync` (`gh`, `linear`, recorder classpath), `mcp` (request size, call timeout, concurrent calls, calls per token), `review` (claude, model, effort, budget, MCP URL, allowed models, pre-flight at start-up...) and `vertex` (project, region). `SkepticProperties.reviewsDir()` is where reviews are promoted and where sync reads the previous review, so a re-review records `rebase_check.sh` (X1).

`skeptic.index.*` binds into `IndexWiring.IndexProperties`, not `SkepticProperties`, and is checked the same way: `enabled` (absent is on, and `on`, `yes` and `1` are true as the binder reads them, N20-5), `bazel-cache`, `max-heap`, `timeout`, `in-process`, `nightly-at`, `readers` and `read-timeout`.

- **`nightly-at` is UTC** (`03:00` by default): the `Clock` bean is `Clock.systemUTC()`, and the nightly is due at that time by it, also after a sleep (wave M3b review).
- **`readers`** read connections to `index.db`. Absent, it is `skeptic.mcp.max-concurrent-calls` plus 2 (`IndexWiring.READERS_FOR_THE_UI`), so a review's tool calls, each holding one for its whole call, never take them all and the code screen always finds one. A value not above the tool calls is used and logged as a warning (NX-1).
- **A failed index run's log** is kept in `<data dir>/index-logs/<job id>.log`, the newest 10, each at most 4 MiB (N20-6).
- **`GET /api/code/{sha}/file`** never answers 503 for a busy index, nor 500 for one that can't be read: git serves the file, with `index.state` `UNKNOWN` (NX-1, wave UXa review).
- **`POST /api/jobs` for `INDEX`** needs a head a synced PR pinned or one with an index run (400 `INDEX_NOT_PINNED`, 503 `INDEX_BUSY` when the index is too busy to say), and at most `JobsController.MAX_QUEUED_INDEX` (20) that this API queued wait at once (409 `INDEX_QUEUE_FULL`). The syncs' and the nightly's do not count, and the count and the submit are one step (N21-4, F22-3).
- **`POST /api/jobs` for `CARRY_FORWARD` without `head`** pins the PR's latest synced head (`NewJobs.PINNED_TO_LATEST`), so the carry ends `HEAD_MOVED` rather than carry to a head the user did not see (UX3-1). A `REVIEW` without `head` is left unpinned and its handler takes the latest synced head when it starts, so one queued behind another review while a sync moves the head reviews the new head (wave UXb review, F25-7). Its run records the head, which the history pairs it by.
- **`Meta`** serves `githubUrl` from `skeptic.git.github-url` (`https` only, no credentials), and `reviewModels`, `reviewEfforts` (each the default first) and `reviewBudgetUsd` from `skeptic.review.*` through `SkepticProperties.Review.models()`, `efforts()` and `budgetUsd()`, the same values `ReviewWiring` gives the review job (UX-7).
- **Navigation** is on unless `skeptic.features.navigation` is `false`: one predicate (`McpWiring.navigation`) serves the nine tools and names them in the addendum (NX-2).
- **The SPA fallback** forwards `/prs/**`, `/jobs`, `/jobs/**`, `/code/**` and `/dev/**` (the Monaco test page the header links, NC-1).

## PR endpoints of the UX round

- **`GET /api/prs`, `/api/prs/{n}`** carry `review` (`ReviewStatuses`): freshness, running, verdict, runs, last run, rebase check and `next`. `next` never leads to a refusal: a review that stopped and can resume makes it `VIEW` with `resumeJob` (a newer review job that never started does not hide it, F25-3), a `rebased` file the linter fails `VIEW` with `failsLint` (`ReviewFileLint`'s kept verdict, else the linter is run for a rebased review only, once per content, F25-5), a review file that can't be read (several, a link, too large) `VIEW` with `fileUnreadable`, and a review no sync can place (`Reviewed at head` or `Base SHA` not a full sha, or `UNREACHABLE`) `RE_REVIEW` (UX3-2, UX3-3, F25-4). A rebase verdict checked from another base than the file's `Base SHA` is no verdict for it. `lastRun` is the running job, else the newest run that is not a `HUMAN_PASS`, never an export (U9-2). `findingCounts` is one grouped query for every PR (`FindingCounts`, U7-6). The verdict is the metadata's `Verdict` row whatever the other rows hold. A list request lists the reviews directory once (`WorkspaceReviewFiles.listing`) and reads the run events of every job in one query (UX3-6).
- **`GET /api/prs/{n}/reviews`** (`ReviewHistory`): Skeptic's REVIEW, EXPORT and CARRY_FORWARD jobs merged with the Review log. A job that emitted `review-log-entry` events is paired with exactly those entries: the review, carry forward and export handlers emit one per log entry they wrote, with the summary `<date> <kind> @ <sha>, entry <n> of the log` (a detail is still read when present, as the contract types `JobEvent.detail` as a `TraceStep`). Others are paired by kind, day and head, reviews and carry forwards before exports, a review that exported first takes its export's `human pass` too, and one that promoted (`review-file` event) pairs whatever it ended with (UX3-4).
- **`GET /api/prs/{n}/since`** (`SinceController`): what changed since the last review, from `SinceLastReviews` in workflows.
- **`GET /api/code/{sha}/tree?path=`**: one folder level through `GitObjects.tree`, folders first, at most 2,000 entries. An empty `path` is the root. A submodule is no folder (UX3-5).
- **`GET`, `PUT /api/prs/{n}/draft`, `POST /api/prs/{n}/draft/regenerate`** (`DraftsController` over `FindingsModule.reviewDrafts`): the GitHub review draft. Pending human-pass edits count (`PendingEdits`). A diff git can't give is 503 `DIFF_UNAVAILABLE` (`DraftProblems`, UX5-6).
- **`GET /api/jobs/{id}`** (`JobDetail`) carries, beside the latest 50 events, `runCounts` for an AI job (`RunCounts`: tool calls, files read, submissions by kind, turns, tokens, cost, counted over every stored step event by the live trace's rules, U7-2) and a review's `permissionDenials` (each input cleaned, credentials and the home directory hidden, cut to 1 KB, U7-5).
- **`GET /api/jobs/{id}/trace?fromByte=&maxBytes=`** (`TraceController`, `TraceSlices`): whole lines of `<runRoot>/<id>/trace.jsonl`, never through a link, each rebuilt from the blocks a step shows (assistant `text` and `tool_use`, user `tool_result`), every string cleaned (`TraceText`), cut to 4 KB, credentials hidden by the live trace's rules (`workflows.text.Credentials`, F25-6), a path starting with `~` read as outside the run, and the run's directories and the home directory hidden. A rebuilt line answers at most 16 KB, the blocks after it counted in a last text block. Thinking, the prompt and its addendum, `system/init`, `result` and anything else are empty lines. An offset past the end is a 400 (X-1). `TraceText` repeats the live trace's cleaning rules in the app until the shared cleaner of FIX-24 is public.
- **`GET /api/jobs/{id}/canary`**: a review's canary connections from `ReviewRuns.canaryHits`, `fail`, `pending` or `pass`.
- **`GET /api/jobs/{id}`** finds a review's export by its event type (`JobEventStream.ofTypes`), however many tool calls came after it (UX4-7).

## Shutdown

When the context closes, `JobsWiring.StopProcessesOnClose` closes the job queue (running jobs become INTERRUPTED, their handlers are cancelled and waited for, up to 30 seconds) and every `JobsWiring.ProcessOwner` bean, before any bean is destroyed. The owners close once the queue has closed or 5 seconds after it began, whichever is first, so `claude` is stopped well inside the plist's 45-second `ExitTimeOut` even when a handler is slow to return (F5-3). A module that starts child processes, such as `ClaudeRunner` or the pre-flight canary, registers a `ProcessOwner` whose `close()` stops them all. `close()` must be idempotent.

## Session token

`POST /api/session` hands out the token that every other state-changing request carries in `X-Skeptic-Session`. It is the only POST that needs no token. `LoopbackOnlyFilter` checks the peer address, `Host`, `Origin` and `Sec-Fetch-Site` on every request, so only this machine and Skeptic's own pages get it.

## Threads, proposals and history (THR-5)

Design: `docs/design/finding-threads.md` §6, §7. Controllers in `api/findings`, wiring in `AskWiring`. Every write passes `LoopbackOnlyFilter` and needs `X-Skeptic-Session`. No GET writes (`ThreadsApiTest` counts the history, thread, edit and job rows around each read). Nothing here reaches GitHub or the review file but through an accepted proposal the user exports.

- **`GET /api/findings/{key}/thread`** (`ThreadsController`): the messages oldest first, each served byte for byte as stored (JSON strings, no escaping assumed), an agent or system message with `costUsd` from `ask_run` and `proposals` (the edits that hang from it), the finding's proposals waiting, the `ASK` job queued or running, `remainingUsd` (the PR's latest synced head's cap less the ledger's spend) and `readOnly`. A discarded draft's thread stays readable.
- **`POST /api/findings/{key}/thread/messages`** `{text, context?, ask}`: `ask: false` posts a note. `ask: true` is the only way a reply starts: `AskRequests` checks, in order, the `ASK` handler (400 `NO_HANDLER`), the pre-flight gate (`AskGate`, 409 `PREFLIGHT_NOT_PASSED`), the budget (409 `BUDGET_EXHAUSTED` when less than a cent remains), an ask of the finding queued or running (409 `ASK_RUNNING`) and three of the PR (409 `ASK_QUEUE_FULL`), then posts the message and enqueues `AskParams.toJson()` at the latest synced head, as one step. A refusal posts nothing. The queue's own `JobRefusedException` maps to the same codes. 409 `THREAD_FULL` for a read-only thread, 400 over the limits (blank, 4,000 code points of text, 16,000 of context, unknown fields). `POST /api/jobs` with type `ASK` goes through the same `AskRequests` (`AskSubmitter`), 400 `INVALID_PARAMS` for other params.
- **`POST /api/edits/{id}/accept`** `{confirmStale?}` and **`/reject`** `{reason?}` (`ProposalsController`): accept answers the user's pending edit, reject the closed edit with `rejectReason`. 409 `PROPOSAL_DECIDED` for an edit that is no proposal waiting, `PROPOSAL_STALE` with the changes in `errors`, `REOPEN_NEEDS_NEW_ID`, `HUMAN_PASS_UNSUPPORTED` on accept, 404 for an unknown id. `EditOutcome.Refused.code` is now the problem's `code` on every edit endpoint.
- **`POST /api/prs/{n}/export`** answers 409 `REOPEN_NEEDS_NEW_ID` when a pending reopen cannot go back under its id, each finding named in `errors` with the edit to undo and the text to add again ("Reopens <id>." leading its What).
- **`GET /api/findings/{key}/events?before=&limit=`** (`HistoryController`): newest first, paged by event id, 404 for a finding with neither a row nor events.
- **`GET /api/prs/{n}/activity?before=&limit=&actor=&operation=`**: `FindingEvents.ofPr` merged with `ReviewHistory`'s runs (a log that can't be read leaves the jobs), newest first. The cursor (`ActivityCursor`, `<millis>.<E|R>.<id>`) orders by time, a run before the events of its millisecond, then id, so paging is stable while events arrive. `actor` or `operation` keep those events and leave runs out.
- **`POST /api/findings/{key}/rollback`**: `{to, preview: true}` 200 with the plan, `{to, planSha256}` 201 with the `ROLLBACK_REQUESTED` event and the edits (origin `ROLLBACK`), 409 `ROLLBACK_PLAN_CHANGED` with `plan`, 400 for an event that changed nothing or an empty plan.
- **`Finding`** carries `proposals` and `threadSize` (`FindingExtras`). `PendingEdit` and `ClosedEdit` carry `state`, `origin`, `rationale`, `message`, `proposedBy`, `stale`, `staleChanges`, `rejectReason`, the kinds `anchor` (with `anchor`) and `reopen` (with `reason` and `reopenAs`), and evidence's `anchors`.
- **`Meta`** serves `askModel`, `askEffort` and `askBudgetUsd`.
- **Settings:** `skeptic.ask.model` (one of the review's models, default the review's), `effort` (default `medium`), `budget-usd` (default 2), `max-duration` (default 5 minutes), checked at start (`SkepticProperties.Ask`).
- **Wiring (`AskWiring`):** `Threads`, `AskSink`, `FindingEvents`, `Rollbacks`, `AskRuns`, `AskGate`, the `AskHandler` registered for `ASK` with its ports (the review's runner and gate, the jobs' ask lane) when `claude` is usable, and `AskRegistries`. One `ReopenProbe` (`FindingsApiConfig`) is shared by the pending edits, the exporter and the rollbacks. `EditsController.WRITERS` is unchanged: a reply writes no file. `ask-outcome` events are kept for good.
- **MCP:** `BearerAuthenticator` resolves a token with `TokenIssuer.resolve`. A review token is served the review's registry, an ask token its job's `AskToolRegistry`, built once per scope by `AskRegistries` (the last four kept), its tools listed and validated by the same protocol (`McpProtocol.handleAsk`). An unknown, expired or revoked token is 401.
- **Proposals of an ask that ended without a reply** hang from its `SYSTEM` message: a system post that names its job attaches the job's proposals no message carries (findings `SqliteThreads`).
- **Attribution:** `NoUnattributedEvents` runs after every app test (`junit-platform.properties`). It reads the databases `TestDatabase` makes, and the app context runs on one in memory, so `ThreadsApiTest` makes the same check on the context's database after each test, and `AskEndToEndTest` checks every event of its finding names its actor.
- **Tests:** `ThreadsApiTest`, `McpAskRoutingTest`, `MetaAskChoicesTest`, `AskEndToEndTest` (fake-claude `ask-propose-101` and `ask-injection` through `fixtures/app/ask-claude`, the app's real `/mcp` on a fixed port, every proxy pointed at a recorder that records nothing).
