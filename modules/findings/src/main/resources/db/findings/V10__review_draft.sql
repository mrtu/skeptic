-- UX-5: the GitHub review the user prepares in Skeptic and posts by hand (UX §5, N2). One row per PR and head: the
-- PR's current draft is its row with the highest version. Text is the agent's and the user's, untrusted, stored as
-- given apart from control characters. Nothing here is ever sent to GitHub.

CREATE TABLE review_draft (
    pr_number INTEGER NOT NULL,
    head TEXT NOT NULL,                          -- the head the draft was written for
    merge_base TEXT NOT NULL,                    -- that head's merge-base, where BASE-side comments are read
    version INTEGER NOT NULL,                    -- increases on every save and regenerate, across heads
    event TEXT NOT NULL,                         -- COMMENT, APPROVE, REQUEST_CHANGES
    body TEXT NOT NULL,
    body_origin TEXT NOT NULL,                   -- AGENT, EDITED, HUMAN
    comments_json TEXT NOT NULL,                 -- the line comments, in order
    generated_json TEXT,                         -- what the agent's parts were generated as, null when nothing was
    generated_sha256 TEXT,                       -- of the review file's bytes they were generated from
    generated_at TEXT,                           -- ISO-8601 instant
    updated_at TEXT NOT NULL,                    -- ISO-8601 instant
    PRIMARY KEY (pr_number, head)
);

CREATE INDEX idx_review_draft_version ON review_draft (pr_number, version);
