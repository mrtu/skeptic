# graph

`CodeIntel`: definition, hover, callers, callees, overrides, paths and graph diff (DESIGN §9.4).

- **Public API:** `dev.joao.skeptic.graph`. Everything under `dev.joao.skeptic.graph.internal` is private to this module.
  - `GraphCodeIntel` - the `CodeIntel` implementation, computed from `CodeFacts` on each call, each query inside one `CodeFacts.snapshot` (F15-1). Its only state is two caches checked against the commits' status (which names the index run) on every use: the entry points of the 16 most recent `READY` commits, and the last whole-commit diff of the 8 most recent (base, head) pairs (F15-3).
  - `GraphLimits` - maximum depth, results per query, symbols visited by a path search and edges read by a graph diff. `GraphLimits.DEFAULT` is 16, 1,000, 100,000 and 2,000,000.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :graph:check`. Everything runs over `InMemoryCodeFacts`.

## Semantics

- **Definition and hover** follow the reference under the cursor, else the innermost declaration around it, by line and column. A reference to a symbol outside the index (JDK, library, unresolved) has no definition. It never falls back to the enclosing declaration.
- **References** are `CodeFacts.referencesTo`, every kind, by path then line. `searchReferences`, `searchCallees` and `searchOverrides` return the list with `truncated`, set only when more than `maxResults` exist (F15-2). A list of exactly `maxResults` is complete.
- **Callers** are breadth first over `CALL`, `SUPER_CALL`, `CONSTRUCTOR_CALL` and `METHOD_REF` references.
  - Dispatch: a call to `T.m` is a possible call to every indexed override below `T`, transitively, with `via = T.m` and confidence `DISPATCH`, or `NAME` when the call itself was a name match. Methods outside the index stop the walk, so JDK and library interfaces are not expanded.
  - A `SUPER_CALL` (`super.m()`, `super::m`) is bound statically, so it is a caller of the method it names and never of that method's overrides.
  - Containment: the method holding a lambda, or creating an anonymous class, is a caller of the lambda or of the class's methods at the same depth (`CONTAINS_LAMBDA`, `CONTAINS_CLASS`). The tree stays linked: `RUN ─contains─► $lambda1 ─► helper`.
  - Each caller appears once, at its smallest depth. Of its sites at that depth the most certain wins, then the first by path and line. Within a depth, sites are ordered by path, line and caller.
  - Entry points are listed but not searched further. Cycles end because each symbol is searched once.
- **Callees** are the symbol's own call, method reference and containment references in source order, without dispatch expansion. An anonymous class it creates is listed as the class's methods (`CONTAINS_CLASS`), so the tree goes on through them. Unresolved targets are listed with their confidence.
- **Overrides** are transitive in both directions, nearest first, indexed methods only.
- **Paths to entry points** read one shortest path per entry point off the caller search, from the entry point down. Containment steps are left out. A symbol that is itself an entry point has a path with no steps.
- **Graph diff** compares `(from, to, kind)` edges of call and containment kinds. Moving a call is not a change. A whole-commit diff asks `CodeFacts.references(commit, kinds)` for those kinds only, filtered in SQL by the index.
  - An edge from a lambda or from inside an anonymous class counts as from the nearest named member around it, so inserting a lambda or an anonymous class does not renumber unchanged edges. Its own containment edge is the change.
  - With a symbol, only its own edges (its lambdas' and anonymous classes' included) and the edges into it are read, through `referencesFrom` and `referencesTo`.
  - If either commit is not `READY`, the diff is empty and `notReady` names the commit.
- **Limits bound the work, not only the output.** A caller search stops as soon as one more caller would not fit, a path search after `maxNodes` symbols, and a whole-commit diff after `maxEdges` distinct edges. `searchCallers`, `searchPaths` and `graphDiff` say when they were cut (`truncated`), and so when a clamped depth left callers unexplored. A diff whose read was cut lists nothing, since a missing edge on one side would read as a change.

## Layout

- `internal/query` - `CallGraph` (edges of one commit) and `CallerSearch` (the breadth-first search).
- `internal/paths` - `EntryPaths`. GRF-2 extends it (expand, cross-cutting).
- `internal/diff` - `EdgeDiff`. GRF-2 extends it.
- The contract suite runs from `src/test/java/dev/joao/skeptic/graph/GraphCodeIntelContractTest.java`.
