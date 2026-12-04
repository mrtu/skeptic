# Minispring Fixture

A small Java 21 project mimicking netspring's quirks for indexer and graph tests.

## Key features

- **Package mismatch**: Packages like `io.example.polymon.handlers.graphql` live under `polymon/handlers/graphql/`, not matching conventional source roots
- **Third-party stubs**: Minimal stubs for GraphQL, Spring, Flyway, JUnit, Immutables under `third_party_stubs/`
- **Entry points**: GraphQL Query/Mutation fields, REST endpoints, servlet filter, Flyway migration
- **Compile note**: The reference to `ImmutableExperiment.builder()` in `Experiment.java:13` does not compile because the generated type does not exist in source. This is intentional and listed in `expected.json` as `expectedCompileErrors`.

## Compilation

```bash
javac --release 21 -d out -sourcepath . \
  $(find . -name "*.java" ! -path "*/polymon/model/Experiment.java")
```

Experiment.java is excluded due to the missing generated type reference.

## Expected data

See `expected.json` for:
- Entry points (kind, symbol, display name)
- Sample call edges (caller → callee with resolution kind)
- Expected compile errors
