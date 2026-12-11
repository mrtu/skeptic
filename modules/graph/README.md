# graph

`CodeIntel`: definition, hover, callers, callees, overrides, paths and graph diff (DESIGN §9.4).

- **Public API:** `dev.joao.skeptic.graph`. Everything under `dev.joao.skeptic.graph.internal` is private to this module.
  - `GraphCodeIntel` - the `CodeIntel` implementation, computed from `CodeFacts` on each call, each query inside one `CodeFacts.snapshot` (F15-1). Its only state is two caches checked against the commits' status (which names the index run) on every use: the entry points of the 16 most recent `READY` commits, and the last whole-commit diff of the 8 most recent (base, head) pairs (F15-3).
  - `GraphLimits` - maximum depth, results per query, symbols visited by a path search, edges read by a graph diff, and the time of one search or diff. `GraphLimits.DEFAULT` is 16, 1,000, 100,000, 2,000,000 and 20 s (`DEFAULT_MAX_TIME`, within the MCP call timeout of 30 s).
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :graph:check`. Everything runs over `InMemoryCodeFacts`.

## Semantics

- **Views over a snapshot.** `reading(facts)` gives the same queries over the facts a `CodeFacts.snapshot` hands its query, sharing the caches, so a caller reads its index gate, its search and its lookups in one snapshot on one connection (F18-1, APP4-4).
- **Definition and hover** follow the reference under the cursor, else the innermost declaration around it, by line and column, only when the cursor is on that declaration's `namePosition` (APP4-5). A position just after a name is on that name, as Monaco's caret is after the last character (the end-of-name rule, N20-4). A local, a parameter or a keyword inside a body has no definition, as in IntelliJ. A reference to a symbol outside the index (JDK, library, unresolved) has no definition. It never falls back to the enclosing declaration. `target` is the id by the same rule, a library symbol's included.
- **Entry points** are the index's. When it recorded no `TEST` entry point, as until IDX-2, methods with a JUnit test annotation (`core.code.TestAnnotations`) are added as `TEST` entry points, named `Test Type#method`, so paths and the UI's tests come out as `tests_for` counts them (APP4-2). `PathResult` names the kinds the index recorded and whether tests came from annotations.
- **References** are `CodeFacts.referencesTo`, every kind, by path then line, read at most `maxResults + 1` in SQL (F18-4). `searchReferences`, `searchCallees` and `searchOverrides` return the list with `truncated`, set only when more than `maxResults` exist (F15-2). A list of exactly `maxResults` is complete.
- **Callers** are breadth first over `CALL`, `SUPER_CALL`, `CONSTRUCTOR_CALL` and `METHOD_REF` references.
  - Dispatch: a call to `T.m` is a possible call to every indexed override below `T`, transitively, with `via = T.m` and confidence `DISPATCH`, or `NAME` when the call itself was a name match. Methods outside the index stop the walk, so JDK and library interfaces are not expanded.
  - A `SUPER_CALL` (`super.m()`, `super::m`) is bound statically, so it is a caller of the method it names and never of that method's overrides.
  - Containment: the method holding a lambda, or creating an anonymous class, is a caller of the lambda or of the class's methods at the same depth (`CONTAINS_LAMBDA`, `CONTAINS_CLASS`). The tree stays linked: `RUN ─contains─► $lambda1 ─► helper`.
  - Each caller appears once, at its smallest depth. Of its sites at that depth the most certain wins, then the first by path and line. Within a depth, sites are ordered by path, line and caller.
  - Entry points are listed but not searched further. Cycles end because each symbol is searched once.
- **Callees** are the symbol's own call, method reference and containment references in source order, without dispatch expansion. An anonymous class it creates is listed as the class's methods (`CONTAINS_CLASS`), so the tree goes on through them. Unresolved targets are listed with their confidence.
- **Overrides** are transitive in both directions, nearest first, indexed methods only.
- **Paths to entry points** read one shortest path per entry point off the caller search, from the entry point down. Containment steps are left out. A symbol that is itself an entry point has a path with no steps. When the list is cut at `maxResults`, the recorded entry points are kept before the tests found by annotation (N20-3), and the `paths_to_entry_points` tool lists entry points that are not tests first, so its output budget never drops a `main` behind tests (F22-7).
- **Cross-cutting symbols** (DESIGN §6.4, §9.5, GRF-2) are computed once per `READY` commit beside its entry points (`internal.paths.CrossCuttingSymbols`), cached with them:
  - a method named by any entry point's `detail.wrapper` (IDX-2's convention, e.g. `CommonFetchers#sync`), which wraps the entry points naming it (`GRAPHQL_WRAPPER`),
  - an entry point marked `crossCutting` (`SERVLET_FILTER`, `ERROR_HANDLER`, any other kind `OTHER`), which applies to every REST and GraphQL entry point: URL patterns and exception types are not modelled, so the note says "every matching request",
  - a lambda inside one of those, or a method of an anonymous class created inside one, transitively, carrying the marker of the method around it (`symbol` is that method).
  - The marker (`core.code.CrossCutting`) has the symbol, its kind, how many entry points it `wraps`, their kinds, a sample of ten by display name and a note. Reading it costs one `referencesFrom` per wrapper, filter, handler and contained lambda, so a commit with none reads nothing more.
  - `searchPaths` from a cross-cutting symbol traces nothing: `paths` is empty and `crossCutting` is set. A path search that climbs into a cross-cutting symbol from below stops there, as at an entry point, instead of going on through the wiring methods that merely register fetchers, and `crossCutting` names the first one reached (by depth, then path and line). Paths to entry points found elsewhere are still listed.
  - `searchCallers` of a cross-cutting symbol lists callers as for any symbol and sets `crossCutting`. Only path searches stop at cross-cutting symbols.
- **Depth and expand.** The default path depth is 8 (`GraphLimits.DEFAULT_PATH_DEPTH`, DESIGN §6.4), as the REST API and the `paths_to_entry_points` tool default to. "Expand" in the UI is a further `searchPaths` or `searchCallers` from a node on a path or at the cap, with its own depth, so it goes on past the first search's cap (`ExpandTest`).
- **Graph diff** compares `(from, to, kind)` edges of call and containment kinds. Moving a call is not a change. A whole-commit diff asks `CodeFacts.references(commit, kinds)` for those kinds only, filtered in SQL by the index.
  - An edge from a lambda or from inside an anonymous class counts as from the nearest named member around it, so inserting a lambda or an anonymous class does not renumber unchanged edges. Its own containment edge is the change.
  - With a symbol, only its own edges (its lambdas' and anonymous classes' included) and the edges into it are read, through `referencesFrom` and `referencesTo`.
  - If either commit is not `READY`, the diff is empty and `notReady` names the commit.
- **Limits bound the work, not only the output.** A caller search stops as soon as one more caller would not fit, a path search after `maxNodes` symbols, and a whole-commit diff after `maxEdges` distinct edges. `searchCallers`, `searchPaths` and `graphDiff` say when they were cut (`truncated`), and so when a clamped depth left callers unexplored. A diff whose read was cut lists nothing, since a missing edge on one side would read as a change. Parallel first calls of one whole-commit diff compute it once (F18-4).
- **Time.** Each search and diff stops at `maxTime` on the monotonic clock (`internal.query.Deadline`), `truncated`, checked per frontier node and container, every 1,024 edges offered and per symbol walked (N20-2). A call waiting for another's whole-commit diff of the same pair waits within its own time on a `ReentrantLock`, gives up on an interrupt, and past its time answers an empty `truncated` diff. A whole diff is kept while both commits keep their index run, one cut at its time for `CUT_DIFF_KEPT` (a minute), so waiters and repeats answer it instead of each reading it again (wave UXa review, F22-5). The wait happens before the snapshot only on the root instance: a caller that reads its own snapshot (the code API, the `call_graph_diff` tool) asks the root first, so it waits without holding a read connection (F22-4).
- **Interrupts.** Caller and path searches and the diff stop with a `CancellationException` when their thread is interrupted, as the MCP runner interrupts a timed-out call, so its read connection is given back (APP4-1).

## Layout

- `internal/query` - `CallGraph` (edges of one commit) and `CallerSearch` (the breadth-first search).
- `internal/paths` - `EntryPaths` and `CrossCuttingSymbols`.
- `internal/diff` - `EdgeDiff`.
- Performance: `LargeGraphPerformanceTest` runs a path search, a hot callers search and a whole-commit diff on a synthetic graph of 10,000 methods and 50,000 call edges over `LargeGraphFacts` (indexed like SQLite), with bounded reads and generous time limits, and prints the times.
- The contract suite runs from `src/test/java/dev/joao/skeptic/graph/GraphCodeIntelContractTest.java`.
