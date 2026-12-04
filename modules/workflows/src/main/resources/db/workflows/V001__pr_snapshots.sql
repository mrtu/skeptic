-- PR snapshot store (DESIGN §12)
CREATE TABLE pr (
    pr INTEGER PRIMARY KEY,
    title TEXT NOT NULL,
    author TEXT NOT NULL,
    url TEXT NOT NULL,
    base_ref TEXT NOT NULL
);

CREATE TABLE pr_head (
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    merge_base TEXT NOT NULL,
    base_tip TEXT NOT NULL,
    synced_at TEXT NOT NULL,
    context_json TEXT NOT NULL,
    PRIMARY KEY (pr, head_sha)
);

CREATE INDEX idx_pr_head_synced_at ON pr_head(pr, synced_at DESC);
