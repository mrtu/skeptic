-- THR-1 (finding-threads §4): the history of every finding, append-only. Triggers on the tables that hold a finding's
-- state write each row change to finding_change, whatever code made it. A public mutating method of the findings module
-- opens a scope (one finding_event_scope row, read by the triggers) inside its transaction and, before it commits,
-- folds the scope's changes into one finding_event per finding touched, attributed to the actor and operation it
-- names, then deletes the changes and the scope row. A change made outside any scope keeps scope_id NULL and is folded
-- into an UNATTRIBUTED event by the next scope or read. Old and new values are capped at 8,000 bytes of JSON each, a
-- reduced form with the identifying columns and "truncated" above that, so a change row never exceeds 16 KiB.
-- The thread_message triggers come with THR-2. review_draft is not finding state (EventCoverageTest's allow-list).

CREATE TABLE finding_event_scope (
    id INTEGER PRIMARY KEY AUTOINCREMENT,        -- the newest open scope is the one the triggers attribute to
    actor_kind TEXT NOT NULL,
    actor_id TEXT,
    operation TEXT NOT NULL
);

CREATE TABLE finding_change (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,       -- the order of the changes
    scope_id INTEGER,                            -- NULL for a change made outside any scope
    table_name TEXT NOT NULL,
    finding_key TEXT,                            -- NULL for a disposition of an id no finding has
    op TEXT NOT NULL,                            -- INSERT, UPDATE, DELETE
    old_json TEXT,
    new_json TEXT
);

CREATE INDEX idx_finding_change_scope ON finding_change (scope_id, seq);

CREATE TABLE finding_event (
    id TEXT PRIMARY KEY,                         -- ULID, its time is the event's
    finding_key TEXT NOT NULL,
    pr_number INTEGER NOT NULL,
    seq INTEGER NOT NULL,                        -- 1, 2, 3... per finding
    at TEXT NOT NULL,                            -- ISO-8601 instant
    actor_kind TEXT NOT NULL,                    -- USER, ASK_JOB, REVIEW_JOB, EXPORT_JOB, CARRY_JOB, SYSTEM, UNATTRIBUTED
    actor_id TEXT,                               -- the user's name, or the job
    operation TEXT NOT NULL,
    reason TEXT,
    head TEXT,                                   -- the PR head the change was made at
    before_json TEXT,                            -- FindingSnapshot, at most 16 KiB. NULL for a creation or a backfill
    after_json TEXT,                             -- NULL once the finding is gone (a discarded draft, an undone add)
    refs_json TEXT NOT NULL,                     -- {edit, message, job, logEntry, rollbackOf}
    backfilled BOOLEAN NOT NULL DEFAULT 0,       -- folded from records kept before history was
    backfill_key TEXT                            -- the record a backfilled event came from, so a backfill runs once
);

CREATE UNIQUE INDEX idx_finding_event_seq ON finding_event (finding_key, seq);
CREATE INDEX idx_finding_event_pr ON finding_event (pr_number, at);
CREATE UNIQUE INDEX idx_finding_event_backfill ON finding_event (backfill_key) WHERE backfill_key IS NOT NULL;

-- Events are never updated or deleted
CREATE TRIGGER finding_event_no_update BEFORE UPDATE ON finding_event
BEGIN
    SELECT RAISE(ABORT, 'finding_event is append-only');
END;

CREATE TRIGGER finding_event_no_delete BEFORE DELETE ON finding_event
BEGIN
    SELECT RAISE(ABORT, 'finding_event is append-only');
END;

-- The watched tables. Updates that change no column fire nothing. finding_submission.discarded is the job's
-- bookkeeping, not the finding's, and a disposition counts once merged (F9-4): before, it is the agent's proposal.

CREATE TRIGGER finding_history_insert AFTER INSERT ON finding
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', NEW.key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', NEW.title, 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'verdict_reason', NEW.verdict_reason, 'mismatch_flags', NEW.mismatch_flags, 'file_block_hash', NEW.file_block_hash, 'merged_where', NEW.merged_where) AS j,
                json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', substr(NEW.title, 1, 200), 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'file_block_hash', NEW.file_block_hash, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_history_update AFTER UPDATE ON finding
WHEN (OLD.key IS NOT NEW.key OR OLD.pr_number IS NOT NEW.pr_number OR OLD.file_id IS NOT NEW.file_id OR OLD.letter IS NOT NEW.letter OR OLD.current_severity IS NOT NEW.current_severity OR OLD.title IS NOT NEW.title OR OLD.introduced IS NOT NEW.introduced OR OLD.origin IS NOT NEW.origin OR OLD.status IS NOT NEW.status OR OLD.verdict IS NOT NEW.verdict OR OLD.verdict_reason IS NOT NEW.verdict_reason OR OLD.mismatch_flags IS NOT NEW.mismatch_flags OR OLD.file_block_hash IS NOT NEW.file_block_hash OR OLD.merged_where IS NOT NEW.merged_where)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', NEW.key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', OLD.title, 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'verdict_reason', OLD.verdict_reason, 'mismatch_flags', OLD.mismatch_flags, 'file_block_hash', OLD.file_block_hash, 'merged_where', OLD.merged_where) AS j,
                json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', substr(OLD.title, 1, 200), 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'file_block_hash', OLD.file_block_hash, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', NEW.title, 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'verdict_reason', NEW.verdict_reason, 'mismatch_flags', NEW.mismatch_flags, 'file_block_hash', NEW.file_block_hash, 'merged_where', NEW.merged_where) AS j,
                json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', substr(NEW.title, 1, 200), 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'file_block_hash', NEW.file_block_hash, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_history_delete AFTER DELETE ON finding
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', OLD.key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', OLD.title, 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'verdict_reason', OLD.verdict_reason, 'mismatch_flags', OLD.mismatch_flags, 'file_block_hash', OLD.file_block_hash, 'merged_where', OLD.merged_where) AS j,
                json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', substr(OLD.title, 1, 200), 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'file_block_hash', OLD.file_block_hash, 'truncated', 1) AS r)),
        NULL);
END;

CREATE TRIGGER finding_anchor_history_insert AFTER INSERT ON finding_anchor
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_anchor', NEW.finding_key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'commit_sha', NEW.commit_sha, 'path', NEW.path, 'side', NEW.side, 'line_start', NEW.line_start, 'line_end', NEW.line_end, 'quoted_sha256', NEW.quoted_sha256, 'role', NEW.role, 'derived', NEW.derived, 'status', NEW.status) AS j,
                json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'commit_sha', NEW.commit_sha, 'path', substr(NEW.path, 1, 500), 'side', NEW.side, 'line_start', NEW.line_start, 'line_end', NEW.line_end, 'quoted_sha256', NEW.quoted_sha256, 'role', NEW.role, 'derived', NEW.derived, 'status', NEW.status, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_anchor_history_update AFTER UPDATE ON finding_anchor
WHEN (OLD.finding_key IS NOT NEW.finding_key OR OLD.position IS NOT NEW.position OR OLD.commit_sha IS NOT NEW.commit_sha OR OLD.path IS NOT NEW.path OR OLD.side IS NOT NEW.side OR OLD.line_start IS NOT NEW.line_start OR OLD.line_end IS NOT NEW.line_end OR OLD.quoted_sha256 IS NOT NEW.quoted_sha256 OR OLD.role IS NOT NEW.role OR OLD.derived IS NOT NEW.derived OR OLD.status IS NOT NEW.status)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_anchor', NEW.finding_key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'commit_sha', OLD.commit_sha, 'path', OLD.path, 'side', OLD.side, 'line_start', OLD.line_start, 'line_end', OLD.line_end, 'quoted_sha256', OLD.quoted_sha256, 'role', OLD.role, 'derived', OLD.derived, 'status', OLD.status) AS j,
                json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'commit_sha', OLD.commit_sha, 'path', substr(OLD.path, 1, 500), 'side', OLD.side, 'line_start', OLD.line_start, 'line_end', OLD.line_end, 'quoted_sha256', OLD.quoted_sha256, 'role', OLD.role, 'derived', OLD.derived, 'status', OLD.status, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'commit_sha', NEW.commit_sha, 'path', NEW.path, 'side', NEW.side, 'line_start', NEW.line_start, 'line_end', NEW.line_end, 'quoted_sha256', NEW.quoted_sha256, 'role', NEW.role, 'derived', NEW.derived, 'status', NEW.status) AS j,
                json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'commit_sha', NEW.commit_sha, 'path', substr(NEW.path, 1, 500), 'side', NEW.side, 'line_start', NEW.line_start, 'line_end', NEW.line_end, 'quoted_sha256', NEW.quoted_sha256, 'role', NEW.role, 'derived', NEW.derived, 'status', NEW.status, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_anchor_history_delete AFTER DELETE ON finding_anchor
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_anchor', OLD.finding_key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'commit_sha', OLD.commit_sha, 'path', OLD.path, 'side', OLD.side, 'line_start', OLD.line_start, 'line_end', OLD.line_end, 'quoted_sha256', OLD.quoted_sha256, 'role', OLD.role, 'derived', OLD.derived, 'status', OLD.status) AS j,
                json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'commit_sha', OLD.commit_sha, 'path', substr(OLD.path, 1, 500), 'side', OLD.side, 'line_start', OLD.line_start, 'line_end', OLD.line_end, 'quoted_sha256', OLD.quoted_sha256, 'role', OLD.role, 'derived', OLD.derived, 'status', OLD.status, 'truncated', 1) AS r)),
        NULL);
END;

CREATE TRIGGER finding_flow_history_insert AFTER INSERT ON finding_flow
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_flow', NEW.finding_key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'symbol_id', NEW.symbol_id, 'path', NEW.path, 'line', NEW.line, 'note', NEW.note, 'computed', NEW.computed) AS j,
                json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'line', NEW.line, 'computed', NEW.computed, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_flow_history_update AFTER UPDATE ON finding_flow
WHEN (OLD.finding_key IS NOT NEW.finding_key OR OLD.position IS NOT NEW.position OR OLD.symbol_id IS NOT NEW.symbol_id OR OLD.path IS NOT NEW.path OR OLD.line IS NOT NEW.line OR OLD.note IS NOT NEW.note OR OLD.computed IS NOT NEW.computed)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_flow', NEW.finding_key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'symbol_id', OLD.symbol_id, 'path', OLD.path, 'line', OLD.line, 'note', OLD.note, 'computed', OLD.computed) AS j,
                json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'line', OLD.line, 'computed', OLD.computed, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'symbol_id', NEW.symbol_id, 'path', NEW.path, 'line', NEW.line, 'note', NEW.note, 'computed', NEW.computed) AS j,
                json_object('finding_key', NEW.finding_key, 'position', NEW.position, 'line', NEW.line, 'computed', NEW.computed, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_flow_history_delete AFTER DELETE ON finding_flow
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_flow', OLD.finding_key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'symbol_id', OLD.symbol_id, 'path', OLD.path, 'line', OLD.line, 'note', OLD.note, 'computed', OLD.computed) AS j,
                json_object('finding_key', OLD.finding_key, 'position', OLD.position, 'line', OLD.line, 'computed', OLD.computed, 'truncated', 1) AS r)),
        NULL);
END;

CREATE TRIGGER pending_edit_history_insert AFTER INSERT ON pending_edit
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'pending_edit', NEW.finding_key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'payload_json', NEW.payload_json, 'created_by', NEW.created_by, 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', NEW.closed_by, 'closed_at', NEW.closed_at, 'closed_reason', NEW.closed_reason) AS j,
                json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'created_by', substr(NEW.created_by, 1, 200), 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', substr(NEW.closed_by, 1, 200), 'closed_at', NEW.closed_at, 'truncated', 1) AS r)));
END;

CREATE TRIGGER pending_edit_history_update AFTER UPDATE ON pending_edit
WHEN (OLD.id IS NOT NEW.id OR OLD.pr_number IS NOT NEW.pr_number OR OLD.finding_key IS NOT NEW.finding_key OR OLD.kind IS NOT NEW.kind OR OLD.payload_json IS NOT NEW.payload_json OR OLD.created_by IS NOT NEW.created_by OR OLD.created_at IS NOT NEW.created_at OR OLD.state IS NOT NEW.state OR OLD.exported_by_job IS NOT NEW.exported_by_job OR OLD.closed_by IS NOT NEW.closed_by OR OLD.closed_at IS NOT NEW.closed_at OR OLD.closed_reason IS NOT NEW.closed_reason)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'pending_edit', NEW.finding_key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'payload_json', OLD.payload_json, 'created_by', OLD.created_by, 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', OLD.closed_by, 'closed_at', OLD.closed_at, 'closed_reason', OLD.closed_reason) AS j,
                json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'created_by', substr(OLD.created_by, 1, 200), 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', substr(OLD.closed_by, 1, 200), 'closed_at', OLD.closed_at, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'payload_json', NEW.payload_json, 'created_by', NEW.created_by, 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', NEW.closed_by, 'closed_at', NEW.closed_at, 'closed_reason', NEW.closed_reason) AS j,
                json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'created_by', substr(NEW.created_by, 1, 200), 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', substr(NEW.closed_by, 1, 200), 'closed_at', NEW.closed_at, 'truncated', 1) AS r)));
END;

CREATE TRIGGER pending_edit_history_delete AFTER DELETE ON pending_edit
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'pending_edit', OLD.finding_key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'payload_json', OLD.payload_json, 'created_by', OLD.created_by, 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', OLD.closed_by, 'closed_at', OLD.closed_at, 'closed_reason', OLD.closed_reason) AS j,
                json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'created_by', substr(OLD.created_by, 1, 200), 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', substr(OLD.closed_by, 1, 200), 'closed_at', OLD.closed_at, 'truncated', 1) AS r)),
        NULL);
END;

CREATE TRIGGER disposition_history_insert AFTER INSERT ON disposition
WHEN NEW.merged = 1
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'disposition', (SELECT f.key FROM finding f WHERE f.file_id = NEW.file_id LIMIT 1), 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('file_id', NEW.file_id, 'job_id', NEW.job_id, 'disposition', NEW.disposition, 'rationale', NEW.rationale, 'by', NEW.by, 'merged', NEW.merged) AS j,
                json_object('file_id', NEW.file_id, 'job_id', NEW.job_id, 'disposition', NEW.disposition, 'by', NEW.by, 'merged', NEW.merged, 'truncated', 1) AS r)));
END;

CREATE TRIGGER disposition_history_update AFTER UPDATE ON disposition
WHEN (OLD.file_id IS NOT NEW.file_id OR OLD.job_id IS NOT NEW.job_id OR OLD.disposition IS NOT NEW.disposition OR OLD.rationale IS NOT NEW.rationale OR OLD.by IS NOT NEW.by OR OLD.merged IS NOT NEW.merged) AND (OLD.merged = 1 OR NEW.merged = 1)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'disposition', (SELECT f.key FROM finding f WHERE f.file_id = NEW.file_id LIMIT 1), 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('file_id', OLD.file_id, 'job_id', OLD.job_id, 'disposition', OLD.disposition, 'rationale', OLD.rationale, 'by', OLD.by, 'merged', OLD.merged) AS j,
                json_object('file_id', OLD.file_id, 'job_id', OLD.job_id, 'disposition', OLD.disposition, 'by', OLD.by, 'merged', OLD.merged, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('file_id', NEW.file_id, 'job_id', NEW.job_id, 'disposition', NEW.disposition, 'rationale', NEW.rationale, 'by', NEW.by, 'merged', NEW.merged) AS j,
                json_object('file_id', NEW.file_id, 'job_id', NEW.job_id, 'disposition', NEW.disposition, 'by', NEW.by, 'merged', NEW.merged, 'truncated', 1) AS r)));
END;

CREATE TRIGGER disposition_history_delete AFTER DELETE ON disposition
WHEN OLD.merged = 1
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'disposition', (SELECT f.key FROM finding f WHERE f.file_id = OLD.file_id LIMIT 1), 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('file_id', OLD.file_id, 'job_id', OLD.job_id, 'disposition', OLD.disposition, 'rationale', OLD.rationale, 'by', OLD.by, 'merged', OLD.merged) AS j,
                json_object('file_id', OLD.file_id, 'job_id', OLD.job_id, 'disposition', OLD.disposition, 'by', OLD.by, 'merged', OLD.merged, 'truncated', 1) AS r)),
        NULL);
END;

CREATE TRIGGER finding_submission_history_insert AFTER INSERT ON finding_submission
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_submission', NEW.finding_key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('job_id', NEW.job_id, 'file_id', NEW.file_id, 'position', NEW.position, 'finding_key', NEW.finding_key, 'submission_json', NEW.submission_json, 'head_sha', NEW.head_sha, 'merge_base', NEW.merge_base, 'discarded', NEW.discarded) AS j,
                json_object('job_id', NEW.job_id, 'file_id', NEW.file_id, 'position', NEW.position, 'finding_key', NEW.finding_key, 'head_sha', NEW.head_sha, 'merge_base', NEW.merge_base, 'discarded', NEW.discarded, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_submission_history_update AFTER UPDATE ON finding_submission
WHEN (OLD.job_id IS NOT NEW.job_id OR OLD.file_id IS NOT NEW.file_id OR OLD.position IS NOT NEW.position OR OLD.finding_key IS NOT NEW.finding_key OR OLD.submission_json IS NOT NEW.submission_json OR OLD.head_sha IS NOT NEW.head_sha OR OLD.merge_base IS NOT NEW.merge_base)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_submission', NEW.finding_key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('job_id', OLD.job_id, 'file_id', OLD.file_id, 'position', OLD.position, 'finding_key', OLD.finding_key, 'submission_json', OLD.submission_json, 'head_sha', OLD.head_sha, 'merge_base', OLD.merge_base, 'discarded', OLD.discarded) AS j,
                json_object('job_id', OLD.job_id, 'file_id', OLD.file_id, 'position', OLD.position, 'finding_key', OLD.finding_key, 'head_sha', OLD.head_sha, 'merge_base', OLD.merge_base, 'discarded', OLD.discarded, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('job_id', NEW.job_id, 'file_id', NEW.file_id, 'position', NEW.position, 'finding_key', NEW.finding_key, 'submission_json', NEW.submission_json, 'head_sha', NEW.head_sha, 'merge_base', NEW.merge_base, 'discarded', NEW.discarded) AS j,
                json_object('job_id', NEW.job_id, 'file_id', NEW.file_id, 'position', NEW.position, 'finding_key', NEW.finding_key, 'head_sha', NEW.head_sha, 'merge_base', NEW.merge_base, 'discarded', NEW.discarded, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_submission_history_delete AFTER DELETE ON finding_submission
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding_submission', OLD.finding_key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('job_id', OLD.job_id, 'file_id', OLD.file_id, 'position', OLD.position, 'finding_key', OLD.finding_key, 'submission_json', OLD.submission_json, 'head_sha', OLD.head_sha, 'merge_base', OLD.merge_base, 'discarded', OLD.discarded) AS j,
                json_object('job_id', OLD.job_id, 'file_id', OLD.file_id, 'position', OLD.position, 'finding_key', OLD.finding_key, 'head_sha', OLD.head_sha, 'merge_base', OLD.merge_base, 'discarded', OLD.discarded, 'truncated', 1) AS r)),
        NULL);
END;
