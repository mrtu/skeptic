-- The GraphQL schema check of each run (IDX-2, DESIGN §9.5): every root field of the commit's .graphqls files against
-- the fetchers the index recorded. `schema_files` is NULL for a run without a check (no schema file parsed), so a
-- check with nothing to report stays apart from no check.

ALTER TABLE commit_index ADD COLUMN schema_files INTEGER;

CREATE TABLE entry_point_check (
    commit_id INTEGER NOT NULL,
    seq       INTEGER NOT NULL,
    status    TEXT    NOT NULL CHECK (status IN ('MATCHED', 'NO_RESOLVER', 'NO_SCHEMA_FIELD')),
    type      TEXT    NOT NULL,
    field     TEXT    NOT NULL,
    path      TEXT    NOT NULL,
    line      INTEGER NOT NULL,
    resolver  TEXT,
    PRIMARY KEY (commit_id, seq)
) WITHOUT ROWID;
