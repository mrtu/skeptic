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
| `SqliteCodeFacts` | `core.code.CodeFacts` over `index.db`. Only `READY` commits have facts |
| `IndexStore` | Commit lifecycle: `begin`, `ready`, `failed`, `failInterrupted` (call at start-up), `prune(keep)`, `report`, `compileErrors` |
| `IndexReport`, `CompileError` | What a run recorded: files, generated files, strict resolution rate, call sites, unresolved packages, missing jars, compile errors, duration, heap peak, error or note |
| `SourceExport` | Writes a commit's `.java` files and `maven_install.json` from `GitObjects` into a directory, an alternative to a checkout |

## How a run works

1. **Classpath.** Each `maven_install.json` artefact's jar is looked up in the Bazel repository cache at `<cache>/<sha256>/file` and linked as `<group>_<artifact>-<version>.jar`, because JDT picks the archive format from the extension. Missing jars are reported. A sha256 that isn't 64 hex digits is never used as a path.
2. **Immutables generation.** `javac -proc:only --release 21` with the pinned processor (read from the cache by its sha256 and verified, never from the PR's `maven_install.json`), over S1's input set: every `package-info.java`, the files with an Immutables type or style, and two hops of imports and same-package names. Style annotations (`@Value.Style` meta-annotations) are compiled first. javac exits 1 on netspring even when it works, so success is the count of generated files. Runs through `ProcessRunner` with an `@argfile`.
3. **Bind.** One `ASTParser.createASTs` call over every `.java` file plus the generated ones: JLS 21, bindings, bindings recovery and statements recovery, the running JDK on the boot classpath. Each unit is extracted in `acceptAST` and dropped. Generated units are bound so references to them resolve, but their declarations aren't stored, since they aren't files of the commit. Symbolic links in the tree are skipped.
4. **Write.** Rows go to `index.db` in 20,000-row batches on a writer thread, each in its own transaction, while JDT binds on. Symbol ids are interned per commit (`name` table), so references store integers.
5. **Lifecycle.** `INDEXING`, then `READY` with the figures, or `FAILED` with the reason and no rows. Indexing a commit again replaces it.

## Symbol ids (DESIGN §9.3)

- Types: the binary name, `io.x.Outer$Inner`, anonymous `io.x.Outer$1`, local `io.x.Outer$1Local`.
- Methods: `type#name(erasures)`, each parameter erased to its binary name, arrays and varargs as `[]`, type variables to their bound: `io.x.Repo#save(io.x.Entity)`.
- Constructors: the simple type name, `io.x.Hello#Hello()`, as `CodeFactsContract` has it. `SymbolFact.name()` is `<init>`.
- Fields and enum constants: `type#name`. Record components are fields.
- Lambdas: `<member>$lambda<n>`, numbered in source order within their method, nested lambdas included. In a field initializer the member is the field, in an initializer block `Type#<clinit>` or `Type#<init>`.
- Unresolved calls: `?#name(argCount)` with confidence `NAME`.

## References

`CALL` (positioned at the method name), `CONSTRUCTOR_CALL` (from `new` to the type, `this(...)`, `super(...)`, the superclass constructor of an anonymous class, enum constants), `METHOD_REF`, `FIELD_ACCESS`, `TYPE_USE` (not for the type of a `new`), `CONTAINS_LAMBDA` (at the `->`) and `CONTAINS_CLASS` (at `new`, or a local class's name). Each belongs to its innermost symbol, so a lambda's calls are the lambda's. Unresolved method references are left out: they have no reliable name or arity.

Overrides are direct: per supertype branch, the nearest declaration overridden, library supertypes included (`toString` overrides `java.lang.Object#toString()`).

## Resolution rate

S1's strict metric: resolved calls into the repository's own code over those plus every unresolved call, except unresolved calls whose receiver is a known library type. "Own code" is any type bound from source (generated sources included), which generalises S1's `io.netspring.` prefix.

## Extension point

`internal.extract.UnitVisitor` runs once per bound source unit after the core extraction, with the unit, its path and source, and the `FactSink`. Register visitors in `UnitVisitors.defaults()`. `MainEntryPoints` (process entry points, `public static void main(String[])`) is the first one. IDX-2 adds the others.
