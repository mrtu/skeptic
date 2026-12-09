-- FIX-19 (wave M3 review, WF4-3): the tips of master the nightly index enqueued, newest last. The prune keeps the latest
-- two, which git can't tell from the merge-bases of PRs, also on master. Only the newest ten rows are kept.
CREATE TABLE index_master_tip (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    sha TEXT NOT NULL
);
