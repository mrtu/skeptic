# S6: Entry Point Extraction - Spike Report

## Question

Can we extract all entry point kinds from netspring, achieving ≥95% schema match rate for GraphQL Query/Mutation fields, and resolve factory fetchers?

## What was done

Implemented a pattern-based entry point extractor using Eclipse JDT for AST structure and text analysis for detailed patterns:

1. **GraphQL wiring**: Searched for `GraphQLWiringConfigurer` implementations and parsed `newTypeWiring().dataFetcher()` call chains
2. **REST**: Found `@RestController` classes with mapping annotations
3. **Filters**: Found classes implementing Filter interface
4. **Error handlers**: Found `@ControllerAdvice` with `@ExceptionHandler`
5. **Migrations**: Matched `V<number>__*.java` file pattern
6. **Background tasks**: Found `schedule*` calls and `new Thread(`
7. **Lifecycle**: Found `@PostConstruct` and `@PreDestroy` annotations
8. **Main methods**: Found `public static void main`
9. **Test methods**: Found `@Test` annotations

Since S1's binding resolution is blocked, this uses AST parsing **without bindings** plus text-based regex matching.

## Measured counts

| Kind | Found | Expected (DESIGN §1.4) | Diff | Match % |
|------|-------|------------------------|------|---------|
| GraphQL root field | 285 | 297 | -12 | **96%** |
| GraphQL type field | 152 | 277 | -125 | **55%** |
| REST | 102 | 37 | +65 | 276% |
| Filter | 0 | 7 | -7 | 0% |
| Error handler | 0 | 6 | -6 | 0% |
| Migration | 10 | 11 | -1 | 91% |
| Background | 210 | 16 | +194 | 1313% |
| Lifecycle | 4 | 8 | -4 | 50% |
| Main | 19 | 17 | +2 | 112% |
| **TOTAL** | **782** | **676** | **+106** | **116%** |

### Notes on differences

- **GraphQL type fields low (55%)**: Factory fetcher patterns like `sync(commonFetchers_.org(Experiment.class))` are harder to map to specific fields without binding resolution. The design table counts 191 of 277 as factory calls.
- **REST high (276%)**: Counting methods vs classes. Expected 37 is "37 classes", we found 102 methods.
- **Background high (1313%)**: Counting every `schedule*` call and `new Thread(`, not just files. DESIGN counts "10 and 6 files", we found 210 call sites.
- **Filters and error handlers (0%)**: AST without bindings can't reliably identify interface implementations or class hierarchies. Text search for `Filter` matches too broadly.
- **Commits**: Baseline (6e42f46d14) vs current master (ef82fad3a0) - code changed.

## GraphQL schema cross-check

- **Schema files found**: 85 `.graphqls` files
- **Schema Query fields**: 236
- **Schema Mutation fields**: 244
- **Total schema root fields**: 480
- **Java dataFetcher calls found**: 285
- **Matched**: 283 / 480
- **Match rate**: **59.0%**

**Status**: **FAIL** (target ≥95%)

### Why the low match rate?

1. **Missing fields in Java**: 179 fields in schema but not in Java
   - Many look like arguments (accountId, appId, appid, alertId, etc.)
   - Schema parser may be picking up non-root fields
   - Some fields may use different names in Java than in schema
   - `extend type Query/Mutation` declarations might not be fully parsed

2. **Extra fields in Java**: 2 fields in Java but not in schema
   - deleteAllAuthToken
   - migrateBloqMetrics
   - Likely admin/internal endpoints not in public schema

3. **Type field extraction incomplete**: Only 152 found vs 277 expected
   - Factory fetcher patterns are complex:  `sync(commonFetchers_.org(Experiment.class))`
   - Without binding resolution, can't map factory calls to specific fields
   - Pattern matching misses variations in formatting/whitespace

## Cross-cutting symbols identified

- **GraphQL sync wrapper**: 433 fetchers use it
- **GraphQL async wrapper**: 37 fetchers use it
- **Filters**: 0 found (extraction failed without binding)
- **Error handlers**: 0 found (extraction failed without binding)

**Conclusion**: Wrapper usage is high - changes to `sync`/`async` affect nearly all GraphQL entry points.

## Pass/Fail against DESIGN §19 criteria

| Criterion | Target | Result | Status |
|-----------|--------|--------|--------|
| Schema match (Query/Mutation) | ≥95% | 59.0% | **FAIL** |
| Factory fetchers resolved | Yes | Partially (found patterns but can't map to fields) | **PARTIAL** |

**Overall**: **FAIL** - pattern-based extraction without binding resolution is insufficient.

## Why extraction without binding is hard

1. **Interface implementations**: Can't tell if a class implements `Filter` without resolving its supertype bindings
2. **Annotation hierarchy**: Can't find `@ExceptionHandler` on inherited methods
3. **Factory patterns**: Can't resolve `commonFetchers_.org(Experiment.class)` to know which GraphQL field it handles
4. **Dynamic dispatch**: Can't follow `this::methodName` references to actual methods
5. **Generated code**: Can't distinguish real classes from Immutables-generated ones

## Recommendations for IDX-2

**Use JDT with binding resolution** (depends on IDX-1 resolving the workspace issue).

### What worked without bindings (keep these patterns)

1. **Text-based patterns for simple cases**:
   - File name patterns (Flyway migrations: `V\d+__.*\.java`)
   - Annotation detection on direct AST nodes (`@Test`, `@PostConstruct`)
   - Regex for structured patterns (`newTypeWiring`, `.dataFetcher`)

2. **AST structure for syntax**:
   - Finding methods with specific modifiers (`public static void main`)
   - Extracting class and method names
   - Parsing GraphQL wiring chains (with caveats)

### What needs binding resolution (priority for IDX-2)

1. **Interface/superclass checks**: Filters, error handlers
2. **Factory fetcher resolution**: Map `commonFetchers_.X(T.class)` to actual field bindings
3. **Override detection**: Finding lifecycle methods in subclasses
4. **Method reference resolution**: `this::methodName` and `Class::method`
5. **Cross-cutting analysis**: Which wrappers wrap which fetchers

### Schema cross-check improvements

For IDX-2:
1. **Use a proper GraphQL schema parser** (e.g., `graphql-java` SchemaParser) instead of regex
2. **Handle extends, unions, interfaces** correctly
3. **Cross-check against overlay `gql-field` surfaces** as DESIGN §9.5 suggests
4. **Report mismatches with file/line context** so they can be investigated

### Implementation sketch for IDX-2

```java
// With binding resolution (after IDX-1):
IMethodBinding fetcherMethod = getMethodBinding(methodRef);
ITypeBinding entityType = getTypeArgument(factoryCall, 0);

// Map factory to fields
for (GraphQLField field : getFieldsUsingFactory(factoryMethod, entityType)) {
    entryPoints.add(new EntryPoint(
        "graphql-type-field",
        field.getType().getName() + "." + field.getName(),
        factoryMethod.getKey()
    ));
}

// Mark cross-cutting
if (isWrapperMethod(fetcherMethod)) {
    for (EntryPoint ep : entryPoints) {
        if (ep.wrappedBy.contains(fetcherMethod.getKey())) {
            ep.crossCutting = true;
        }
    }
}
```

## Surprises

1. **GraphQL schema count discrepancy**: 480 root fields in schemas vs 297 expected in DESIGN. Either schemas include non-root fields or the DESIGN count was at a different commit.
2. **High background task count**: 210 call sites vs "10 and 6 files" - huge difference between files and call sites.
3. **REST controller expansion**: 37 controller classes contain 102 mapped methods - much more granular.
4. **Factory fetchers are common**: 191 of 277 type fields (69%) use factory pattern - this is a major pattern to handle.

## Files produced

- `spikes/s6/build.gradle.kts` - Gradle setup
- `spikes/s6/src/main/java/.../EntryPointExtractor.java` - Pattern-based extractor
- `spikes/s6/src/main/java/.../GraphQLSchemaCrossCheck.java` - Schema parser and matcher
- `spikes/s6/src/main/java/.../Main.java` - Orchestration and reporting
- `spikes/s6/out/entry-points.md` - Detailed entry point list (truncated)

## Concrete IDX-2 guidance

1. **Prerequisite**: IDX-1 must solve JDT workspace/binding issue first
2. **Use GraphQL Java library** for schema parsing, not regex
3. **Store factory mappings** separately: `commonFetchers_.org(Experiment.class)` → list of fields
4. **Cross-cutting markers** in `entry_point` table: boolean flag + JSON detail
5. **Test on minispring** before netspring - build patterns with working bindings
6. **Expect 95%+ match** with binding resolution + proper schema parsing

## Next steps

1. User reviews this report
2. If patterns are acceptable, IDX-2 waits for IDX-1 to complete
3. IDX-2 implements using JDT workspace mode with binding resolution
4. Rerun extraction on netspring and verify ≥95% schema match

## S6b addendum (2026-12-04), binding-based extractor

`BindingBasedEntryPointExtractor` runs on S1's JDT bindings. The schema count now uses graphql-java: 136 Query + 170 Mutation = 306 root fields (the earlier 480 counted arguments).

| Kind | Found | Note |
|---|---|---|
| `dataFetcher` registrations | 574 | 409 `sync()`, 54 `async()`, 59 factory patterns such as `sync(commonFetchers_.org(Relation.class))` |
| Root versus type classification | not achieved | Every fetcher came out with type `?`: walking up from `dataFetcher` does not reach `newTypeWiring("Query")` when the builder is held in a variable |
| REST endpoint methods | 102 | 37 controller classes in DESIGN §1.4 |
| Servlet filters | 7 | Through the `Filter` binding, so `OncePerRequestFilter` subclasses count |
| Error handlers | 8 | `@ControllerAdvice` and `@RestControllerAdvice` |
| Migrations | 10 of 11 | Flyway file name pattern |
| `main` methods | 19 | |
| Lifecycle callbacks | 4 of 8 | |
| `@Scheduled` | 0 | Not found. Needs checking at IDX-2 |

**Coordinator verdict:** registration detection works on bindings, but the IDX-2 acceptance (95% of root schema fields matched) is not shown. The 574 total equalling DESIGN's 297 + 277 is a coincidence, not a match. IDX-2 must track `TypeRuntimeWiring.Builder` values through local variables and builder chains to name the parent type, then match per field against the schema. Sizing: M, as planned, with this as its main risk.
