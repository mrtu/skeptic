---
id: FIX-32
milestone: THR
depends: []
module: jobs
owns:
  - "modules/jobs/**"
sec: false
status: ready
---

**Goal:** `QueueDowntimeTest.anAiJobStoppedByASleepEndsInterruptedWithItsReasonAndResumesAddingItsRunTime` is flaky. It failed once in three runs while the Mac was awake, and in UI-8's gate. It expected `runMs` 900000 (10 minutes before the resume plus 5 after) and got 1200000. Something adds a run's time twice, or counts the first attempt again on resume.

Suspects:
- the queue's run-time accounting across interrupt and resume
- a second worker (THR-4 added the ASK lane) or the downtime watcher touching the same job or the shared fake clock
- a race between `awaitTerminal` and the row update

**Deliver:**
- Find the real cause. If it is a product bug, where a resumed job really over-counts run time, fix the code. If the test is wrong, fix the test. Say which in the report.
- Prove it with a deterministic test that fails without the fix: force the interleaving with latches, never sleeps.
- Run the class 30 times with `--rerun` and report 30 out of 30.

**Read:** `CLAUDE.md`, `modules/jobs/README.md` (downtime, the ask lane), the JOB-2 notes in `docs/WORK.md`, `QueueDowntimeTest` and `JobQueueImpl`.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-32`.
