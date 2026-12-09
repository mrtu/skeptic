-- Source files whose extraction failed in a run (FIX-18 F15-4). A READY commit with skipped units misses their
-- declarations and calls, so the empty-result reasons name the count. Runs recorded before this have 0.

ALTER TABLE commit_index ADD COLUMN skipped_units INTEGER NOT NULL DEFAULT 0;
