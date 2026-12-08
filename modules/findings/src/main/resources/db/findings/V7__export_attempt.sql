-- FIX-13 (wave M2b review, E-5): an export records the file it is about to promote before it promotes, in its own
-- transaction. A process killed between the promotion and the commit of the store leaves a STAGED row whose
-- staged_sha256 is the file on disk: the next export of the PR completes the store from it rather than writing the
-- edits a second time. STAGED, then DONE (committed with the store), REFUSED (the promotion was refused) or ABANDONED
-- (the next export found other bytes on disk: the promotion never happened).

CREATE TABLE export_attempt (
    job_id TEXT PRIMARY KEY,
    pr_number INTEGER NOT NULL,
    staged_sha256 TEXT NOT NULL,
    previous BLOB NOT NULL,                      -- the file as read, which the edits were applied to
    edit_ids TEXT NOT NULL,                      -- the edits written, comma separated
    state TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX idx_export_attempt_pr ON export_attempt (pr_number, state);
