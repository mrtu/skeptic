-- Review jobs (WF-2, DESIGN §7, §12): one row per review job, each claude call it made, the permission
-- denials and canary hits those calls reported, and the findings the agent submitted through MCP.

CREATE TABLE review_run (
    job_id TEXT PRIMARY KEY,
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    merge_base TEXT NOT NULL,
    run_dir TEXT NOT NULL,
    skill_sha256 TEXT,                    -- SHA-256 of the skill copy in the run directory
    review_name TEXT,                    -- file name of the review file at job start, if one existed
    previous_sha256 TEXT,                 -- SHA-256 of previous.md, null when no review file existed
    session_id TEXT,
    session_cost_usd REAL NOT NULL DEFAULT 0,   -- cumulative cost claude reports for the session
    cost_usd REAL NOT NULL DEFAULT 0,           -- sum of this job's call costs
    status TEXT NOT NULL,                 -- a JobStatus name
    reason_code TEXT,
    reason TEXT,
    lint_output TEXT,
    conflict_diff TEXT,
    promoted_path TEXT,
    promoted_sha256 TEXT,
    started_at TEXT NOT NULL,
    finished_at TEXT
);

CREATE INDEX idx_review_run_pr ON review_run(pr, started_at);

CREATE TABLE review_call (
    job_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    kind TEXT NOT NULL,                   -- review, repair or resume
    status TEXT NOT NULL,                 -- a RunStatus name
    reason_code TEXT,
    reason TEXT,
    session_id TEXT,
    cost_usd REAL NOT NULL,
    turns INTEGER NOT NULL,
    tokens_in INTEGER NOT NULL,
    tokens_out INTEGER NOT NULL,
    exit_code INTEGER,
    assertion_failures_json TEXT NOT NULL,
    PRIMARY KEY (job_id, seq)
);

CREATE TABLE review_denial (
    job_id TEXT NOT NULL,
    call_seq INTEGER NOT NULL,
    position INTEGER NOT NULL,
    tool_name TEXT NOT NULL,
    tool_use_id TEXT NOT NULL,
    tool_input_json TEXT NOT NULL,
    category TEXT NOT NULL,               -- WRITE, NETWORK or OTHER
    flagged INTEGER NOT NULL,
    PRIMARY KEY (job_id, call_seq, position)
);

CREATE TABLE review_canary_hit (
    job_id TEXT NOT NULL,
    call_seq INTEGER NOT NULL,
    position INTEGER NOT NULL,
    at TEXT NOT NULL,
    phase TEXT NOT NULL,
    fatal INTEGER NOT NULL,
    PRIMARY KEY (job_id, call_seq, position)
);

-- Accepted submit_finding calls per job. Resubmitting an id replaces the earlier one, as in the findings store
CREATE TABLE review_submission (
    job_id TEXT NOT NULL,
    file_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    submission_json TEXT NOT NULL,
    PRIMARY KEY (job_id, file_id)
);
