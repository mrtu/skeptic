-- REF-4 (code-refs-and-annotations §4): graph notes, an agent's note on a method or a call ("when x is true", "only
-- reached on a cache miss"), written through submit_graph_note in review, ask and explain runs. Beside the hints.
--
-- Append-only: a note is never edited or deleted, a newer head gets new notes and the older ones show as written at
-- their head. Every column is bounded here as well as in the store, so nothing past the bounds can be stored however
-- it is written. text is untrusted, one line, kept as data. The tool never takes a commit: commit_sha and head_sha come
-- from the job's scope. No finding key, so the findings history does not watch it (EventCoverageTest).
CREATE TABLE graph_note (
    id TEXT PRIMARY KEY,                                  -- ULID, the order notes were written in
    pr_number INTEGER NOT NULL CHECK (pr_number >= 1),
    job_id TEXT NOT NULL CHECK (length(job_id) BETWEEN 1 AND 64),
    run_kind TEXT NOT NULL CHECK (run_kind IN ('REVIEW', 'ASK', 'EXPLAIN')),
    head_sha TEXT NOT NULL CHECK (length(head_sha) = 40), -- the PR head the job pinned
    commit_sha TEXT NOT NULL CHECK (length(commit_sha) = 40), -- the commit read: the head for HEAD, the merge-base for BASE
    side TEXT NOT NULL CHECK (side IN ('HEAD', 'BASE')),
    symbol TEXT NOT NULL CHECK (length(symbol) BETWEEN 1 AND 2048), -- the method, or the caller of a call
    callee TEXT CHECK (callee IS NULL OR length(callee) BETWEEN 1 AND 2048),
    edge_kind TEXT CHECK (edge_kind IS NULL OR length(edge_kind) BETWEEN 1 AND 40), -- CALL, METHOD_REF and so on
    confidence TEXT CHECK (confidence IS NULL OR confidence IN ('RESOLVED', 'DISPATCH', 'NAME')),
    site_path TEXT CHECK (site_path IS NULL OR length(site_path) BETWEEN 1 AND 1024),
    site_line INTEGER CHECK (site_line IS NULL OR site_line BETWEEN 1 AND 10000000),
    note TEXT NOT NULL CHECK (note IN ('CONDITION', 'GUARD', 'EFFECT', 'NOTE')),
    text TEXT NOT NULL CHECK (length(text) BETWEEN 1 AND 300),
    dedup TEXT NOT NULL CHECK (length(dedup) = 64),       -- SHA-256 of the side, target and text
    created_at TEXT NOT NULL,
    CHECK ((callee IS NULL) = (confidence IS NULL)),
    CHECK ((callee IS NULL) = (edge_kind IS NULL)),
    CHECK (callee IS NOT NULL OR site_path IS NULL),
    CHECK ((site_path IS NULL) = (site_line IS NULL)),
    UNIQUE (pr_number, commit_sha, dedup)
);

CREATE INDEX idx_graph_note_pr ON graph_note (pr_number, id);
CREATE INDEX idx_graph_note_job ON graph_note (job_id);

CREATE TRIGGER graph_note_no_update BEFORE UPDATE ON graph_note
BEGIN
    SELECT RAISE(ABORT, 'graph_note is append-only');
END;

CREATE TRIGGER graph_note_no_delete BEFORE DELETE ON graph_note
BEGIN
    SELECT RAISE(ABORT, 'graph_note is append-only');
END;
