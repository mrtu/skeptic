-- What each job submitted through submit_finding, so reconcile merges exactly its own job's findings (DESIGN §7.7
-- step 5). A resubmitted id replaces the earlier form and keeps its position.

CREATE TABLE finding_submission (
    job_id TEXT NOT NULL,
    file_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    finding_key TEXT NOT NULL,
    submission_json TEXT NOT NULL,
    PRIMARY KEY (job_id, file_id)
);
