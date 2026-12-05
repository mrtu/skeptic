-- Facts packs, one per (PR, head) (DESIGN §6.7, §12). Saving the same head again replaces the pack.
CREATE TABLE facts_pack (
    pr INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    merge_base TEXT NOT NULL,
    generated_at TEXT NOT NULL,
    facts_json TEXT NOT NULL,
    PRIMARY KEY (pr, head_sha)
);

CREATE INDEX idx_facts_pack_generated_at ON facts_pack(pr, generated_at DESC);
