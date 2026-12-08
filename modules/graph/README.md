# graph

`CodeIntel`: definition, hover, callers, callees, overrides, paths and graph diff (DESIGN §9.4).

- **Public API:** `dev.joao.skeptic.graph`. Everything under `dev.joao.skeptic.graph.internal` is private to this module.
  - `GraphCodeIntel` - the `CodeIntel` implementation, computed from `CodeFacts` on each call. Stateless.
  - `GraphLimits` - maximum depth, results per query and symbols visited by a path search. `GraphLimits.DEFAULT` is 16, 1,000 and 100,000.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :graph:check`. Everything runs over `InMemoryCodeFacts`.

## Semantics

- **Definition and hover** follow the reference under the cursor, else the innermost declaration around it. A reference to a symbol outside the index (JDK, library, unresolved) has no definition. It never falls back to the enclosing declaration.
- **References** are `CodeFacts.referencesTo`, every kind, by path then line.
- **Callers** are breadth first over `CALL`, `CONSTRUCTOR_CALL` and `METHOD_REF` references.
  - Dispatch: a call to `T.m` is a possible call to every indexed override below `T`, transitively, with `via = T.m` and confidence `DISPATCH`, or `NAME` when the call itself was a name match. Methods outside the index stop the walk, so JDK and library interfaces are not expanded.
  - Containment: the method holding a lambda, or creating an anonymous class, is a caller of the lambda or of the class's methods at the same depth (`CONTAINS_LAMBDA`, `CONTAINS_CLASS`). The tree stays linked: `RUN ─contains─► $lambda1 ─► helper`.
  - Each caller appears once, at its smallest depth. Of its sites at that depth the most certain wins, then the first by path and line. Within a depth, sites are ordered by path, line and caller.
  - Entry points are listed but not searched further. Cycles end because each symbol is searched once.
- **Callees** are the symbol's own call, method reference and containment references in source order, without dispatch expansion. Unresolved targets are listed with their confidence.
- **Overrides** are transitive in both directions, nearest first, indexed methods only.
- **Paths to entry points** read one shortest path per entry point off the caller search, from the entry point down. Containment steps are left out. A symbol that is itself an entry point has a path with no steps.
- **Graph diff** compares `(from, to, kind)` edges of call and containment kinds. Moving a call is not a change. If either commit is not indexed and `READY`, the diff is empty.

## Layout

- `internal/query` - `CallGraph` (edges of one commit) and `CallerSearch` (the breadth-first search).
- `internal/paths` - `EntryPaths`. GRF-2 extends it (expand, cross-cutting).
- `internal/diff` - `EdgeDiff`. GRF-2 extends it.
- The contract suite runs from `src/test/java/dev/joao/skeptic/core/testing/GraphCodeIntelContractTest.java`, in the contract's package so it can correct the step order in `pathThroughLambdaToEntryPoint`.
