# Minispring Fixture

A small Java 21 project mimicking netspring's quirks for indexer and graph tests.

## Key features

- **Package mismatch**: Packages like `io.example.polymon.handlers.graphql` live under `polymon/handlers/graphql/`, not matching conventional source roots
- **Third-party stubs**: Minimal stubs for GraphQL, Spring, Flyway, JUnit, Immutables under `third_party_stubs/`
- **Entry points**: GraphQL Query/Mutation fields, REST endpoints, servlet filter, Flyway migration
- **Immutables**: `Experiment.java` is a `@Value.Immutable` type, and `ImmutableExperiment.java` is a hand-written stand-in for the class the processor would generate, so everything compiles

## Compilation

```bash
javac --release 21 -d out $(find . -name "*.java")
```

## Expected data

See `expected.json` for:
- Entry points (kind, symbol, display name)
- Sample call edges (caller → callee with resolution kind)
- Examples of each construct, as `File.java:line` or `File.java:from-to`
- The compilation command and any files it excludes

Symbol ids follow DESIGN §9.3 exactly: parameters as erasures with binary names (`io.example.third_party.graphql.TypeRuntimeWiring$Builder`), constructors by their simple type name (`SyncDataFetcher#SyncDataFetcher(...)`). `MinispringIndexTest` checks every section without normalising.
