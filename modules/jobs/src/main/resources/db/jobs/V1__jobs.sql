-- Job tables (DESIGN §12)

CREATE TABLE job (
    id TEXT PRIMARY KEY,
    type TEXT NOT NULL,
    pr_number INTEGER,
    head_sha TEXT,
    params_json TEXT NOT NULL,
    params_hash TEXT NOT NULL,
    status TEXT NOT NULL,
    priority INTEGER NOT NULL, -- 1=user, 2=poller, 3=nightly
    attempt INTEGER NOT NULL DEFAULT 1,
    session_id TEXT,
    model TEXT,
    effort TEXT,
    cli_version TEXT,
    skill_hash TEXT,
    cost_usd REAL,
    tokens_in INTEGER,
    tokens_out INTEGER,
    turns INTEGER,
    created_at TEXT NOT NULL,
    started_at TEXT,
    finished_at TEXT,
    error TEXT
);

CREATE INDEX idx_job_pr_head ON job(pr_number, head_sha);
CREATE INDEX idx_job_status ON job(status);
CREATE INDEX idx_job_type_pr_head_params ON job(type, pr_number, head_sha, params_hash);

CREATE TABLE job_event (
    job_id TEXT NOT NULL,
    sequence INTEGER NOT NULL,
    at TEXT NOT NULL,
    type TEXT NOT NULL,
    summary TEXT NOT NULL,
    trace_offset INTEGER,
    PRIMARY KEY (job_id, sequence),
    FOREIGN KEY (job_id) REFERENCES job(id) ON DELETE CASCADE
);

CREATE TABLE stage_result (
    job_id TEXT NOT NULL,
    stage TEXT NOT NULL,
    status TEXT NOT NULL,
    payload_json TEXT,
    error TEXT,
    duration_ms INTEGER,
    PRIMARY KEY (job_id, stage),
    FOREIGN KEY (job_id) REFERENCES job(id) ON DELETE CASCADE
);

CREATE TABLE cost_ledger (
    pr_number INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    job_id TEXT NOT NULL,
    job_type TEXT NOT NULL,
    cost_usd REAL NOT NULL,
    recorded_at TEXT NOT NULL,
    PRIMARY KEY (pr_number, head_sha, job_id)
);

CREATE INDEX idx_cost_ledger_pr_head ON cost_ledger(pr_number, head_sha);
