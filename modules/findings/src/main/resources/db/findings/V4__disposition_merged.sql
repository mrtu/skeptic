-- FIX-11 (F9-4): a submit_disposition is live until its job's review file is merged. The merger sets merged, and
-- latestDispositions reads merged rows only, so a cancelled re-review's dispositions never count. Rows from before
-- this migration stay 0: nothing read them yet, and which of them were merged is not known.
ALTER TABLE disposition ADD COLUMN merged BOOLEAN NOT NULL DEFAULT 0;
