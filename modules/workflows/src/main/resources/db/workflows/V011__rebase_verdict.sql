-- UX-1 (UX §3.1): the verdict of the rebase_check.sh run a re-review's sync records, one per (PR, from head, to head).
-- from_sha is the previous review's Reviewed at head, to_sha the head sync pinned. Recording the same pair again
-- replaces the row, so a resumed sync leaves one. recorded_at_nanos orders the verdicts for one head, newest first.
CREATE TABLE rebase_verdict (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    pr INTEGER NOT NULL,
    from_sha TEXT NOT NULL,
    to_sha TEXT NOT NULL,
    result TEXT NOT NULL CHECK (result IN ('REBASE_ONLY', 'SUBSTANTIVE', 'UNREACHABLE')),
    recorded_at TEXT NOT NULL,
    recorded_at_nanos INTEGER NOT NULL,
    UNIQUE (pr, from_sha, to_sha)
);

CREATE INDEX rebase_verdict_head ON rebase_verdict (pr, to_sha);
