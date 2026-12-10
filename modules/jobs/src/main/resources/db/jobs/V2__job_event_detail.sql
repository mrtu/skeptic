-- A structured detail on a job event (UX-4): the contract's TraceStep on an agent's steps, as a JSON object of at
-- most 2 KB. Absent on every other event.

ALTER TABLE job_event ADD COLUMN detail TEXT
    CHECK (detail IS NULL OR length(CAST(detail AS BLOB)) <= 2048);
