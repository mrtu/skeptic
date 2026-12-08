-- FIX-13 (wave 4 review, F9-3): a promoted review file that changed before its merge ran again is superseded: the
-- start-up re-merge marks it once and leaves it, rather than warning at every start for ever.
ALTER TABLE review_run ADD COLUMN superseded_at TEXT;
