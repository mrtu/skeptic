-- FIX-13 (wave M2b review, W-2): an edit of a finding the review file has closed since (a re-review fixed and removed
-- it) lapses at the next export: REPLACED, closed_by the export's job, and the reason here. Null on every other row.
ALTER TABLE pending_edit ADD COLUMN closed_reason TEXT;
