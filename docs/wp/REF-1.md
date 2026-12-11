---
id: REF-1
milestone: REF
depends: [REF-0]
module: app, findings, analyse, workflows, overlay
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/annotations/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/code/SymbolController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/code/Symbol*Test.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/AnnotationWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/AnnotationWiring*.java"
  - "modules/app/src/test/resources/api/*.txt"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/annotation/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/annotation/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/annotation/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/internal/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/main/resources/db/workflows/V023__*.sql"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/annotation/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/internal/annotation/**"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
sec: false
status: ready
---

**Goal:** phase 1b of `docs/design/code-refs-and-annotations.md` (§9, REF-1), including the user's Decisions. Serve the annotation model from the existing stores, read-only.

**Read:**
- the design note in full
- REF-0's types: `core.model.CodeRef`, `CodeRefs`, `Anchor.ref()`, `core.annotation` with `AnnotationKinds`, `AnnotationProvider` and its contract test
- `contracts/openapi.yaml` (`/api/prs/{n}/annotations`, `/api/code/{sha}/symbol`)
- the findings, analyse, workflows, overlay and app READMEs
- `AnchorService` (re-mapping)
- the code intel API (definitions)

**Deliver (each with a failing test first):**
- **One `AnnotationProvider` per source,** each in its own module's `annotation` package, all passing `AnnotationProviderContract`:
  - findings: findings with their anchors and flow steps, hints, proposal evidence
  - workflows: GitHub review threads from the snapshot
  - analyse: signals, stories with their nodes, impacted flow points from the stored plan
  - overlay: notes and flags when the overlay is configured
- **Resolution:** a ref with a quoted hash goes through `AnchorService`'s existing path. Line re-mapping covers refs without one. Symbol and edge refs re-anchor through the index, and lines follow when a symbol moved. `ResolvedRef` says how it resolved (exact, moved, lost).
- **`GET /api/prs/{n}/annotations?head=&kinds=&sources=&paths=`:** aggregates the providers, honours the filters, and sends an `ETag` with 304. An in-memory re-map cache is keyed by head and source version. A provider that fails or is off is reported in the page's batch status, never as an empty list.
- **`GET /api/code/{sha}/symbol?id=`:** the declaration of a symbol id (`Definition`), so symbol-only refs can open code.
- **Sync keeps GitHub's thread commit and side** (V023 or the snapshot JSON), so thread refs carry a real commit instead of the head.
- **Tests:** move the two operations to `implemented-operations.txt` and validate every response against the contract. Add a 40-file fixture PR with every kind, and a payload size test for it.

**Parallel:** REF-2 (frontend) runs in parallel and builds on REF-0's mocks. UX-14 may be merging in the frontend. Never touch frontend files.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership REF-1`.
