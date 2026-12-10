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
