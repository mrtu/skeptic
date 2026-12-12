-- REF-4 (code-refs-and-annotations §5): the citations an explanation's texts make as [[n]], each a code ref Skeptic
-- built from the index and the files at the explanation's pinned commits, never from the agent's text. A stage note's
-- edge (the call it sits on) is kept in stories_json beside its note. Rows from before keep none.
ALTER TABLE explanation ADD COLUMN refs_json TEXT NOT NULL DEFAULT '[]';  -- [{n, ref}], ref in the skeptic: text form
ALTER TABLE explanation ADD COLUMN refs_dropped INTEGER NOT NULL DEFAULT 0; -- refs and edges that did not resolve
