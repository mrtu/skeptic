# jobs

Queue, executors, PR writer lock, stage results, states, recovery, cost cap, events.

- **Public API:** `dev.joao.skeptic.jobs`. Everything under `dev.joao.skeptic.jobs.internal` is private to this module.
- **May depend on:** core, store.
- **Test:** `CI=true ./gradlew :jobs:check`

## Public factories

`JobsModule.events(dataSource, clock)` (a `JobEventStream`: emit, `after(job, sequence)` to read back, `subscribe` to follow), `JobsModule.costLedger(dataSource)` and `JobsModule.queue(...)`. `JobQueue.stages(job)` reads the recorded stage results.

## Ending a job (DESIGN §5.2)

A handler ends its job by returning (`SUCCEEDED`), by throwing `JobOutcomeException(JobOutcome)` (`NEEDS_ATTENTION`, `ABORTED`, `BUDGET_EXCEEDED` or `FAILED`, with a reason stored as the job's error), or by throwing anything else (`FAILED`). The event that records the ending has the status in kebab case (`needs-attention`, `budget-exceeded`...), see `JobOutcome.eventType`.

```java
throw new JobOutcomeException(JobOutcome.needsAttention("LINT_FAILED: ..."));
```

- **Status and event together:** every status change is one conditional update plus its event, in one transaction. A job that ended, or was cancelled while its handler ran, keeps that status whatever the handler does next. Listeners hear of an event only once it is committed.
- **Cost:** `JobContext.recordCost` takes the job's totals so far, across attempts, and writes them to the PR's ledger at once. The cost counts against the PR cap however the job ends, cancelled and interrupted included.
- **Budget:** `JobContext.remainingBudget` is the PR head cap less what other jobs spent. The handler subtracts its own spend, earlier attempts included.
- **Resume:** `JobQueue.resume` re-queues a `BUDGET_EXCEEDED` job when at least 1 USD remains under the cap. The handler runs again with the same job id and the next attempt number.
- **Deduplication:** `JobQueue.submit` returns the job and whether it was created. Queued and running jobs, and cancelled jobs whose handler still runs, deduplicate. Any other ending, `NEEDS_ATTENTION`, `INTERRUPTED` and `BUDGET_EXCEEDED` included, doesn't block a new job.
- **Close:** `JobQueue.close` marks running jobs `INTERRUPTED`, cancels their contexts, waits for the handlers (10 s per executor), then interrupts them.
- **Lists:** `JobQueue.latest(filter, limit)` and `JobEventStream.latest(job, limit)` read with `LIMIT`.
