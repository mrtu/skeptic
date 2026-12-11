-- THR-4 (finding-threads §2, §6): one row per ASK job, the agent's turn on one finding. Written when the job has
-- passed its checks and pinned its head, finished however the job ends. An ask is never resumed, so one call each.
CREATE TABLE ask_run (
    job_id TEXT PRIMARY KEY,
    pr INTEGER NOT NULL,
    finding_key TEXT NOT NULL,
    message_id TEXT NOT NULL,             -- the user's thread message the job answers
    head_sha TEXT NOT NULL,               -- the PR head the job pinned
    merge_base TEXT NOT NULL,
    run_dir TEXT NOT NULL,
    session_id TEXT,
    model TEXT NOT NULL,
    effort TEXT NOT NULL,
    budget_usd REAL NOT NULL,             -- the --max-budget-usd the call was given
    cost_usd REAL NOT NULL DEFAULT 0,
    tokens_in INTEGER NOT NULL DEFAULT 0,
    tokens_out INTEGER NOT NULL DEFAULT 0,
    turns INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL,                 -- the outcome, a JobStatus name
    reason_code TEXT,
    reason TEXT,
    reply_id TEXT,                        -- the agent's thread message, when it replied
    system_message_id TEXT,               -- Skeptic's thread message, when it said how the reply ended
    started_at TEXT NOT NULL,
    finished_at TEXT
);

CREATE INDEX idx_ask_run_finding ON ask_run(finding_key, started_at);
