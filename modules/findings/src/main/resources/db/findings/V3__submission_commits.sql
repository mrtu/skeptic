-- FIX-9 (F5-1): a live submit_finding no longer writes anchors or flow onto a finding that was merged. The merger
-- writes them after promotion, from the job's submissions, so each submission keeps the commits its anchors were
-- checked at. Null on rows written before this migration: the merger then leaves that finding's anchors as they are.
ALTER TABLE finding_submission ADD COLUMN head_sha TEXT;
ALTER TABLE finding_submission ADD COLUMN merge_base TEXT;
