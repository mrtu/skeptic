-- AI-9 (explain-mode §7.1): one row per explanation the user asked for, keyed by PR, head and plan. Written by the
-- API when the user asks (REQUESTED), claimed once by its EXPLAIN job, finished however the job ends. Older rows stay,
-- so the latest is served and the earlier ones are history. An explanation is never resumed: one call each.
CREATE TABLE explanation (
    id TEXT PRIMARY KEY,                  -- ULID, the request the job's params name
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,               -- the PR head pinned when the user asked
    merge_base TEXT NOT NULL,
    plan_job TEXT NOT NULL,               -- the ANALYSE job whose plan's stories are explained
    job_id TEXT UNIQUE,                   -- the EXPLAIN job, once queued
    overlay_json TEXT NOT NULL DEFAULT '[]', -- [{module, commit}] of the modules the stories touch, at the run
    model TEXT NOT NULL,
    effort TEXT NOT NULL,
    budget_usd REAL,                      -- the --max-budget-usd the call was given
    status TEXT NOT NULL,                 -- REQUESTED, RUNNING, or how it ended (a JobStatus name)
    reason_code TEXT,
    reason TEXT,
    session_id TEXT,
    run_dir TEXT,
    cost_usd REAL NOT NULL DEFAULT 0,
    tokens_in INTEGER NOT NULL DEFAULT 0,
    tokens_out INTEGER NOT NULL DEFAULT 0,
    turns INTEGER NOT NULL DEFAULT 0,
    stories_json TEXT NOT NULL DEFAULT '[]', -- the explanation: [{story, flowSummary, stageNotes: [{symbol, note}]}]
    dropped INTEGER NOT NULL DEFAULT 0,   -- summaries and notes submit_explanation dropped
    dropped_json TEXT NOT NULL DEFAULT '[]',
    requested_at TEXT NOT NULL,
    requested_at_nanos INTEGER NOT NULL,
    started_at TEXT,
    finished_at TEXT
);

CREATE INDEX idx_explanation_pr ON explanation(pr, requested_at_nanos);
