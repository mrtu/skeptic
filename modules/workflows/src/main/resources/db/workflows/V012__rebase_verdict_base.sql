-- FIX-24 (wave UXa review, UX1-7): the base rebase_check.sh compared the previous head from (--old-base), so a carry
-- forward can refuse a verdict checked against another base than the review file's Base SHA. Empty for a verdict
-- recorded before it was kept.
ALTER TABLE rebase_verdict ADD COLUMN from_base TEXT;
