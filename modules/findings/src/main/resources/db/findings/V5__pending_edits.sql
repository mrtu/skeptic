-- FIN-3: the user's edits of findings, pending until an export writes them into the review file (DESIGN §7.8).
-- An edit is PENDING until EXPORTED by a job, or UNDONE by the user, or REPLACED by a later edit of the same kind on
-- the same finding (severity and text). A human-added finding is a HUMAN DRAFT row in finding, with its ADD edit here.

CREATE TABLE pending_edit (
    id TEXT PRIMARY KEY,                         -- ULID, in creation order
    pr_number INTEGER NOT NULL,
    finding_key TEXT NOT NULL,
    kind TEXT NOT NULL,                          -- ADD, ACCEPT, VOID, SEVERITY, TEXT
    payload_json TEXT NOT NULL,
    created_by TEXT NOT NULL,
    created_at TEXT NOT NULL,                    -- ISO-8601 instant
    state TEXT NOT NULL,                         -- PENDING, EXPORTED, UNDONE, REPLACED
    exported_by_job TEXT,
    closed_by TEXT,                              -- who undid it, or the job that exported it
    closed_at TEXT
);

CREATE INDEX idx_pending_edit_pr ON pending_edit (pr_number, state);
CREATE INDEX idx_pending_edit_finding ON pending_edit (finding_key, state);

-- FIN-3: what a re-review did to an anchor Skeptic carried: MAPPED, MOVED or LOST. Null for an anchor as it was
-- stated or derived at the review's own head. A LOST anchor is kept at its old commit.
ALTER TABLE finding_anchor ADD COLUMN status TEXT;

-- FIN-3 (wave M2a review, N2-2): the Where a finding had at its last merge. When the next file has the same Where,
-- the merger carries the anchors already stored instead of reading the Where again at an older log entry's head.
ALTER TABLE finding ADD COLUMN merged_where TEXT;
