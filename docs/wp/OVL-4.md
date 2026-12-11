---
id: OVL-4
milestone: M4
depends: []
module: external (~/IdeaProjects/repo-overlays)
owns: []
sec: false
status: ready
---

**Goal:** phase 1 of `docs/design/overlay-format.md` §5. These are the builder's additive changes, made in the user's overlay repository on a local branch. The user reviews and merges them. Nothing in the Skeptic repo changes except this package's report.

**Where:** `~/IdeaProjects/repo-overlays`, on a new local branch `skeptic-format-v1` taken from its current `main`. Never push, never merge into `main`, never rebase or reset `main`. Never run the refresh agents, `pass run` or anything that rewrites the netspring `.ai/` content in bulk. The backfills are the user's to run, documented as commands. You may run the builder's own tests and lint, and read-only commands on sample modules, with `--dry-run` where there is one.

**Deliver** (each with the builder's own tests where it has them, and a test added where it has none):
1. **`rev` stamping (P3):** each entry written or confirmed by a pass gets `rev: {at, by, sourceHash}`.
2. **`symbols[]` on findings (P5):** accepted by `findings import` (`ROW_KEYS`), with ids validated against a provided id map.
3. **Flag `evidence` and `id` (P6):** additive, and old flags still load.
4. **`flows.json` per module (P4):** schema version 1, plus an `overlay flow` command with the v1 arguments. Each flow has an id, name, description, `entry` (symbol id), steps of symbol ids with how each step reaches the next, and provenance. `--replace` is only taken when given.
5. **A flow check in `overlay changed`:** fresh, changed or broken against the call graph.
6. **`overlay ids <module> --map <file>`:** stamps `id` on Java entries from Skeptic's id map (GRF-3's `/ids`). Overloads get every candidate and are marked ambiguous, never guessed.
7. **`call-graph.json` from Skeptic's export** for Java modules (GRF-3's format): an `overlay graph <module> --from <export>` that writes the same file shape existing consumers read, with correct edges. Non-Java modules keep the GitNexus path. Until GRF-3 lands, build it against a synthetic export in the version 1 shape from `modules/graph/README.md` (or this brief), and mark it as unverified against the real export.
8. **Lint warnings (phase 3, warn only):** a Java entry without `id`, and a flow without `entry`.
9. **`MAINTAINING.md` and the README:** the new keys, the new commands, and the one-time backfills for the user to run.

**Report:** the branch name and commits, test results, what was verified on sample modules, the backfill commands, anything the builder's design made hard, and the Skeptic-side needs.
