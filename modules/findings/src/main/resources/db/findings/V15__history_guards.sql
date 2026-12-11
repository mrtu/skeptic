-- FIX-34 (THR review T1-1, T2-2, T2-6).

-- T1-1: history stays append-only against INSERT OR REPLACE. With recursive_triggers off, a replace deletes the row it
-- conflicts with without firing the delete trigger, so a new row that would collide with an event or a message is
-- refused before it is inserted: an existing id, an existing (finding_key, seq), an existing backfill_key.
CREATE TRIGGER finding_event_no_replace BEFORE INSERT ON finding_event
WHEN EXISTS (SELECT 1 FROM finding_event e
             WHERE e.id = NEW.id
                OR (e.finding_key = NEW.finding_key AND e.seq = NEW.seq)
                OR (NEW.backfill_key IS NOT NULL AND e.backfill_key = NEW.backfill_key))
BEGIN
    SELECT RAISE(ABORT, 'finding_event is append-only');
END;

CREATE TRIGGER thread_message_no_replace BEFORE INSERT ON thread_message
WHEN EXISTS (SELECT 1 FROM thread_message m WHERE m.id = NEW.id)
BEGIN
    SELECT RAISE(ABORT, 'thread_message is append-only');
END;

-- T2-6: a finding that is deleted (a discarded draft, an undone add, a draft no job keeps) leaves no proposal
-- waiting: each lapses with the reason, in the scope of the deletion, as the merge and the export lapse theirs.
CREATE TRIGGER finding_delete_lapses_proposals AFTER DELETE ON finding
BEGIN
    UPDATE pending_edit SET state = 'REPLACED', closed_by = 'skeptic',
        closed_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now'),
        closed_reason = 'the finding was removed, so this proposal lapsed'
    WHERE finding_key = OLD.key AND state = 'PROPOSED';
END;

-- T2-2: file_text_json holds the finding's block as the review file had it, which can run to kilobytes. The history
-- keeps the fields, not the block, so a change row stays under its 8,000-byte cap rather than losing What, Failure
-- and Rule to the reduced form (T1-2).
DROP TRIGGER finding_history_insert;
DROP TRIGGER finding_history_update;
DROP TRIGGER finding_history_delete;

CREATE TRIGGER finding_history_insert AFTER INSERT ON finding
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', NEW.key, 'INSERT',
        NULL,
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', NEW.title, 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'verdict_reason', NEW.verdict_reason, 'mismatch_flags', NEW.mismatch_flags, 'file_block_hash', NEW.file_block_hash, 'merged_where', NEW.merged_where, 'file_text_json', (json_remove(NEW.file_text_json, '$.block') || '')) AS j,
                json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', substr(NEW.title, 1, 200), 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'file_block_hash', NEW.file_block_hash, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_history_update AFTER UPDATE ON finding
WHEN (OLD.key IS NOT NEW.key OR OLD.pr_number IS NOT NEW.pr_number OR OLD.file_id IS NOT NEW.file_id OR OLD.letter IS NOT NEW.letter OR OLD.current_severity IS NOT NEW.current_severity OR OLD.title IS NOT NEW.title OR OLD.introduced IS NOT NEW.introduced OR OLD.origin IS NOT NEW.origin OR OLD.status IS NOT NEW.status OR OLD.verdict IS NOT NEW.verdict OR OLD.verdict_reason IS NOT NEW.verdict_reason OR OLD.mismatch_flags IS NOT NEW.mismatch_flags OR OLD.file_block_hash IS NOT NEW.file_block_hash OR OLD.merged_where IS NOT NEW.merged_where OR OLD.file_text_json IS NOT NEW.file_text_json)
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', NEW.key, 'UPDATE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', OLD.title, 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'verdict_reason', OLD.verdict_reason, 'mismatch_flags', OLD.mismatch_flags, 'file_block_hash', OLD.file_block_hash, 'merged_where', OLD.merged_where, 'file_text_json', (json_remove(OLD.file_text_json, '$.block') || '')) AS j,
                json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', substr(OLD.title, 1, 200), 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'file_block_hash', OLD.file_block_hash, 'truncated', 1) AS r)),
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', NEW.title, 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'verdict_reason', NEW.verdict_reason, 'mismatch_flags', NEW.mismatch_flags, 'file_block_hash', NEW.file_block_hash, 'merged_where', NEW.merged_where, 'file_text_json', (json_remove(NEW.file_text_json, '$.block') || '')) AS j,
                json_object('key', NEW.key, 'pr_number', NEW.pr_number, 'file_id', NEW.file_id, 'letter', NEW.letter, 'current_severity', NEW.current_severity, 'title', substr(NEW.title, 1, 200), 'introduced', NEW.introduced, 'origin', NEW.origin, 'status', NEW.status, 'verdict', NEW.verdict, 'file_block_hash', NEW.file_block_hash, 'truncated', 1) AS r)));
END;

CREATE TRIGGER finding_history_delete AFTER DELETE ON finding
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES ((SELECT s.id FROM finding_event_scope s ORDER BY s.id DESC LIMIT 1), 'finding', OLD.key, 'DELETE',
        (SELECT CASE WHEN length(CAST(j AS BLOB)) <= 8000 THEN j ELSE r END
            FROM (SELECT json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', OLD.title, 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'verdict_reason', OLD.verdict_reason, 'mismatch_flags', OLD.mismatch_flags, 'file_block_hash', OLD.file_block_hash, 'merged_where', OLD.merged_where, 'file_text_json', (json_remove(OLD.file_text_json, '$.block') || '')) AS j,
                json_object('key', OLD.key, 'pr_number', OLD.pr_number, 'file_id', OLD.file_id, 'letter', OLD.letter, 'current_severity', OLD.current_severity, 'title', substr(OLD.title, 1, 200), 'introduced', OLD.introduced, 'origin', OLD.origin, 'status', OLD.status, 'verdict', OLD.verdict, 'file_block_hash', OLD.file_block_hash, 'truncated', 1) AS r)),
        NULL);
END;

