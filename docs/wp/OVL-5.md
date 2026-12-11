---
id: OVL-5
milestone: M4
depends: [OVL-4]
module: external (repo-overlays, netspring-extra/_repo_overlays)
owns: []
sec: false
status: ready
---

**Goal:** the agents that create and refresh overlays produce the new format the user accepted (`docs/design/overlay-format.md`, Decisions). Today the guidance still describes the old shape, so a new or refreshed overlay comes out without ids, flows or provenance. OVL-4 changed the tooling only.

**Where:**
1. **`~/IdeaProjects/repo-overlays`,** on the existing local branch `skeptic-format-v1`, on top of OVL-4's commits: `OVERLAY_CREATION_GUIDE.md`, `CLAUDE.md`, any per-repo `.ai/README.md` templates the guide points to, and the pass and close-out prompts or templates in `tools/` or `bin/` if they hold instructions.
2. **`~/IdeaProjects/netspring-extra/_repo_overlays/`,** the canonical guidance (`CLAUDE.md`, `WORKFLOW.md`, `MAINTAINING.md`), on a new local branch `skeptic-overlay-guidance`. That repository has many unrelated uncommitted changes, so:
   - Never stash, reset, checkout files or add anything else.
   - Commit only those three paths, with `git commit -- <paths>`.
   - Switch back to `main` when done, leaving every other change exactly as it was.
   - Before editing, copy the three files to `~/IdeaProjects/netspring-extra/_repo_overlays/.skeptic-backup-2026-12-11/`.

**What the guidance must teach** (from the design note and OVL-4's commands, in the guide's own style):
- **Ids:** Java entries carry Skeptic symbol ids, stamped with `overlay ids` from `bin/skeptic export-graph`, never invented by the agent. Overloads stay ambiguous until a human picks.
- **Call edges for Java** come from Skeptic's export (`overlay graph`), not GitNexus. GitNexus stays for non-Java.
- **Flows** go in `flows.json` through `overlay flow`: an entry point (symbol id), steps as symbol ids with how each reaches the next, a name and description, and provenance. A flow's steps and edges must hold at the overlay commit. `--replace` is used only by choice.
- **`rev` stamps** go on each entry a pass writes or confirms.
- **Findings** carry `symbols[]`, and kinds come from the eight.
- **Flags** carry an `id` and structured `evidence`.
- **Refresh passes** re-check flows (`changed --graph`), treat broken flows as work, and never silently drop a flow.
- **The one-time backfills** go in MAINTAINING, as OVL-4 wrote them.
- **The mirror:** sync `repo-overlays`' MAINTAINING mirror with the canonical one so `tests/test_docs.py` passes on the branch.

**Rules:** never push, merge or rebase `main` in either repository. Never run refresh agents, `pass run`, backfills, `claude` or anything that rewrites `.ai/` content. Read-only commands and the builder's own tests are fine. Never read credential files. British English, short dashes, no semicolons in prose.

**Report:** the branches, the commits and their files, a short summary of each guidance change, test results (including `test_docs.py`), and anything left out.
