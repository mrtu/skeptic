-- index.db (DESIGN §12). One row set per indexed commit. Symbol ids are interned per commit in `name`, so
-- references, overrides and entry points store small integers instead of repeating long ids.

CREATE TABLE commit_index (
    id                INTEGER PRIMARY KEY,
    sha               TEXT    NOT NULL UNIQUE,
    status            TEXT    NOT NULL CHECK (status IN ('INDEXING', 'READY', 'FAILED')),
    files             INTEGER NOT NULL DEFAULT 0,
    generated_files   INTEGER NOT NULL DEFAULT 0,
    resolution_rate   REAL    NOT NULL DEFAULT 0,
    call_sites        INTEGER NOT NULL DEFAULT 0,
    unresolved_types  TEXT    NOT NULL DEFAULT '{}',
    missing_artifacts TEXT    NOT NULL DEFAULT '[]',
    compile_errors    INTEGER NOT NULL DEFAULT 0,
    error             TEXT,
    started_at        TEXT    NOT NULL,
    finished_at       TEXT,
    duration_ms       INTEGER,
    heap_peak_bytes   INTEGER
);

CREATE TABLE file (
    commit_id INTEGER NOT NULL,
    id        INTEGER NOT NULL,
    path      TEXT    NOT NULL,
    PRIMARY KEY (commit_id, id)
) WITHOUT ROWID;
CREATE UNIQUE INDEX file_by_path ON file (commit_id, path);

CREATE TABLE name (
    commit_id INTEGER NOT NULL,
    id        INTEGER NOT NULL,
    value     TEXT    NOT NULL,
    PRIMARY KEY (commit_id, id)
) WITHOUT ROWID;
CREATE UNIQUE INDEX name_by_value ON name (commit_id, value);

CREATE TABLE symbol (
    commit_id    INTEGER NOT NULL,
    name_id      INTEGER NOT NULL,
    kind         TEXT    NOT NULL,
    simple_name  TEXT    NOT NULL,
    signature    TEXT    NOT NULL,
    javadoc      TEXT,
    file_id      INTEGER NOT NULL,
    start_line   INTEGER NOT NULL,
    start_col    INTEGER NOT NULL,
    end_line     INTEGER NOT NULL,
    end_col      INTEGER NOT NULL,
    name_line    INTEGER NOT NULL,
    name_col     INTEGER NOT NULL,
    name_end_col INTEGER NOT NULL,
    enclosing_id INTEGER,
    modifiers    TEXT    NOT NULL,
    annotations  TEXT    NOT NULL
);
CREATE UNIQUE INDEX symbol_by_name ON symbol (commit_id, name_id);
CREATE INDEX symbol_by_file ON symbol (commit_id, file_id, start_line);

CREATE TABLE reference (
    commit_id  INTEGER NOT NULL,
    from_id    INTEGER NOT NULL,
    target_id  INTEGER NOT NULL,
    kind       TEXT    NOT NULL,
    file_id    INTEGER NOT NULL,
    line       INTEGER NOT NULL,
    col        INTEGER NOT NULL,
    end_line   INTEGER NOT NULL,
    end_col    INTEGER NOT NULL,
    confidence TEXT    NOT NULL
);
CREATE INDEX reference_by_target ON reference (commit_id, target_id);
CREATE INDEX reference_by_from ON reference (commit_id, from_id);
CREATE INDEX reference_by_file ON reference (commit_id, file_id, line);

CREATE TABLE override (
    commit_id     INTEGER NOT NULL,
    symbol_id     INTEGER NOT NULL,
    overridden_id INTEGER NOT NULL,
    PRIMARY KEY (commit_id, symbol_id, overridden_id)
) WITHOUT ROWID;
CREATE INDEX override_by_overridden ON override (commit_id, overridden_id);

CREATE TABLE entry_point (
    commit_id     INTEGER NOT NULL,
    seq           INTEGER NOT NULL,
    symbol_id     INTEGER NOT NULL,
    kind          TEXT    NOT NULL,
    display_name  TEXT    NOT NULL,
    cross_cutting INTEGER NOT NULL,
    detail        TEXT    NOT NULL,
    PRIMARY KEY (commit_id, seq)
) WITHOUT ROWID;

CREATE TABLE compile_error (
    commit_id INTEGER NOT NULL,
    file_id   INTEGER NOT NULL,
    line      INTEGER NOT NULL,
    message   TEXT    NOT NULL
);
CREATE INDEX compile_error_by_file ON compile_error (commit_id, file_id, line);
