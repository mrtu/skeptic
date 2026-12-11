-- WF-5 (DESIGN §5.5, §6, §12): the analyse job's stages and the plan it stores.
--
-- analyse_stage: one row per (PR, head, stage) that completed: changes, impact, signals, plan, facts. A restart, or a
-- second analyse job of the same head, skips the stages it finds here. The payload is the stage's result as JSON, read
-- by the stages after it. index_state is what both index sides were when the stages ran (base/head, such as
-- READY/FAILED): a head analysed while an index had failed is analysed again once the index is ready.
CREATE TABLE analyse_stage (
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    stage TEXT NOT NULL CHECK (stage IN ('changes', 'impact', 'signals', 'plan', 'facts')),
    index_state TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    job_id TEXT NOT NULL,
    completed_at TEXT NOT NULL,
    PRIMARY KEY (pr, head_sha, stage)
);

-- analyse_plan: the plan of a (PR, head), its PR-wide parts. Plans of older heads stay, so the latest plan of a PR
-- whose new head is not analysed yet is still readable. analysed_at_nanos orders a PR's plans, newest first.
CREATE TABLE analyse_plan (
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    merge_base TEXT NOT NULL,
    base_index TEXT NOT NULL,
    head_index TEXT NOT NULL,
    signals_json TEXT NOT NULL,
    pending_json TEXT NOT NULL,
    stories_json TEXT NOT NULL,
    verdicts_json TEXT NOT NULL,
    job_id TEXT NOT NULL,
    analysed_at TEXT NOT NULL,
    analysed_at_nanos INTEGER NOT NULL,
    PRIMARY KEY (pr, head_sha)
);

CREATE INDEX analyse_plan_latest ON analyse_plan (pr, analysed_at_nanos DESC);

-- review_unit (DESIGN §12): the plan's units in risk order, each with its context bundle (the unit MCP output).
-- Ids, paths and SHAs are plain strings. files_without_symbols is 1 for a unit holding a Java file the index skipped,
-- so it lists the file rather than its changed symbols.
CREATE TABLE review_unit (
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    id TEXT NOT NULL,
    position INTEGER NOT NULL CHECK (position >= 1),
    risk REAL NOT NULL,
    title TEXT NOT NULL,
    symbols_json TEXT NOT NULL,
    paths_json TEXT NOT NULL,
    signals_json TEXT NOT NULL,
    bundle_json TEXT NOT NULL,
    files_without_symbols INTEGER NOT NULL DEFAULT 0 CHECK (files_without_symbols IN (0, 1)),
    PRIMARY KEY (pr, head_sha, id),
    UNIQUE (pr, head_sha, position),
    FOREIGN KEY (pr, head_sha) REFERENCES analyse_plan (pr, head_sha) ON DELETE CASCADE
);
