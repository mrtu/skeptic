# graph

`CodeIntel`: definition, hover, callers, callees, overrides, paths and graph diff (DESIGN §9.4).

- **Public API:** `dev.joao.skeptic.graph`. Everything under `dev.joao.skeptic.graph.internal` is private to this module.
  - `GraphCodeIntel` - the `CodeIntel` implementation, computed from `CodeFacts` on each call, each query inside one `CodeFacts.snapshot` (F15-1). Its only state is two caches checked against the commits' status (which names the index run) on every use: the entry points of the 16 most recent `READY` commits, and the last whole-commit diff of the 8 most recent (base, head) pairs (F15-3).
  - `GraphExport` - the graph export and the id map of one commit under one path (GRF-3), with `ExportScope`, `GraphDocument` and `IdsDocument`. See Graph export below.
  - `GraphLimits` - maximum depth, results per query, symbols visited by a path search, edges read by a graph diff, and the time of one search or diff. `GraphLimits.DEFAULT` is 16, 1,000, 100,000, 2,000,000 and 20 s (`DEFAULT_MAX_TIME`, within the MCP call timeout of 30 s).
- **May depend on:** core. Jackson for the export's JSON, the JSON Schema validator in tests.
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

## Graph export (GRF-3)

The overlay builder reads Skeptic's call graph and symbol ids instead of GitNexus (overlay format §4, option B): Skeptic's index is the source of truth for Java edges at every commit, the overlay for meaning. `GraphExport` builds two documents from the facts of one `READY` commit under one scope, writes them as JSON and reads them back.

- **Served by** `GET /api/code/{sha}/graph?scope=` and `GET /api/code/{sha}/ids?scope=` (app, `api.code.GraphExportController`), and written by `bin/skeptic export-graph <sha> <scope> <out> [--ids]`, which indexes the commit first with an INDEX job when its index is not ready. The commit must be one a synced PR pinned or one with an index run, as an INDEX job's head. An index that is not `READY` is a 409 `INDEX_NOT_READY` naming its state, never an empty export.
- **Scope** (`ExportScope`): a repository-relative path prefix by whole segments, a directory or a file. `""` or `.` is the whole repository. `src/a` covers `src/a/X.java`, never `src/ab/X.java`. A leading `./` and a trailing `/` are dropped, an absolute path, `..` or an empty segment is refused.
- **Schemas.** The builder defines version 1 on its branch `skeptic-format-v1` as `schemas/skeptic-graph.v1.json` and `schemas/skeptic-ids.v1.json`. They are copied unchanged into `src/test/resources/`, and `GraphExportTest` validates every export against them. `contracts/openapi.yaml` has the same shapes as `GraphExport` and `IdMap`.
- **Version.** Both documents carry `format` and `version: 1`. A new optional key keeps version 1, a change old readers cannot ignore bumps it.

### `skeptic-graph` version 1

```json
{"format": "skeptic-graph", "version": 1, "commit": "<40 hex>", "scope": "src/main/java/a",
 "generatedAt": "2026-12-11T10:00:00Z", "generatedBy": "Skeptic 0.4.0",
 "symbols": [{"id": "a.Service#go()", "kind": "METHOD", "name": "go", "file": "src/main/java/a/Service.java",
              "lines": [2, 4], "enclosing": "a.Service", "overrides": ["a.Port#go()"], "parameterCount": 0,
              "modifiers": ["public"]}],
 "edges": [{"from": "a.Api#handle()", "to": "a.Port#go()", "kind": "CALL", "resolution": "resolved", "line": 5},
           {"from": "a.Api#handle()", "to": "a.Service#go()", "kind": "CALL", "resolution": "dispatch", "line": 5,
            "via": "a.Port#go()"}],
 "entryPoints": [{"symbol": "a.Api#handle()", "kind": "REST", "display": "GET /api/a",
                  "detail": {"verb": "GET", "path": "/api/a"}}]}
```

Keys are written in this order. Optional keys are left out when absent, empty or false.

| Key | How it is produced |
|---|---|
| `symbols` | Every declaration in a file under the scope (`CodeFacts.symbols`, filtered by path), lambdas and anonymous classes included, by file, start line and id |
| `id`, `kind`, `file`, `lines` | The index's symbol id (DESIGN §9.3, constructors `Type#Type(...)`), `SymbolKind`, path and whole declaration range |
| `name` | `SymbolFact.name`: the simple name, `<init>` for a constructor, absent for an anonymous class |
| `enclosing` | `SymbolFact.enclosing`: the type of a member, the member around a lambda, an anonymous or a local class |
| `overrides` | Methods only: `CodeFacts.overrides`, the methods it directly overrides, library methods included (`java.lang.Object#toString()`), sorted |
| `parameterCount` | Methods and constructors only: the number of erasures in the id |
| `modifiers` | `SymbolFact.modifiers`, sorted |
| `extends`, `implements`, `returnType` | **Never written.** The index stores neither supertypes nor erased return types (only a source-text signature), so they can't be produced faithfully. The builder's `call-graph.json` leaves `superclass` and `interfaces` out then, as it says. Needs an index change (IDX) to store them |
| `edges` | Every reference of every kind made from a file under the scope (`CodeFacts.referencesIn`), in file and source order. Targets may lie outside the scope |
| `resolution` | `resolved` for a bound reference, `name` for a name match (`to` is then `?#name(argCount)` for an unresolved call) |
| dispatch edges | After a `CALL` or `METHOD_REF` to an indexed method, one edge per indexed override of it, transitively (`CallGraph.descendants`), with the same kind and line, `resolution: dispatch` (`name` when the call itself was a name match) and `via` the method called. A `SUPER_CALL` and a call to a library method are not expanded, as in caller searches (GRF-1) |
| wrapper edges | An edge to a fetcher IDX-2 recorded as registered through a wrapper (`detail.wrapper`) carries `via` the wrapper and `crossCutting`, when its source also references the wrapper in that file, at or after the registration's line (`detail.at`) and at or before the edge's |
| `crossCutting` | The edge starts in, ends in or passes through a cross-cutting symbol of GRF-2 (`CrossCuttingSymbols`: wrappers, filters, error handlers and the lambdas and anonymous class methods inside them), or is a wrapper edge |
| `entryPoints` | The index's entry points (IDX-2) whose symbol is exported, by symbol, kind and display, with `crossCutting` when set and `detail` sorted by key |
| `skipped` | Symbols, edges and entry points left out because an id they need is not in the format's id form (the builder's pattern, `ExportIds.ID`). Absent on a normal index |

### `skeptic-ids` version 1

```json
{"format": "skeptic-ids", "version": 1, "commit": "<40 hex>", "scope": "", "generatedAt": "2026-12-11T10:00:00Z",
 "entries": [{"name": "Api.find", "file": "src/main/java/a/Api.java", "kind": "METHOD",
              "ids": ["a.Api#find(int)", "a.Api#find(java.lang.String)"]}]}
```

- One row per name, file and kind, by file, name and kind. `ids` lists every candidate, sorted: overloads are never collapsed, so the builder writes `id` only when there is exactly one.
- `name` is the overlay's form (`ExportIds.overlayName`): the simple type names joined by dots, then the member, no package, no namespace and no parameters. `Outer.Inner.member`, `Foo.Foo` for a constructor, `Foo.FIELD`.
- Lambdas, anonymous and local types and their members, and initialisers (`<clinit>`) are not listed, since no overlay entry can name them.

### Cost

One stream of the commit's symbols, one `referencesIn` per file under the scope, one `overrides` per method, one `symbol` and the `overriddenBy` walk per distinct call target (memoised), the entry points, and the cross-cutting symbols as GRF-2 reads them. Nothing scans the commit's references. `LargeGraphPerformanceTest` exports its 10,000-method, 50,000-call-edge commit whole, writes it as JSON, reads it back and builds the id map, under a generous bound, and prints the times.

## Layout

- `internal/query` - `CallGraph` (edges of one commit) and `CallerSearch` (the breadth-first search).
- `internal/paths` - `EntryPaths` and `CrossCuttingSymbols`.
- `internal/diff` - `EdgeDiff`.
- `internal/export` - `GraphExporter` (building both documents), `ExportIds` (the id form, overlay names, parameter counts) and `ExportJson` (writing and reading).
- Performance: `LargeGraphPerformanceTest` runs a path search, a hot callers search and a whole-commit diff on a synthetic graph of 10,000 methods and 50,000 call edges over `LargeGraphFacts` (indexed like SQLite), with bounded reads and generous time limits, and prints the times.
- The contract suite runs from `src/test/java/dev/joao/skeptic/graph/GraphCodeIntelContractTest.java`.
