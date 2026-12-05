# jobs

Queue, executors, PR writer lock, stage results, states, recovery, cost cap, events.

- **Public API:** `dev.joao.skeptic.jobs`. Everything under `dev.joao.skeptic.jobs.internal` is private to this module.
- **May depend on:** core, store.
- **Test:** `CI=true ./gradlew :jobs:check`

## Public factories

`JobsModule.events(dataSource, clock)` (a `JobEventStream`: emit, `after(job, sequence)` to read back, `subscribe` to follow), `JobsModule.costLedger(dataSource)` and `JobsModule.queue(...)`. `JobQueue.stages(job)` reads the recorded stage results.
