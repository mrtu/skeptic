-- Overlay proposals (DESIGN §10, §12, OVL-2). Validated against the overlay checkout's head, never written to the
-- overlay here: WF-6 applies approved proposals and imports queued findings.

CREATE TABLE overlay_proposal (
    id             TEXT    PRIMARY KEY,
    job            TEXT,
    pr             INTEGER NOT NULL CHECK (pr > 0),
    base_sha       TEXT    NOT NULL,
    head_sha       TEXT    NOT NULL,
    kind           TEXT    NOT NULL CHECK (kind IN ('LEARN', 'FLOW', 'FLAG')),
    module         TEXT    NOT NULL,
    payload_json   TEXT    NOT NULL,
    validation_json TEXT   NOT NULL,
    status         TEXT    NOT NULL CHECK (status IN ('proposed', 'approved', 'applied', 'rejected')),
    replace        INTEGER NOT NULL DEFAULT 0 CHECK (replace IN (0, 1)),
    version        INTEGER NOT NULL DEFAULT 1,
    created_at     TEXT    NOT NULL,
    updated_at     TEXT    NOT NULL,
    decided_at     TEXT,
    applied_commit TEXT
);

CREATE INDEX overlay_proposal_status ON overlay_proposal (status, created_at);
CREATE INDEX overlay_proposal_pr ON overlay_proposal (pr, created_at);

CREATE TABLE overlay_finding_out (
    id              TEXT    PRIMARY KEY,
    job             TEXT    NOT NULL,
    pr              INTEGER NOT NULL CHECK (pr > 0),
    base_sha        TEXT    NOT NULL,
    head_sha        TEXT    NOT NULL,
    module          TEXT    NOT NULL,
    finding_key     TEXT,
    payload_json    TEXT    NOT NULL,
    validation_json TEXT    NOT NULL,
    status          TEXT    NOT NULL CHECK (status IN ('queued', 'imported', 'skipped')),
    overlay_id      TEXT,
    created_at      TEXT    NOT NULL,
    updated_at      TEXT    NOT NULL
);

CREATE INDEX overlay_finding_out_job ON overlay_finding_out (job, created_at);
