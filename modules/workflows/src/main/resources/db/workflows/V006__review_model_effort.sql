-- FIX-6: what each review ran with. A job's params may choose the model and effort (W1), and a resume runs with
-- the same ones, so they are recorded on the run. Null on rows written before this migration.
ALTER TABLE review_run ADD COLUMN model TEXT;
ALTER TABLE review_run ADD COLUMN effort TEXT;

-- FIX-5 records each submit_finding with its job in the findings store (FindingQuery.submissions), so the review
-- no longer keeps its own copy
DROP TABLE review_submission;
