# index

JDT indexer, classpath, symbol IDs, references, overrides, entry points, `index.db` (DESIGN §9.2-9.5, spike S1).

- **Public API:** `dev.joao.skeptic.index`. Everything under `dev.joao.skeptic.index.internal` is private to this module.
- **May depend on:** core, store. JDT and Jackson are implementation dependencies.
- **Test:** `CI=true ./gradlew :index:check`. The netspring smoke: `CI=true ./gradlew :index:netspringTest`.

## Public API

| Type | Use |
|---|---|
| `IndexModule.SCHEMA` | The `index` Flyway schema. `index.db` is its own SQLite file: `SqliteDataSources.open`, then `SchemaMigrator.migrate(ds, List.of(IndexModule.SCHEMA))` |
| `JavaIndexer` | `index(commit, checkoutDir)` indexes a checkout of one commit and returns an `IndexReport`. Never throws for a bad tree: a failed run is `FAILED` with its reason |
| `IndexerConfig` | Work root, Bazel cache, pinned Immutables processor, javac, Java level. `netspring(workRoot, cache)` and `jdkOnly(workRoot)` |
| `ImmutablesProcessor` | The processor jar pinned by coordinate, version and sha256. `NETSPRING` is S1's `org.immutables:value` 2.10.1 |
| `SqliteCodeFacts` | `core.code.CodeFacts` over `index.db`. Only `READY` commits have facts. `snapshot(query)` runs a query in one deferred read transaction on one connection, so a re-index or prune committed after its first read is not seen until it ends (F15-1). `references(commit, kinds)` filters kinds in SQL (F15-3), `referencesTo(commit, id, limit)` cuts in SQL and `methodsAnnotated` matches annotations in SQL (F18-4, APP4-2). Meant for a pool of read connections (`SqliteDataSources.openReaders`): a read that can't get one in the pool's timeout throws `IndexBusyException` (APP4-1) |
| `IndexStore` | Commit lifecycle, one row per run: `begin`, `ready`, `failed`, `failInterrupted` (call at start-up), `prune(keep)`, `report` (the commit's status run), `run(id)` (one run), `compileErrors(commit, path?, limit)` (a path is matched in the query, M3-4), `entryPointCheck(commit)` (the GraphQL schema check of the status run, absent without a schema file that parsed) |
| `IndexReport`, `CompileError` | What a run recorded: files, generated files, strict resolution rate, call sites, unresolved packages, missing jars, compile errors, duration, heap peak, skipped units, the run's row id, error or note, and the schema check's counts (`entryPointCheck`). `status()` carries the skipped units and the run id into `IndexStatus` (F15-4) |
| `entry.EntryDetail` | The `detail` keys of `EntryPointFact`, the convention GRF-2, ANA-3 and WF-5 read (below) |
| `entry.EntryPointCheck` | The schema check: each root field `MATCHED`, `NO_RESOLVER` or `NO_SCHEMA_FIELD` with `path:line`, and its `Summary` (counts, `matchRate()`) |
| `entry.SurfaceCheck` | The overlay cross-check without an overlay dependency: `check(surfaces, entryPoints)` with `Route(verb, path, file, line)` and `GqlField(type, field, file, line)` surfaces, returning `NO_ENTRY_POINT` and `NO_SURFACE` mismatches. Pure. WF-5 feeds it OVL-1's surfaces |
| `SourceExport` | Writes a commit's `.java` files, its `.graphqls` schema files and `maven_install.json` from `GitObjects` into a directory, an alternative to a checkout. Throws when the listing has no `.java` file or a listed one can't be read, since `GitObjects.files` answers an empty list when `git ls-tree` fails |

## How a run works

1. **Classpath.** Each `maven_install.json` artefact's jar is looked up in the Bazel repository cache at `<cache>/<sha256>/file` and linked as `<group>_<artifact>-<version>.jar`, because JDT picks the archive format from the extension. Missing jars are reported. A sha256 that isn't 64 hex digits is never used as a path. Each jar is linked once however many artefacts name its sha, at most 20,000 jars are linked and 1,000 missing artefacts listed, and a link name over 200 characters is cut and given a hash suffix, so the PR's `maven_install.json` can't make the work unbounded.
2. **Immutables generation.** `javac -proc:only --release 21` with the pinned processor (read from the cache by its sha256 and verified, never from the PR's `maven_install.json`), over S1's input set: every `package-info.java`, the files with an Immutables type or style, and two hops of imports and same-package names. Style annotations (`@Value.Style` meta-annotations) are compiled first. javac exits 1 on netspring even when it works, so success is the count of generated files. Runs through `ProcessRunner` with an `@argfile`.
3. **Bind.** One `ASTParser.createASTs` call over every `.java` file plus the generated ones: JLS 21, bindings, bindings recovery and statements recovery, the running JDK on the boot classpath. Each unit is extracted in `acceptAST` and dropped. Generated units are bound so references to them resolve, but their declarations aren't stored, since they aren't files of the commit. Symbolic links in the tree are skipped. The bind runs on its own thread with a 512 MB stack, since JDT and the extraction recurse once per nested expression. A `StackOverflowError` even so fails the run with its reason. A tree without `.java` files fails, since a `READY` index of nothing would answer "no callers" for everything.
   - **One bad unit costs that unit.** The count of skipped units is stored (`commit_index.skipped_units`, V3) and reaches `IndexStatus.skippedUnits`. A unit's facts are held until its extraction and visitors finish. An exception or a `StackOverflowError` drops them (compile errors stay) and becomes a note in the report's `error`. A type whose id another file already declared is skipped with a note, keeping the first file's, and its file counts as skipped (F18-3). Fallback ids, when JDT has no binding, are built from type nodes and never from source text, so annotations and whitespace never reach an id.
4. **Write.** Rows go to `index.db` in 20,000-row batches on a writer thread, each in its own transaction, while JDT binds on. Symbol ids are interned per commit (`name` table), so references store integers.
5. **Lifecycle.** Each run has its own row: `INDEXING`, then `READY` with the figures, or `FAILED` with the reason and no rows. A re-index runs beside the commit's `READY` run and replaces it only when it is `READY` itself, so a failed re-index keeps the earlier facts. A commit's status is its `READY` run, or else its latest. `prune` never touches a run that is indexing, `ready` and `failed` on a row deleted under them drop the run's rows and return, `ready` on a run that is no longer `INDEXING` leaves its state (a run failed meanwhile loses its late rows), and row ids are never reused (`AUTOINCREMENT`).

6. **Stopped runs.** `IndexStore.onlyStopped` tells a run that says nothing of its commit: cancelled, interrupted by a stopped app (`failInterrupted` at start-up, `failIndexing`), or failed on a busy `index.db`. `JavaIndexer` stores `IndexStore.BUSY` for a failure with SQLite's BUSY or LOCKED anywhere in its cause chain, as a code or in a message, so a busy database at the start of a store transaction, which Spring reports without the word, is indexed again by the scheduler (wave UXa review, F22-2). Any other failure (a timeout, a child out of memory) would fail again and is kept.
7. **Reads.** `SqliteCodeFacts.compileErrors()` reads a snapshot's own compile errors on its connection, so a caller holding a reader never waits for a second (N20-1). `isReferenced` answers with `EXISTS` on `reference_by_target`, without reading any reference.

## Symbol ids (DESIGN §9.3)

- Types: the binary name, `io.x.Outer$Inner`, anonymous `io.x.Outer$1`, local `io.x.Outer$1Local`.
- Methods: `type#name(erasures)`, each parameter erased to its binary name, arrays and varargs as `[]`, type variables to their bound: `io.x.Repo#save(io.x.Entity)`.
- Constructors: the simple type name, `io.x.Hello#Hello()`, as `CodeFactsContract` has it. `SymbolFact.name()` is `<init>`.
- Fields and enum constants: `type#name`. Record components are fields.
- Lambdas: `<member>$lambda<n>`, numbered in source order within their method, nested lambdas included. In a field initializer the member is the field, in an initializer block `Type#<clinit>` or `Type#<init>`.
- Unresolved calls: `?#name(argCount)` with confidence `NAME`.

## References

`CALL` (positioned at the method name), `SUPER_CALL` (`super.m()`, `I.super.m()` and `super::m`, bound statically, so never expanded to overrides), `CONSTRUCTOR_CALL` (from `new` to the type, `this(...)`, `super(...)`, the superclass constructor of an anonymous class by its declaration's id, enum constants), `METHOD_REF`, `FIELD_ACCESS`, `TYPE_USE` (not for the type of a `new`), `CONTAINS_LAMBDA` (at the `->`) and `CONTAINS_CLASS` (at `new`, or a local class's name). Each belongs to its innermost symbol, so a lambda's calls are the lambda's. Unresolved method references are left out: they have no reliable name or arity.

Overrides are direct: per supertype branch, the nearest declaration overridden, library supertypes included (`toString` overrides `java.lang.Object#toString()`). An interface method implemented by inheritance is an override too: for `class C extends B implements I`, where `B` declares `m()` without implementing `I`, `B#m()` overrides `I#m()`, against the nearest interface declaration and only for implementations from source.

## Resolution rate

S1's strict metric: resolved calls into the repository's own code over those plus every unresolved call, except unresolved calls whose receiver is a known library type. "Own code" is any type bound from source (generated sources included), which generalises S1's `io.netspring.` prefix.

## Entry points (DESIGN §9.5)

One `UnitVisitor` per kind in `internal.entry`, registered in `UnitVisitors.defaults()` after `MainEntryPoints`, all on bindings. Annotations and framework types are matched by simple name (`RestController`, `BaseJavaMigration`), so netspring's Spring and minispring's stubs both count. Each visitor is guarded: an exception costs that kind's entry points of the unit and becomes a note, never the unit's other facts.

| Kind | What counts | Symbol | Display |
|---|---|---|---|
| `GRAPHQL_QUERY`, `GRAPHQL_MUTATION`, `GRAPHQL_FIELD` | `.dataFetcher("<field>", expr)` under the type of the `newTypeWiring("<Type>")` its builder came from. `Query` and `Mutation` give the first two kinds, any other type the third | The resolver `expr` references, through wrappers, or the factory method, or a lambda by its id | `GraphQL mutation updateExperiment`, `GraphQL field Experiment.org (via CommonFetchers#org)` |
| `REST` | Methods of a `@RestController` with `@GetMapping` to `@PatchMapping` or `@RequestMapping`. One row per path and verb | The method | `POST /api/experiments` |
| `SERVLET_FILTER` | Concrete subtypes of a servlet `Filter` (`*.servlet.Filter`) | The nearest `doFilterInternal`, else `doFilter` | `Filter TenantFilter (every matching request)` |
| `ERROR_HANDLER` | `@ExceptionHandler` methods of a `@ControllerAdvice` or `@RestControllerAdvice` class | The method | `Error handler GlobalExceptionHandler#handle` |
| `MIGRATION` | Concrete subtypes of `BaseJavaMigration` or `JavaMigration` | `migrate` | `Migration V12__AddIndex` |
| `BACKGROUND` | Lambdas, method references and runnables passed to `schedule*`, `submit` or `execute` on an executor (`java.util.concurrent.Executor`, Spring's `TaskScheduler` and `TaskExecutor`), to `new Thread(...)`, anonymous `Thread` subclasses, `@Scheduled` methods | What runs, a lambda by its id | `Scheduled task in ScheduledTasks#start`, `Thread in X#m` |
| `LIFECYCLE` | `@PostConstruct`, `@PreDestroy`, overrides of `afterPropertiesSet` (`InitializingBean`), `destroy` (`DisposableBean`), `start` and `stop` (`SmartLifecycle`) | The method | `Startup X#init`, `Shutdown X#stop` |
| `MAIN` | `public static void main(String[])` | The method | `Main X` |
| `TEST` | Methods with a `TestAnnotations` annotation | The method | `Test XTest#case` |

**GraphQL builders (S6b).** The builder a `dataFetcher` is called on is followed back to its `newTypeWiring` within the unit: fluent chains (a call returning its receiver's type), local variables (the last assignment before the use), fields (every value assigned in the unit), parameters of helper methods (every call in the unit, so a helper called for two types registers under both), helpers returning a builder, and the lambda parameter of `type("<Type>", b -> ...)` or `newTypeWiring("<Type>", b -> ...)`. Type names may be constants. A call with a functional argument (`sync(this::m)`) wraps it and is named by `wrapper`. A call without one (`commonFetchers_.org(Experiment.class)`) is a factory: the factory method is the symbol and `via`, one row per field bound through it. A field name that is not a constant, a builder whose type can't be found and a resolver that can't be found are notes in the run's report.

**Detail keys** (`entry.EntryDetail`), absent when they don't apply:

| Key | Kinds | Value |
|---|---|---|
| `at` | All | `path:line` of the registration call (GraphQL, background) or of the declaration |
| `type`, `field` | GraphQL | The parent type and field name |
| `wrapper` | GraphQL | The id of the outermost wrapper method, such as `CommonFetchers#sync(...)`. Wrappers are not entry points: GRF-2 counts the fetchers naming one to report "affects every GraphQL field it wraps" |
| `via` | GraphQL | The id of the factory method the fetcher came from |
| `verb`, `path` | REST | `GET` to `PATCH`, or `ANY`, and the class prefix and method path joined |
| `class` | REST, filters, error handlers, migrations | The id of the declaring class |
| `exception` | Error handlers | The handled exception ids, comma separated, from the annotation or else the `Throwable` parameters |
| `scheduler` | Background | `ScheduledExecutorService#scheduleAtFixedRate`, `new Thread` or `@Scheduled` |
| `phase` | Lifecycle | `startup` or `shutdown` |

**Cross-cutting.** Filters and error handlers are entry points with `crossCutting = true`. Wrappers are named by `detail.wrapper` instead.

**Schema check.** After the bind, `JavaIndexer` parses the tree's `*.graphqls` files one at a time with graphql-java's `SchemaParser` and matches each root field (`Query` and `Mutation`, or the types a `schema {}` block or `extend schema` names, `extend type` included) to the fetchers recorded under that type. The result is stored per run (`entry_point_check`, V4, with `commit_index.schema_files`, NULL without a check) and read with `IndexStore.entryPointCheck(commit)`. The input is capped at 2,000 files, 1 MiB each and 32 MiB in all. A file over a cap or one that doesn't parse is a note, never a failed run.

## Extension point

`internal.extract.UnitVisitor` runs once per bound source unit after the core extraction, with the unit, its path and source, and the `FactSink`. Register visitors in `UnitVisitors.defaults()`. `MainEntryPoints` (process entry points, `public static void main(String[])`) is the first one, then `internal.entry.EntryPointVisitors.all(notes)`. Visitors implementing `EntryNotes.Noting` have their notes added to the run's report.
