---
id: IDX-2
milestone: M4
depends: [IDX-1, S6, FIX-20, FIX-22]
module: index
owns:
  - "modules/index/src/*/java/dev/joao/skeptic/index/entry/**"
  - "modules/index/src/*/java/dev/joao/skeptic/index/internal/entry/**"
  - "modules/index/src/main/java/dev/joao/skeptic/index/internal/extract/UnitVisitors.java"
  - "modules/index/src/main/java/dev/joao/skeptic/index/internal/extract/MainEntryPoints.java"
  - "modules/index/src/main/java/dev/joao/skeptic/index/internal/db/**"
  - "modules/index/src/main/resources/db/index/V4__*.sql"
  - "modules/index/src/main/java/dev/joao/skeptic/index/JavaIndexer.java"
  - "modules/index/src/main/java/dev/joao/skeptic/index/IndexReport.java"
  - "modules/index/src/main/java/dev/joao/skeptic/index/IndexStore.java"
  - "modules/index/src/main/java/dev/joao/skeptic/index/SourceExport.java"
  - "modules/index/src/test/java/dev/joao/skeptic/index/**"
  - "modules/index/src/test/resources/entry/**"
  - "modules/index/README.md"
  - "modules/index/build.gradle.kts"
  - "fixtures/minispring/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/CodeFactsContract.java"
sec: false
status: ready
---

**Goal:** every entry point kind in DESIGN §9.5 recorded by the Java index, with factory fetchers, cross-cutting marks and the schema cross-check, so paths to entry points (GRF-2) and the Flow tab show the real GraphQL, REST, filter, background and lifecycle entry points instead of `MAIN` only. The main risk, from S6, is naming the parent type of a GraphQL fetcher when the `TypeRuntimeWiring.Builder` is held in a variable.

**Read:** DESIGN §1.4 (the entry point table and counts), §9.2-9.5, §6.4 (cross-cutting markers), IMPLEMENTATION §2-5 and §8, `spikes/s6/REPORT.md` (both parts, especially the S6b verdict), `spikes/s1/REPORT.md`, `modules/index/README.md` (the `UnitVisitor` extension point, run lifecycle, `SourceExport`), `MainEntryPoints` (the example to follow), `core.code` (`EntryPointFact`, `EntryPointKind`, `TestAnnotations`, `PathResult.recordedKinds`), `fixtures/minispring/README.md` and `expected.json`, `CLAUDE.md`. FIX-22 owns `modules/index/**` until it merges: start after it.

**Consumes (do not edit):** `core.code` main types, `UnitVisitor`, `UnitContext`, `FactSink`, `SymbolIds`, the rest of `internal.extract`, `SqliteCodeFacts`, `graphql-java` from the version catalogue.

**Coordinator grants:** add `implementation(libs.graphql.java)` to `modules/index/build.gradle.kts`. Add entry point tests to `CodeFactsContract` (additive only: every kind round-trips with its `detail`, several rows for one symbol). Adding files to `fixtures/minispring` (not rewriting existing ones, other modules' tests read them).

**Deliver:**
- One `UnitVisitor` per kind, registered in `UnitVisitors.defaults()`, all on bindings:
  - **GraphQL root and type fields:** `newTypeWiring("<Type>")` and `.dataFetcher("<field>", expr)`, with the builder followed through local variables, fields assigned once, helper methods in the same unit and builder chains (S6b). `Query` and `Mutation` give `GRAPHQL_QUERY` and `GRAPHQL_MUTATION`, any other type `GRAPHQL_FIELD`. The resolver is the method `expr` references, through the `sync` and `async` wrappers. A factory call (`commonFetchers_.org(Experiment.class)`) maps to the factory method, with one row per field bound through it.
  - **REST** (`@RestController` class prefix plus method mapping and verb, `@RequestMapping(method = ...)` included), **servlet filters** (any subtype of `Filter`, `doFilter` or `doFilterInternal`), **error handlers** (`@ExceptionHandler` in `@ControllerAdvice` and `@RestControllerAdvice`), **Flyway Java migrations** (subtypes of `BaseJavaMigration` or `JavaMigration`, `migrate`), **background** (runnables, lambdas and method references passed to `schedule*`, `submit`, `execute` on an executor type, and `new Thread(...)`, the symbol being the lambda or method run), **lifecycle** (`@PostConstruct`, `@PreDestroy`, overrides of `afterPropertiesSet`, `destroy`, `SmartLifecycle` start and stop), **tests** (`TestAnnotations`), and the existing `MAIN`.
- **Detail keys,** the convention GRF-2 and ANA-3 read, documented in the README: `type`, `field` (GraphQL), `via` (the factory method id), `wrapper` (the id of the `sync` or `async` method wrapping a fetcher), `verb`, `path` (REST), `class` (filters, handlers, migrations), `exception` (handlers), `scheduler` (background). Display names as in DESIGN §9.5 ("GraphQL mutation `updateExperiment`", "GraphQL field `Experiment.org` (via `CommonFetchers#org`)", "POST `/api/experiments`").
- **Cross-cutting:** filters and error handlers are entry points with `crossCutting = true`. The wrappers themselves are not entry points: they are named by `detail.wrapper` on the fetchers they wrap, so GRF-2 can count them.
- **Schema cross-check:** `SourceExport` also writes `*.graphqls` files. Parse them with graphql-java's `SchemaParser` (`extend type` included, root type names from a `schema {}` block when there is one), and match each `Query` and `Mutation` field to a recorded resolver. Store the result per run (V4 migration): matched, schema fields without a resolver, resolvers without a schema field, each with `path:line`. Expose it as `IndexStore.entryPointCheck(commit)` and in `IndexReport`. Cap the schema input (file count and bytes) and record a parse failure as a note, never a failed run.
- **Overlay cross-check without an overlay dependency:** a pure `entry.SurfaceCheck` in the public API that takes surfaces as plain records (`route` with verb and path, `gql-field` with type and field, each with file and line) and the commit's entry points, and returns mismatches. WF-5 feeds it the overlay's surfaces from OVL-1.
- **minispring:** a `.graphqls` schema with an `extend type Query` and one deliberate mismatch each way, a wiring class that holds the builder in a variable, a `new Thread(...)` and an `executor.schedule(...)`, an `InitializingBean`. Align `expected.json` kinds and display names with `EntryPointKind` and DESIGN §9.5 (it says `graphql_type_field` and `scheduled` today). netspring has no `@Scheduled` (DESIGN §1.4): keep minispring's but don't rely on it.

**Acceptance:**
- `MinispringIndexTest` finds every entry point in `expected.json`, at least one of each `EntryPointKind`, with its detail keys and display name, and nothing else.
- The schema check on minispring reports exactly the planted mismatches with their lines. `SurfaceCheck` has a positive and a negative case per surface kind.
- A builder held in a variable, a builder passed to a helper and a chained builder each name their parent type (one test each).
- Hostile inputs: a schema file over the cap, an unparseable schema and a `dataFetcher` with a computed field name are notes, never a failed run.
- `NetspringEntryPointsTest` (tag `netspring`): at least 95% of the root schema fields (`Query` and `Mutation`, about 306 by graphql-java in S6b) matched to resolvers, the figure and the unmatched list printed, counts per kind within the ranges of DESIGN §1.4 (filters 7, error handler files 6, migrations 11, main 17), and the run still within S1's time and 2 GB heap budget.

**Checks:** `CI=true ./gradlew :index:check`, then once, alone, `CI=true ./gradlew :index:netspringTest`, `CI=true ./gradlew :workflows:check` (it indexes minispring), `bin/check`, `bin/check-ownership IDX-2`.
