-- FIX-9 (F6-4): when the findings store took the promoted review file. A run promoted but not merged (the merge
-- failed, or Skeptic stopped between the two) is merged again at the next start. A run promoted before this
-- migration was merged in the same job unless it then failed or never finished, so only those are left unmerged.
ALTER TABLE review_run ADD COLUMN merged_at TEXT;
UPDATE review_run SET merged_at = COALESCE(finished_at, started_at)
WHERE promoted_path IS NOT NULL AND status NOT IN ('FAILED', 'RUNNING', 'INTERRUPTED');
