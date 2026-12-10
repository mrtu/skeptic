-- Wave UXb review, F25-2: a draft's agent parts take the PR's pending human-pass edits into account. A digest of the
-- edits it was generated with, so a decision made after the first read reaches a draft the user has not touched and a
-- changed one says the review changed. Null in rows written before: such a draft is generated again once if untouched.

ALTER TABLE review_draft ADD COLUMN generated_edits_sha256 TEXT;
