-- FIX-13 (wave M2a review, F11-2): a job's discard of its live drafts marks its submissions discarded, and removes
-- only the drafts no other job still holds. A job that submits again holds its submissions again. Rows from before
-- this migration count as discarded, which is how discardDrafts treated every other job until now.
ALTER TABLE finding_submission ADD COLUMN discarded BOOLEAN NOT NULL DEFAULT 0;
UPDATE finding_submission SET discarded = 1;
