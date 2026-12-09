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
