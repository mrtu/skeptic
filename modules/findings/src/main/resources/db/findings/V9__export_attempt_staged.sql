-- FIX-19 (wave M3 review, F16-4): an attempt keeps the file it staged and the ids it gave the findings it added or
-- accepted. Recovery tells a promoted file the user changed since (its human pass entry is there) from one that never
-- promoted (the file still has the bytes the attempt read, or shows nothing of it), and stores each new finding under
-- the id the file has, even when an add of the same attempt was undone since. Null for attempts from before.
ALTER TABLE export_attempt ADD COLUMN staged BLOB;
ALTER TABLE export_attempt ADD COLUMN new_ids TEXT;                   -- finding key=file id, comma separated
