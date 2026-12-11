# Minispring Fixture

A small Java 21 project mimicking netspring's quirks for indexer and graph tests.

## Key features

- **Package mismatch**: Packages like `io.example.polymon.handlers.graphql` live under `polymon/handlers/graphql/`, not matching conventional source roots
- **Third-party stubs**: Minimal stubs for GraphQL, Spring, Flyway, JUnit, Immutables under `third_party_stubs/`
- **Entry points**: one or more of every `EntryPointKind` (DESIGN §9.5). GraphQL wiring the way S6 found netspring hard to read: builders held in local variables and in a field, passed to a helper (`ExperimentHandler#updateWiring`, `TypeFieldHandler#updateExperimentType`), chained, and configured in a `type("Experiment", b -> ...)` lambda (`AdminWiring`), with `sync`, `async` and the `org` factory. REST with and without a class prefix and `@RequestMapping(method = ...)`, a `OncePerRequestFilter` and a direct `Filter`, advice handlers, a Flyway migration, executor lambdas, method references and `new Thread(...)`, `@Scheduled` (netspring has none), `@PostConstruct`, `InitializingBean` and `SmartLifecycle`, `main` and `@Test`
- **GraphQL schema**: `polymon/handlers/graphql/schema/*.graphqls`, with a `schema {}` block and `extend type Query` and `Mutation`. One deliberate mismatch each way: `Query.archivedExperiments` has no resolver, and the `adminStats` fetcher has no schema field
- **Immutables**: `Experiment.java` is a `@Value.Immutable` type, and `ImmutableExperiment.java` is a hand-written stand-in for the class the processor would generate, so everything compiles

## Compilation

```bash
javac --release 21 -d out $(find . -name "*.java")
```

## Expected data

See `expected.json` for:
- Every entry point the index records, and nothing else: kind (as `EntryPointKind`), symbol, display name, cross-cutting and `detail` (the keys of `index.entry.EntryDetail`, `at` included)
- The schema check: schema files, matched root fields and the planted mismatches with `path:line`
- Sample call edges (caller → callee with resolution kind)
- Examples of each construct, as `File.java:line` or `File.java:from-to`
- The compilation command and any files it excludes

Symbol ids follow DESIGN §9.3 exactly: parameters as erasures with binary names (`io.example.third_party.graphql.TypeRuntimeWiring$Builder`), constructors by their simple type name (`SyncDataFetcher#SyncDataFetcher(...)`). `MinispringIndexTest` checks every section without normalising.
