-- One row per index run rather than per commit (FIX-15 I-6, I-8). A re-index runs beside the commit's READY row and
-- replaces it only when it is READY itself, so at most one READY row per commit. AUTOINCREMENT keeps row ids from
-- being reused, so a writer that outlives its row can never write into another commit's rows.

CREATE TABLE commit_run (
    id                INTEGER PRIMARY KEY AUTOINCREMENT,
    sha               TEXT    NOT NULL,
    status            TEXT    NOT NULL CHECK (status IN ('INDEXING', 'READY', 'FAILED')),
    files             INTEGER NOT NULL DEFAULT 0,
    generated_files   INTEGER NOT NULL DEFAULT 0,
    resolution_rate   REAL    NOT NULL DEFAULT 0,
    call_sites        INTEGER NOT NULL DEFAULT 0,
    unresolved_types  TEXT    NOT NULL DEFAULT '{}',
    missing_artifacts TEXT    NOT NULL DEFAULT '[]',
    compile_errors    INTEGER NOT NULL DEFAULT 0,
    error             TEXT,
    started_at        TEXT    NOT NULL,
    finished_at       TEXT,
    duration_ms       INTEGER,
    heap_peak_bytes   INTEGER
);

INSERT INTO commit_run (id, sha, status, files, generated_files, resolution_rate, call_sites, unresolved_types,
                        missing_artifacts, compile_errors, error, started_at, finished_at, duration_ms,
                        heap_peak_bytes)
SELECT id, sha, status, files, generated_files, resolution_rate, call_sites, unresolved_types, missing_artifacts,
       compile_errors, error, started_at, finished_at, duration_ms, heap_peak_bytes
FROM commit_index;

DROP TABLE commit_index;
ALTER TABLE commit_run RENAME TO commit_index;

CREATE INDEX commit_index_by_sha ON commit_index (sha);
CREATE UNIQUE INDEX commit_index_one_ready ON commit_index (sha) WHERE status = 'READY';
