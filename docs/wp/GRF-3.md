---
id: GRF-3
milestone: M4
depends: [GRF-2]
module: graph
owns:
  - "modules/graph/**"
  - "modules/code/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/code/**"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
  - "bin/skeptic"
  - "modules/app/src/test/resources/api/implemented-operations.txt"
sec: false
status: ready
---

**Goal:** the graph export of `docs/design/overlay-format.md` §4 (option B, chosen by the user). The overlay builder reads Skeptic's call graph and symbol ids instead of GitNexus.

**Deliver:**
- **`GET /api/code/{sha}/graph?scope=<path>`:** the symbols and edges under a path, as a stable, versioned JSON format.
  - symbols: Skeptic symbol ids (DESIGN §9.3), kind, file and line range
  - edges: kind, resolution (resolved or by name), and cross-cutting markers from GRF-2
  - entry points: the IDX-2 kinds and their detail
- **`GET /api/code/{sha}/ids?scope=`:** the mapping that the builder's `overlay ids` command uses to stamp entries, keyed by the overlay's `name` form (simple names, optional namespace) and file. Overloads are listed with every candidate id, never collapsed.
- **`bin/skeptic export-graph <sha> <scope> <out>`** for the builder to call. It indexes the commit if needed.
- **The format,** documented in `modules/graph/README.md` with a JSON schema, and version 1.
- **Tests:** round trip, overloads, a scope filter, and a 50,000-edge export under a generous time bound.

**Match the builder (OVL-4, done):** the overlay builder's branch `skeptic-format-v1` in `~/IdeaProjects/repo-overlays` defines version 1 as `schemas/skeptic-graph.v1.json` and `schemas/skeptic-ids.v1.json`. Read them with `git -C ~/IdeaProjects/repo-overlays show skeptic-format-v1:schemas/<file>` (read-only, never switch branches there). Your export must validate against both. Copy the two schemas into `modules/graph/src/test/resources/` (they are the user's own files, not netspring source), and validate the export against them in a test. Their extra needs:
- on symbols: `enclosing` (to fold lambdas and anonymous classes into their method), `overrides`, and `extends` and `implements`
- on dispatch edges: `via`
- constructor ids in `Type#Type(...)` form
- id-map names in the overlay form (`Outer.Inner.member`, no package, no namespace)

If a schema field can't be produced faithfully, report it rather than faking it.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership GRF-3`.
