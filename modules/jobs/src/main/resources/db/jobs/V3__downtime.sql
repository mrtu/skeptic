-- The Mac's down times and each job's run time (JOB-2).
--
-- system_event: a sleep found by comparing the monotonic clock with the wall clock (from, to), or a network loss a
-- job met (from, detail).
-- job.run_ms: the job's active run time, measured on the monotonic clock, which stops while the Mac sleeps, added up
-- over its attempts. job.slept_ms: the time the Mac slept while the job ran, over its attempts.

CREATE TABLE system_event (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    kind TEXT NOT NULL,
    started_at TEXT NOT NULL,
    ended_at TEXT,
    detail TEXT NOT NULL DEFAULT ''
);

ALTER TABLE job ADD COLUMN run_ms INTEGER;
ALTER TABLE job ADD COLUMN slept_ms INTEGER;
