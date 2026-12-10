---
id: ANA-3
milestone: M4
depends: [ANA-0, ANA-1]
module: analyse
owns:
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/signals/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/internal/signals/**"
  - "modules/analyse/src/main/java/dev/joao/skeptic/analyse/internal/facts/TextSignalFactProvider.java"
  - "modules/analyse/src/test/resources/signals/**"
  - "modules/analyse/build.gradle.kts"
sec: false
status: ready
---

**Goal:** the full signal set of DESIGN §6.5: one class per signal behind one interface, each producing `core.plan.Signal` values (reasons to look, never findings) with a weight for the risk score. Start once ANA-1's types commit is on `master` (the coordinator merges it ahead of the rest of ANA-1). The work can be split across agents, one signal each, once the interface and runner land.

**Read:** DESIGN §6.5, §6.6, §6.7 (the tier 1 text signals ANA-0 already computes), §9.5, IMPLEMENTATION §2-5 and §8 (one file per signal), `modules/analyse/README.md`, ANA-0's `internal/facts/TextSignalFactProvider`, ANA-1's `analyse.changes` types, the IDX-2 brief (entry point detail keys), `core.plan.Signal`, `core.code`, `CLAUDE.md`.

**Consumes (do not edit):** `core.plan.Signal`, `core.code` (`CodeFacts`, `CodeIntel`, `EntryPointFact`), `core.git`, ANA-1's `changes` types.

**Fakes:** `InMemoryCodeFacts`, `StubCodeIntel`, `InMemoryGit`.

**Coordinator grants:** add `implementation(libs.graphql.java)` to `modules/analyse/build.gradle.kts` for the schema signal. You may move ANA-0's text checks out of `TextSignalFactProvider` into shared helpers under `internal/signals` and have the provider call them, with ANA-0's goldens unchanged.

**Deliver:**
- `signals.SignalDetector` (named so to avoid clashing with `core.plan.Signal`): a kind, what it needs (diff only, or the index at base, head or both), and `detect(SignalContext)`. `SignalContext` holds the scope, the diff, ANA-1's `ChangeSet`, `GitObjects`, and `CodeFacts` and `CodeIntel` for each side.
- `SignalRunner` that runs every detector, skips those whose index is not `READY` and records them as skipped with the reason (so no signal never reads as clean), and orders results deterministically. `SignalWeights` with defaults, overridable, used by ANA-2's risk formula.
- One class per signal, kebab-case kinds:
  - `new-entry-point` (check authorisation), `graphql-field-removed`, `graphql-field-retyped` (schema files parsed at base and head),
  - `broad-catch`, `empty-catch` (reuse ANA-0's checks, scoped to changed symbols),
  - `query-in-loop`, `http-in-loop` (a call to a DAO, JDBI or HTTP client target inside a loop of the enclosing method: index references at head plus a bounded lexical scan of that method's source, labelled heuristic), `outbound-call-without-timeout`,
  - `dao-without-tenant-scope` (a DAO call whose target has no org or app id parameter),
  - `new-config-key`, `new-dependency`,
  - `untested-change` (a changed symbol with no path from a `TEST` entry point), `test-deleted-with-code`, `test-disabled` (`@Disabled` or `@Ignore` added),
  - `applied-migration-edited`,
  - `high-fan-in` (a changed symbol with more callers than a threshold), `todo-without-ticket`.
- The name rules (DAO types, HTTP clients, timeout setters, tenant parameter names) in one resource file, so they can be tuned without code changes.
- Untrusted text (file names, code excerpts) goes into `message` quoted and cut, never as prose.

**Acceptance:**
- One positive and one negative test per signal (IMPLEMENTATION §6.6), plus an index-not-ready test for each index-based signal showing it is skipped, not empty.
- Weights: defaults documented, an override test.
- ANA-0's facts goldens pass unchanged.

**Out of scope:** the risk score and units (ANA-2), signals promoted to rules (Phase 5), Bazel checks.

**Checks:** `CI=true ./gradlew :analyse:check`, `bin/check`, `bin/check-ownership ANA-3`.
