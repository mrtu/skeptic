-- Finding tables (DESIGN §12)

CREATE TABLE finding (
    key TEXT PRIMARY KEY,                       -- surrogate ULID key
    pr_number INTEGER NOT NULL,
    file_id TEXT,                                -- nullable until written (PR-LETTER-N format)
    letter TEXT NOT NULL,                        -- B, W, S, N
    current_severity TEXT NOT NULL,
    title TEXT NOT NULL,
    introduced TEXT,                             -- INTRODUCED or PRE_EXISTING, nullable when unknown
    origin TEXT NOT NULL,                        -- FILE, SUBMISSION, or HUMAN
    status TEXT NOT NULL,                        -- DRAFT, OPEN, FIXED, etc
    verdict TEXT,
    verdict_reason TEXT,
    mismatch_flags TEXT,                         -- JSON array of mismatch types
    file_block_hash TEXT
);

CREATE INDEX idx_finding_pr ON finding(pr_number);
CREATE INDEX idx_finding_file_id ON finding(file_id);
CREATE INDEX idx_finding_pr_origin ON finding(pr_number, origin);

CREATE TABLE finding_anchor (
    finding_key TEXT NOT NULL,
    position INTEGER NOT NULL,                   -- order within the finding's anchors
    commit_sha TEXT NOT NULL,
    path TEXT NOT NULL,
    side TEXT NOT NULL,                          -- BASE or HEAD
    line_start INTEGER NOT NULL,
    line_end INTEGER NOT NULL,
    quoted_sha256 TEXT NOT NULL,
    role TEXT NOT NULL,                          -- PRIMARY or RELATED
    derived BOOLEAN NOT NULL DEFAULT 0,
    PRIMARY KEY (finding_key, position),
    FOREIGN KEY (finding_key) REFERENCES finding(key) ON DELETE CASCADE
);

CREATE TABLE finding_flow (
    finding_key TEXT NOT NULL,
    position INTEGER NOT NULL,                   -- order within the flow
    symbol_id TEXT,
    path TEXT,
    line INTEGER,
    note TEXT NOT NULL,
    computed BOOLEAN NOT NULL DEFAULT 0,
    PRIMARY KEY (finding_key, position),
    FOREIGN KEY (finding_key) REFERENCES finding(key) ON DELETE CASCADE
);

CREATE TABLE disposition (
    file_id TEXT NOT NULL,                       -- PR-LETTER-N format
    job_id TEXT NOT NULL,
    disposition TEXT NOT NULL,                   -- OPEN, FIXED, NOT_RELEVANT, VOIDED, REGRESSED
    rationale TEXT NOT NULL,
    by TEXT,                                     -- agent or human
    PRIMARY KEY (file_id, job_id)
);

CREATE INDEX idx_disposition_job ON disposition(job_id);

CREATE TABLE hint (
    id TEXT PRIMARY KEY,                         -- ULID
    job_id TEXT NOT NULL,
    unit TEXT,
    anchor_json TEXT,                            -- optional anchor as JSON
    kind TEXT NOT NULL,                          -- INTENT, RISK, QUESTION, USE_CASE, TEST_GAP
    text TEXT NOT NULL,
    state TEXT NOT NULL
);

CREATE INDEX idx_hint_job ON hint(job_id);

CREATE TABLE review_file (
    pr_number INTEGER PRIMARY KEY,
    path TEXT NOT NULL,
    bytes_hash_at_import TEXT,
    bytes_hash_at_promotion TEXT,
    lint_status TEXT
);

-- One finding per file ID per PR: surrogate keys stay stable across re-reviews (DESIGN D8)
CREATE UNIQUE INDEX finding_pr_file_id ON finding (pr_number, file_id) WHERE file_id IS NOT NULL;
