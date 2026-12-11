---
id: REF-0
milestone: REF
depends: []
module: core, contracts, frontend mocks
owns:
  - "modules/core/src/main/java/dev/joao/skeptic/core/model/CodeRef*.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/model/Anchor.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/annotation/**"
  - "modules/core/src/test/java/dev/joao/skeptic/core/model/CodeRef*.java"
  - "modules/core/src/test/java/dev/joao/skeptic/core/annotation/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryAnnotations*.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/AnnotationProviderContract.java"
  - "contracts/code-ref-vectors.json"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
  - "modules/app/src/test/resources/api/pending-operations.txt"
  - "frontend/src/mocks/annotations.ts"
  - "frontend/src/mocks/annotations.test.ts"
  - "frontend/src/mocks/handlers.ts"
sec: false
status: ready
---

**Goal:** phase 1a of `docs/design/code-refs-and-annotations.md` (§9, REF-0), which the user accepted, including the Decisions at its end. It adds the shared types and the contract that every later REF package builds on. This package is normally the coordinator's (core and contracts). It is delegated with those paths granted.

**Read:** the design note in full (§2 `CodeRef`, §3 annotations, §4 graph-anchored items, §5 the API, §9 phases), `CLAUDE.md`, the `core` README, `core.model` (`Anchor`, `RepoPath`, `CommitSha`, `LineRange`, `SymbolId`), `contracts/openapi.yaml`, and `frontend/src/mocks`.

**Deliver (each with a failing test first):**
- **`core.model.CodeRef`:** commit, side, optional path, lines, symbol and callee, as in §2. Also `CodeRefs.parse` and `CodeRefs.format` for the canonical text form, with percent-encoding and bounds, and `Anchor.ref()`.
- **`contracts/code-ref-vectors.json`:** valid and invalid forms with their parsed values, used by Java now and TypeScript in REF-2.
- **`core.annotation`:** `Annotation`, `AnnotationTarget`, `ResolvedRef`, `AnnotationKinds` (the registry of kinds and their metadata), and the `AnnotationProvider` port. Add an in-memory fake and a contract test in testFixtures.
- **OpenAPI:** the `CodeRef`, `Annotation` and related schemas, plus `GET /api/prs/{n}/annotations` and `GET /api/code/{sha}/symbol` exactly as in §5. Both go in `pending-operations.txt`, additive, with a CHANGELOG row.
- **Frontend mocks:** `mocks/annotations.ts`, a 40-file PR with every kind (findings, hints, GitHub threads, overlay notes, flags, signals, flow steps, impacted flow points, story nodes, stage notes, proposal evidence, graph notes), including stale and hostile ones. Register it in `handlers.ts`.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership REF-0`.
