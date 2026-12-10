# jobs

Queue, executors, PR writer lock, stage results, states, recovery, cost cap, events.

- **Public API:** `dev.joao.skeptic.jobs`. Everything under `dev.joao.skeptic.jobs.internal` is private to this module.
- **May depend on:** core, store.
- **Test:** `CI=true ./gradlew :jobs:check`

## Public factories

`JobsModule.events(dataSource, clock)` (a `JobEventStream`: emit, `after(job, sequence)` to read back, `subscribe` to follow), `JobsModule.costLedger(dataSource, capUsd)` (the cap per PR head, `skeptic.cost-cap`, positive. `costLedger(dataSource)` keeps the 30 USD default) and `JobsModule.queue(...)`. `JobQueue.stages(job)` reads the recorded stage results.

## Ending a job (DESIGN §5.2)

A handler ends its job by returning (`SUCCEEDED`), by throwing `JobOutcomeException(JobOutcome)` (`NEEDS_ATTENTION`, `ABORTED`, `BUDGET_EXCEEDED` or `FAILED`, with a reason stored as the job's error), or by throwing anything else (`FAILED`). An `Error` (`StackOverflowError`, `NoClassDefFoundError`...) also ends the job `FAILED`, and the worker goes on to the next job. The event that records the ending has the status in kebab case (`needs-attention`, `budget-exceeded`...), see `JobOutcome.eventType`.

```java
throw new JobOutcomeException(JobOutcome.needsAttention("LINT_FAILED: ..."));
```

- **Status and event together:** every status change is one conditional update plus its event, in one transaction. A job that ended, or was cancelled while its handler ran, keeps that status whatever the handler does next. Listeners hear of an event only once it is committed.
- **Cost:** `JobContext.recordCost` takes the job's totals so far, across attempts, and writes them to the PR's ledger at once. The cost counts against the PR cap however the job ends, cancelled and interrupted included.
- **Budget:** `JobContext.remainingBudget` is the PR head cap less what other jobs spent. The handler subtracts its own spend, earlier attempts included.
- **Resume:** `JobQueue.resume` re-queues a `BUDGET_EXCEEDED` job, or an AI job left `INTERRUPTED` by a shutdown, when at least 1 USD remains under the cap and its handler no longer runs. The handler runs again with the same job id and the next attempt number. Deterministic jobs are never resumed this way: recovery re-queues them at start.
- **Deduplication:** `JobQueue.submit` returns the job and whether it was created. Only queued and running jobs deduplicate. Any ending, `CANCELLED`, `NEEDS_ATTENTION`, `INTERRUPTED` and `BUDGET_EXCEEDED` included, doesn't block a new job. A new job identical to a cancelled one whose handler still runs stays `QUEUED` until that handler returns, so the two never race.
- **Abandoned:** a job cancelled while queued, a resumed one included, ends without its handler running. The queue then calls `JobHandler.abandoned(job)` once, after the cancel is committed, so the handler can clean up what an earlier attempt left (a review's live drafts). A failure there is logged and the job stays cancelled. A job cancelled while its handler runs is ended by the handler.
- **Close:** `JobQueue.close` marks running jobs `INTERRUPTED`, sets `JobContext.isShuttingDown()` and cancels their contexts, waits for the handlers (10 s per executor), then interrupts them. A handler tells a shutdown from a user's cancel with `isShuttingDown()`: both set `isCancelled()`.
- **Recovery** (`start`): `RUNNING` jobs become `INTERRUPTED`. Deterministic ones are re-queued. AI jobs stay `INTERRUPTED` for a resume, also when their handler is not registered on this start. A deterministic job with no handler ends `ABORTED`.
- **Background jobs (wave M3 review, WF4-1):** `INDEX` jobs are claimed only when no other deterministic job is queued, whatever the priorities, and one at a time: an `INDEX` job behind a running one stays queued, so it never holds a worker. An export enqueued behind ten index jobs runs on the free worker while the first index runs.
- **Lists:** `JobQueue.latest(filter, limit)` and `JobEventStream.latest(job, limit)` read with `LIMIT`.
- **Dismiss (wave M2c review, F13-5):** `JobQueue.dismiss(job, reason)` ends a `BUDGET_EXCEEDED` or `INTERRUPTED` job `CANCELLED` with the error `DISMISSED: <reason>` and a `dismissed` event, so it can no longer be resumed, then calls `JobHandler.abandoned(job)` as for a job cancelled while queued. Refused while the handler runs. For the app's "dismiss a stopped review" action.
- **Settle (wave 4 review, F9-3):** `JobQueue.settle(job, to, reason)` replaces an ended status with another ending when what happened after the end decides it (a review merged at the next start succeeded), with a `settled` event naming both and `reason` as the error. Refused while the handler runs. Before `start()` it also settles a `RUNNING` row, which only a previous process can have left, with now as its end: the start-up decides the run a crash left, and the recovery would otherwise turn it `INTERRUPTED` (wave M3 review, F16-2). Both are default methods that throw on other `JobQueue` implementations.

## Event details and the live trace (UX-4)

- **Detail:** `JobEvents.emit(job, type, summary, detail, traceOffset)` stores an optional flat detail with the event, `job_event.detail` (V2), JSON of at most 2,048 bytes (`JobEventsImpl.MAX_DETAIL_BYTES`, also a `CHECK` on the column). Keys are strings, values strings, whole numbers (`Long`), finite decimals (`Double`) or booleans, kept in order (`JobEvent.checkedDetail`). A larger or other detail is refused with `IllegalArgumentException` and nothing is stored. A stored detail that doesn't read back as one is dropped with a warning, the event kept. `after`, `latest` and listeners carry it, so `/api/jobs/{id}` `recentEvents` and the SSE `job-event` data (replayed after `Last-Event-ID`) have it. Implementations that keep no detail (the `JobEvents` default) drop it after checking it. `RecordingJobEvents` keeps it.
- **Trace steps:** the review's `ProgressListener` (workflows, `internal.trace.TraceSteps`) emits the contract's `TraceStep` as the detail of these events. The summary stays for old clients and the CLI.

| Event | `kind` | Detail | Summary |
|---|---|---|---|
| `tool-use` | `TOOL` | `turn`, `toolUseId`, `tool`, `target` | the tool's name |
| `submission` | `SUBMISSION` | the same, `findingId` for a finding or disposition | the tool's name |
| `tool-result` | the step's kind | the step it updates (same `toolUseId`) with `outcome`: `OK`, `ERROR`, or `DENIED` when `system/permission_denied` named the call | `<tool> ok` |
| `text` | `TEXT` | `turn`, `target`: the first 200 characters | `assistant text` |
| `usage` | `USAGE` | `turn`, cumulative `tokensIn` (input, cache reads and writes), `tokensOut`, `costUsd` estimated from `workflows/trace/prices.json`, `estimated: true`. No cost for a model the table doesn't know | tokens and the estimate |
| `result` | `RESULT` | `turn`: the result's `num_turns`, its tokens, `costUsd`: `total_cost_usd`, `estimated: false`, `target`: the subtype | subtype, turns and cost |

- **Targets:** `Read`, `Edit`, `Write`: the path relative to `<run>/repo` (the agent's working directory from `system/init`), `(work) <path>` under `<run>/work`, `(outside the run)` for anything else, `..` resolved. `Grep`, `Glob`: `<pattern> in <path>`, the pattern cut at 200 first. `Bash`: the first line of the command, 120 characters. `Skill`: its name. `mcp__skeptic__submit_finding`: `<id> <title>`. `submit_hint`: its kind (64). `submit_disposition`: `<id> <disposition>`. Other tools, MCP ones included: the name only. Tool inputs are never sent otherwise, nor thinking.
- **Limits:** `tool` a token of `[A-Za-z0-9_.:-]`, 80 characters. `toolUseId` `[A-Za-z0-9_-]`, 128. `findingId` `[A-Za-z0-9_.:-]`, 64. `target` 300 code points. Every string has ANSI escapes, C0 and C1 controls (but tab and newline), bidi controls and lone surrogates removed, then is cut with `…` as its last character. Nothing is HTML-escaped: the client renders text. Odd input shows less and is never an error. A detail stays under 2 KB at these limits.
- **Turns:** a turn starts at an assistant event after a `user` event, or with a new message id, and counts per `claude` call (a repair or resume starts again at 1). The job row's `turns` and `tokens`, which `/api/jobs` serves for AI jobs only, are the finished calls' totals.
- **Rate:** `StepRate` keeps `usage` events to 20 a second per job: one that finds 20 events in the last second waits, the next usage replaces it, it goes out beside the next other step once there is room, and a `result` drops it. Other steps are never delayed or dropped, and count towards the 20. Time is the stored events' own `at` (the store's clock), so a waiting usage goes out with the next step.
