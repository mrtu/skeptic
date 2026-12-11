---
id: OVL-3
milestone: M4
depends: [OVL-1]
module: overlay
owns:
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/*.java"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/read/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/internal/read/**"
  - "modules/overlay/src/test/resources/read/**"
  - "modules/overlay/README.md"
  - "fixtures/overlay/**"
  - "contracts/mcp-tools.json"
  - "contracts/CHANGELOG.md"
sec: false
status: ready
---

**Goal:** phase 0 of `docs/design/overlay-format.md` §5. Skeptic's reader reads the real overlay, with no format change. Today it would load no modules from the user's checkout.

**Read:** `docs/design/overlay-format.md` in full, especially §1 (the real format) and §1.7 (each mismatch, a concrete fix), plus its Decisions. Also `modules/overlay/README.md` and the OVL-1 reader, `fixtures/overlay`, the `core.overlay` ports, `contracts/mcp-tools.json` (`overlay_*` tools, the `overlay_finding` kinds), and `CLAUDE.md`. You may read `~/IdeaProjects/repo-overlays` READ-ONLY to check shapes. Never copy its content or netspring source into this repo: the fixture is synthetic, shaped like the real thing with invented names.

**Deliver (each with a failing test first):**
- **Every §1.7 fix:**
  - modules found as directories holding `.ai/meta.json`, identified by their path, scoped by `meta.json` `scope.path`
  - `status.sourceHash` and `status.lastReviewedAt` read from `status`
  - surfaces read under `entries`, and dependencies under `outbound`
  - entry `name` with the optional namespace prefix
  - `file` resolved against the module's scope path
  - string evidence handled
  - each module's own recorded commit used, replacing the majority vote
- **A rebuilt `fixtures/overlay`** in the real layout, including the two hand-written `global-index.yaml` files, read only for their questions, and an overloaded name that the join reports as ambiguous.
- **The `overlay_finding` kinds** in `contracts/mcp-tools.json` become the overlay's eight. This is additive where possible, with a `contracts/CHANGELOG.md` row. Report anything else the change breaks.
- **An opt-in test against the real checkout,** tagged `live` and skipped by default. It asserts the reader finds all 152 modules and joins most Java entries.

**Acceptance:** run the tagged test once with a module and join count, and put the numbers in your report. `bin/build-slot bin/check` is green.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership OVL-3`.
