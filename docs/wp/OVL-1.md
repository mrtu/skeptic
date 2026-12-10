---
id: OVL-1
milestone: M4
depends: [FND-2, FND-4]
module: overlay
owns:
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/*.java"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/read/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/internal/read/**"
  - "modules/overlay/src/test/resources/read/**"
  - "modules/overlay/README.md"
  - "modules/overlay/build.gradle.kts"
  - "fixtures/overlay/**"
  - "fixtures/generate-from-manifest.sh"
  - "fixtures/verify.sh"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryOverlay.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/OverlayQueryContract.java"
sec: false
status: ready
---

**Goal:** the overlay reader (DESIGN §9.6): load the overlay checkout's `.ai/*.json` files and `global-index.yaml`, reload them when they change, join overlay entries to index symbols, mark entries stale against the viewed commit, and serve them through `OverlayQuery`. The Symbol panel, the `overlay` MCP tool, review unit bundles and OVL-2's validators all read the overlay through this.

**Read:** DESIGN §1.5 (files, CLI, precedence), §9.6, §10 (the overlay commit), §14 (overlay notes are untrusted input to later sessions), IMPLEMENTATION §2-5 and §8, `modules/overlay/README.md`, `core.overlay` (`OverlayQuery`, `OverlayNote`), `InMemoryOverlay`, `contracts/mcp-tools.json` (the `overlay` tool's output), `contracts/openapi.yaml` (`OverlayNote`), `fixtures/overlay`, `CLAUDE.md`. Learn the real file shapes read-only from `~/IdeaProjects/repo-overlays` (`OVERLAY_CREATION_GUIDE.md`, `bin/overlay`, one module's `.ai/`). Never copy real overlay content into the repo.

**Consumes (do not edit):** `core.overlay`, `core.code` (`CodeFacts`, `SymbolId`), `core.git` (`GitObjects`).

**Coordinator grants:** a new `OverlayQueryContract` in `core` test fixtures run against `InMemoryOverlay` and your reader (IMPLEMENTATION §3.1 lists one, none exists), with `InMemoryOverlay` changed only as the contract needs. The overlay parts of `fixtures/generate-from-manifest.sh` and `fixtures/verify.sh`, which write and check `fixtures/overlay/meta.json` today.

**Deliver:**
- **Fixture:** rebuild `fixtures/overlay` in the real checkout's layout (a `global-index.yaml` with modules and scope paths, a module directory per module with `.ai/index.json`, `meta.json`, `deps.json`, `findings.json`, `surfaces.json`), synthetic, describing minispring, with `sourceHash` from the fixture manifest. The flat files and duplicated `.ai/` copies there now go.
- **Reader** (`read.OverlayReader`, an `OverlayQuery`): parses every module, tolerating unknown keys, and skips a malformed file with a recorded error rather than failing. Bounded: file size cap, entry count cap, symbolic links never followed out of the checkout. Note text cut (about 2,000 characters) with control characters removed, since overlay prose reaches prompts and the UI (DESIGN §14).
- **Reload:** on a query, when a loaded file's modification time or size changed, checked at most every few seconds on the injected `Clock`. A failed reload keeps the last good state and reports the error.
- **Module of a path:** the longest `scopePath` prefix (DESIGN §10), as `moduleOf`.
- **Overlay commit:** the modules' `sourceHash`, resolved through `GitObjects` in Skeptic's main clone (the checkout is shallow). Modules that disagree are reported and the most common one wins.
- **Join:** overlay symbols (`fqn#member`, often without parameters) to index `SymbolId`s by module, file and name, through `CodeFacts` at the viewed commit when it is indexed. Overloads all get the note, marked ambiguous. Without an index, the join falls back to type and member name and says so.
- **Staleness:** an entry is stale when its file's blob differs between the overlay commit and the viewed commit (`GitObjects.blob`), or the file is gone.
- **Surfaces:** `read.OverlaySurfaces` in the public API, listing `route` and `gql-field` surfaces with file and line, for IDX-2's `SurfaceCheck` (WF-5 joins them).
- **Notes:** contract, logic, flags with evidence, open overlay findings and surfaces as `OverlayNote`s, plus what the `overlay` MCP tool needs (`reviewedAt` from `meta.json`), in a public view type if `OverlayNote` lacks it.
- README: public API, layout expected, limits, how to test.

**Acceptance:**
- `OverlayQueryContract` passes on `InMemoryOverlay` and on the reader over `fixtures/overlay`.
- Tests on `fixtures/overlay` (copied to a temporary directory): load, `moduleOf` with nested scope paths, join with and without an index, an overload, staleness after a file changes (fake git), reload after an edit, a malformed file skipped with its error, an oversized note cut, a symbolic link pointing out of the checkout ignored.
- `fixtures/verify.sh` passes.

**Out of scope:** validators, proposals and apply (OVL-2), wiring and configuration of the checkout path (APP-7).

**Checks:** `CI=true ./gradlew :overlay:check :core:check`, `fixtures/verify.sh`, `bin/check`, `bin/check-ownership OVL-1`.
