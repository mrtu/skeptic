-- THR-2 (finding-threads §1, §3, §5.1): threads, the agent's proposals and rollback. Named V14 because V13 is THR-1's
-- Java backfill.
--
-- A proposal is a pending_edit with origin AGENT_PROPOSAL in the state PROPOSED: it changes nothing until the user
-- accepts it (PENDING, decided_by and decided_at) or rejects it (REJECTED, with reject_reason). A merge or export that
-- closes its finding lapses it (REPLACED, closed_reason). basis_json is the finding as it was when proposed (status,
-- severity, block hash, its pending edits), so a proposal can be shown stale. A rollback's edits are origin ROLLBACK.
-- Existing rows are USER.

ALTER TABLE pending_edit ADD COLUMN origin TEXT NOT NULL DEFAULT 'USER';  -- USER, AGENT_PROPOSAL, ROLLBACK
ALTER TABLE pending_edit ADD COLUMN proposed_by_job TEXT;                -- the ASK job of a proposal
ALTER TABLE pending_edit ADD COLUMN message TEXT;                        -- the agent's reply that justified it
ALTER TABLE pending_edit ADD COLUMN rationale TEXT;                      -- the agent's rationale, untrusted
ALTER TABLE pending_edit ADD COLUMN basis_json TEXT;                     -- the finding when proposed
ALTER TABLE pending_edit ADD COLUMN decided_by TEXT;                     -- who accepted or rejected it
ALTER TABLE pending_edit ADD COLUMN decided_at TEXT;
ALTER TABLE pending_edit ADD COLUMN reject_reason TEXT;

CREATE INDEX idx_pending_edit_job ON pending_edit (proposed_by_job) WHERE proposed_by_job IS NOT NULL;

-- The finding's text as the review file last had it in the Findings section (title, Where, What, Failure, Rule,
-- Raised), JSON, written by the merge and the export. A reopen writes it back. file_block_hash is its SHA-256.
ALTER TABLE finding ADD COLUMN file_text_json TEXT;

-- §1: the messages of a finding's thread, append-only (no edit, no delete). Never posted, never written into the
-- review file. text and context are untrusted, stored as given apart from control characters.
CREATE TABLE thread_message (
    id TEXT PRIMARY KEY,                         -- ULID, the order within the thread
    pr_number INTEGER NOT NULL,
    finding_key TEXT NOT NULL,                   -- kept when the finding is gone: the thread stays readable
    author TEXT NOT NULL,                        -- USER, AGENT, SYSTEM
    by_name TEXT,                                -- the user's name, for USER
    text TEXT NOT NULL,
    context TEXT,                                -- pasted material a user message attaches, data
    job_id TEXT,                                 -- the ASK job that wrote it, or that a user message started
    head TEXT,                                   -- the PR head the message was about
    reply_to TEXT,                               -- the user message an agent or system message answers
    created_at TEXT NOT NULL
);

CREATE INDEX idx_thread_message_finding ON thread_message (finding_key, id);

CREATE TRIGGER thread_message_no_update BEFORE UPDATE ON thread_message
BEGIN
    SELECT RAISE(ABORT, 'thread_message is append-only');
END;

CREATE TRIGGER thread_message_no_delete BEFORE DELETE ON thread_message
BEGIN
    SELECT RAISE(ABORT, 'thread_message is append-only');
END;

-- An ASK job's reply until the job is sealed: a second reply replaces the first, and the seal posts it to
-- thread_message, so the thread itself stays append-only. Not finding state (EventCoverageTest's allow-list).
CREATE TABLE ask_reply (
    job_id TEXT PRIMARY KEY,
    id TEXT NOT NULL,                            -- the message id the reply gets in the thread
    pr_number INTEGER NOT NULL,
    finding_key TEXT NOT NULL,
    text TEXT NOT NULL,
    head TEXT NOT NULL,
    reply_to TEXT NOT NULL,
    created_at TEXT NOT NULL
);

-- An ASK job whose turn has ended: nothing more is taken from it.
CREATE TABLE ask_seal (
    job_id TEXT PRIMARY KEY,
    sealed_at TEXT NOT NULL,
    reply_id TEXT                                -- the reply it posted, NULL for a job that gave none
);

-- The history triggers again, with the new columns (THR-1's V12 lists each column), and thread_message's.

DROP TRIGGER finding_history_insert;
DROP TRIGGER finding_history_update;
DROP TRIGGER finding_history_delete;

CREATE TRIGGER finding_history_insert AFTER INSERT ON finding
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', NEW.key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', NEW.title, 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'verdict_reason', NEW.verdict_reason, 'mismatch_flags', NEW.mismatch_flags, 'file_block_hash', NEW.file_block_hash, 'merged_where', NEW.merged_where, 'file_text_json', NEW.file_text_json) AS j,
                json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', substr(NEW.title, 1, 200), 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'file_block_hash', NEW.file_block_hash, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_history_update AFTER UPDATE ON finding
WHEN (OLD.key IS NOT NEW.key OR OLD.pr_number IS NOT NEW.pr_number OR OLD.file_id IS NOT NEW.file_id OR OLD.letter IS NOT NEW.letter OR OLD.current_severity IS NOT NEW.current_severity OR OLD.title IS NOT NEW.title OR OLD.introduced IS NOT NEW.introduced OR OLD.origin IS NOT NEW.origin OR OLD.status IS NOT NEW.status OR OLD.verdict IS NOT NEW.verdict OR OLD.verdict_reason IS NOT NEW.verdict_reason OR OLD.mismatch_flags IS NOT NEW.mismatch_flags OR OLD.file_block_hash IS NOT NEW.file_block_hash OR OLD.merged_where IS NOT NEW.merged_where OR OLD.file_text_json IS NOT NEW.file_text_json)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', NEW.key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', OLD.title, 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'verdict_reason', OLD.verdict_reason, 'mismatch_flags', OLD.mismatch_flags, 'file_block_hash', OLD.file_block_hash, 'merged_where', OLD.merged_where, 'file_text_json', OLD.file_text_json) AS j,
                json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', substr(OLD.title, 1, 200), 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'file_block_hash', OLD.file_block_hash, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', NEW.title, 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'verdict_reason', NEW.verdict_reason, 'mismatch_flags', NEW.mismatch_flags, 'file_block_hash', NEW.file_block_hash, 'merged_where', NEW.merged_where, 'file_text_json', NEW.file_text_json) AS j,
                json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', substr(NEW.title, 1, 200), 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'file_block_hash', NEW.file_block_hash, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_history_delete AFTER DELETE ON finding
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', OLD.key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', OLD.title, 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'verdict_reason', OLD.verdict_reason, 'mismatch_flags', OLD.mismatch_flags, 'file_block_hash', OLD.file_block_hash, 'merged_where', OLD.merged_where, 'file_text_json', OLD.file_text_json) AS j,
                json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', substr(OLD.title, 1, 200), 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'file_block_hash', OLD.file_block_hash, 'truncated', 1) AS r)),
        NULL);
END;

DROP TRIGGER pending_edit_history_insert;
DROP TRIGGER pending_edit_history_update;
DROP TRIGGER pending_edit_history_delete;

CREATE TRIGGER pending_edit_history_insert AFTER INSERT ON pending_edit
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'pending_edit', NEW.finding_key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'payload_json', NEW.payload_json, 'created_by', NEW.created_by, 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', NEW.closed_by, 'closed_at', NEW.closed_at, 'closed_reason', NEW.closed_reason, 'origin', NEW.origin, 'proposed_by_job', NEW.proposed_by_job, 'message', NEW.message, 'rationale', NEW.rationale, 'basis_json', NEW.basis_json, 'decided_by', NEW.decided_by, 'decided_at', NEW.decided_at, 'reject_reason', NEW.reject_reason) AS j,
                json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'created_by', substr(NEW.created_by, 1, 200), 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', substr(NEW.closed_by, 1, 200), 'closed_at', NEW.closed_at, 'origin', NEW.origin, 'proposed_by_job', NEW.proposed_by_job, 'message', NEW.message, 'decided_by', substr(NEW.decided_by, 1, 200), 'decided_at', NEW.decided_at, 'truncated', 1) AS r)));
END;

CREATE TRIGGER pending_edit_history_update AFTER UPDATE ON pending_edit
WHEN (OLD.id IS NOT NEW.id OR OLD.pr_number IS NOT NEW.pr_number OR OLD.finding_key IS NOT NEW.finding_key OR OLD.kind IS NOT NEW.kind OR OLD.payload_json IS NOT NEW.payload_json OR OLD.created_by IS NOT NEW.created_by OR OLD.created_at IS NOT NEW.created_at OR OLD.state IS NOT NEW.state OR OLD.exported_by_job IS NOT NEW.exported_by_job OR OLD.closed_by IS NOT NEW.closed_by OR OLD.closed_at IS NOT NEW.closed_at OR OLD.closed_reason IS NOT NEW.closed_reason OR OLD.origin IS NOT NEW.origin OR OLD.proposed_by_job IS NOT NEW.proposed_by_job OR OLD.message IS NOT NEW.message OR OLD.rationale IS NOT NEW.rationale OR OLD.basis_json IS NOT NEW.basis_json OR OLD.decided_by IS NOT NEW.decided_by OR OLD.decided_at IS NOT NEW.decided_at OR OLD.reject_reason IS NOT NEW.reject_reason)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'pending_edit', NEW.finding_key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'payload_json', OLD.payload_json, 'created_by', OLD.created_by, 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', OLD.closed_by, 'closed_at', OLD.closed_at, 'closed_reason', OLD.closed_reason, 'origin', OLD.origin, 'proposed_by_job', OLD.proposed_by_job, 'message', OLD.message, 'rationale', OLD.rationale, 'basis_json', OLD.basis_json, 'decided_by', OLD.decided_by, 'decided_at', OLD.decided_at, 'reject_reason', OLD.reject_reason) AS j,
                json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'created_by', substr(OLD.created_by, 1, 200), 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', substr(OLD.closed_by, 1, 200), 'closed_at', OLD.closed_at, 'origin', OLD.origin, 'proposed_by_job', OLD.proposed_by_job, 'message', OLD.message, 'decided_by', substr(OLD.decided_by, 1, 200), 'decided_at', OLD.decided_at, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'payload_json', NEW.payload_json, 'created_by', NEW.created_by, 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', NEW.closed_by, 'closed_at', NEW.closed_at, 'closed_reason', NEW.closed_reason, 'origin', NEW.origin, 'proposed_by_job', NEW.proposed_by_job, 'message', NEW.message, 'rationale', NEW.rationale, 'basis_json', NEW.basis_json, 'decided_by', NEW.decided_by, 'decided_at', NEW.decided_at, 'reject_reason', NEW.reject_reason) AS j,
                json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'kind', NEW.kind, 'created_by', substr(NEW.created_by, 1, 200), 'created_at', NEW.created_at, 'state', NEW.state, 'exported_by_job', NEW.exported_by_job, 'closed_by', substr(NEW.closed_by, 1, 200), 'closed_at', NEW.closed_at, 'origin', NEW.origin, 'proposed_by_job', NEW.proposed_by_job, 'message', NEW.message, 'decided_by', substr(NEW.decided_by, 1, 200), 'decided_at', NEW.decided_at, 'truncated', 1) AS r)));
END;

CREATE TRIGGER pending_edit_history_delete AFTER DELETE ON pending_edit
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'pending_edit', OLD.finding_key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'payload_json', OLD.payload_json, 'created_by', OLD.created_by, 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', OLD.closed_by, 'closed_at', OLD.closed_at, 'closed_reason', OLD.closed_reason, 'origin', OLD.origin, 'proposed_by_job', OLD.proposed_by_job, 'message', OLD.message, 'rationale', OLD.rationale, 'basis_json', OLD.basis_json, 'decided_by', OLD.decided_by, 'decided_at', OLD.decided_at, 'reject_reason', OLD.reject_reason) AS j,
                json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'kind', OLD.kind, 'created_by', substr(OLD.created_by, 1, 200), 'created_at', OLD.created_at, 'state', OLD.state, 'exported_by_job', OLD.exported_by_job, 'closed_by', substr(OLD.closed_by, 1, 200), 'closed_at', OLD.closed_at, 'origin', OLD.origin, 'proposed_by_job', OLD.proposed_by_job, 'message', OLD.message, 'decided_by', substr(OLD.decided_by, 1, 200), 'decided_at', OLD.decided_at, 'truncated', 1) AS r)),
        NULL);
END;

CREATE TRIGGER thread_message_history_insert AFTER INSERT ON thread_message
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'thread_message', NEW.finding_key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'author', NEW.author, 'by_name', NEW.by_name, 'text', NEW.text, 'context', NEW.context, 'job_id', NEW.job_id, 'head', NEW.head, 'reply_to', NEW.reply_to, 'created_at', NEW.created_at) AS j,
                json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'author', NEW.author, 'by_name', substr(NEW.by_name, 1, 200), 'job_id', NEW.job_id, 'head', NEW.head, 'reply_to', NEW.reply_to, 'created_at', NEW.created_at, 'truncated', 1) AS r)));
END;

CREATE TRIGGER thread_message_history_update AFTER UPDATE ON thread_message
WHEN (OLD.id IS NOT NEW.id OR OLD.pr_number IS NOT NEW.pr_number OR OLD.finding_key IS NOT NEW.finding_key OR OLD.author IS NOT NEW.author OR OLD.by_name IS NOT NEW.by_name OR OLD.text IS NOT NEW.text OR OLD.context IS NOT NEW.context OR OLD.job_id IS NOT NEW.job_id OR OLD.head IS NOT NEW.head OR OLD.reply_to IS NOT NEW.reply_to OR OLD.created_at IS NOT NEW.created_at)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'thread_message', NEW.finding_key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'author', OLD.author, 'by_name', OLD.by_name, 'text', OLD.text, 'context', OLD.context, 'job_id', OLD.job_id, 'head', OLD.head, 'reply_to', OLD.reply_to, 'created_at', OLD.created_at) AS j,
                json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'author', OLD.author, 'by_name', substr(OLD.by_name, 1, 200), 'job_id', OLD.job_id, 'head', OLD.head, 'reply_to', OLD.reply_to, 'created_at', OLD.created_at, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'author', NEW.author, 'by_name', NEW.by_name, 'text', NEW.text, 'context', NEW.context, 'job_id', NEW.job_id, 'head', NEW.head, 'reply_to', NEW.reply_to, 'created_at', NEW.created_at) AS j,
                json_object('id', NEW.id, 'pr_number', NEW.pr_number, 'finding_key', NEW.finding_key, 'author', NEW.author, 'by_name', substr(NEW.by_name, 1, 200), 'job_id', NEW.job_id, 'head', NEW.head, 'reply_to', NEW.reply_to, 'created_at', NEW.created_at, 'truncated', 1) AS r)));
END;

CREATE TRIGGER thread_message_history_delete AFTER DELETE ON thread_message
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'thread_message', OLD.finding_key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'author', OLD.author, 'by_name', OLD.by_name, 'text', OLD.text, 'context', OLD.context, 'job_id', OLD.job_id, 'head', OLD.head, 'reply_to', OLD.reply_to, 'created_at', OLD.created_at) AS j,
                json_object('id', OLD.id, 'pr_number', OLD.pr_number, 'finding_key', OLD.finding_key, 'author', OLD.author, 'by_name', substr(OLD.by_name, 1, 200), 'job_id', OLD.job_id, 'head', OLD.head, 'reply_to', OLD.reply_to, 'created_at', OLD.created_at, 'truncated', 1) AS r)),
        NULL);
END;

