-- FIX-2 (W7): order snapshots by a number. synced_at holds Instant.toString(), whose fraction length varies, so
-- '...:00.5Z' sorted before '...:00Z'. synced_at_nanos is nanoseconds since the epoch, backfilled from the text.

ALTER TABLE pr_head ADD COLUMN synced_at_nanos INTEGER NOT NULL DEFAULT 0;

UPDATE pr_head SET synced_at_nanos =
    CAST(strftime('%s', substr(synced_at, 1, 19)) AS INTEGER) * 1000000000
    + CASE WHEN instr(synced_at, '.') > 0
           THEN CAST(substr(substr(synced_at, instr(synced_at, '.') + 1, length(synced_at) - instr(synced_at, '.') - 1)
                            || '000000000', 1, 9) AS INTEGER)
           ELSE 0 END;

DROP INDEX idx_pr_head_synced_at;
CREATE INDEX idx_pr_head_synced_at_nanos ON pr_head(pr, synced_at_nanos DESC);
