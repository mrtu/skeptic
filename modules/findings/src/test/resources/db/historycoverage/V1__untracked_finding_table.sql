-- EventCoverageTest: a later migration that adds a table holding finding state and forgets the history triggers.
CREATE TABLE finding_note (
    finding_key TEXT NOT NULL,
    note TEXT NOT NULL
);

-- One trigger of three is not enough
CREATE TABLE finding_tag (
    finding_key TEXT NOT NULL,
    tag TEXT NOT NULL
);

CREATE TRIGGER finding_tag_history_insert AFTER INSERT ON finding_tag
BEGIN
    INSERT INTO finding_change (scope_id, table_name, finding_key, op, old_json, new_json)
    VALUES (NULL, 'finding_tag', NEW.finding_key, 'INSERT', NULL, json_object('tag', NEW.tag));
END;
