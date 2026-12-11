# analyse

Changes, impact, signals, risk and plan.

- **Public API:** `dev.joao.skeptic.analyse`. Everything under `dev.joao.skeptic.analyse.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :analyse:check`

## Changes (`analyse.changes`, DESIGN §6.3)

`ChangeAnalyser.analyse(scope, diff, facts, git)` gives the PR's `ChangeSet`. It reads the index as one snapshot and has no side effects. The sides are the diff's merge-base and head, and the scope's head must be the diff's head.

### What a change set holds

- `files`: every file of the diff, sorted by path, each a `ChangedFile` with:
  - its status and base path
  - its `Layer`
  - whether it holds Java symbols
  - whether its symbols are known (`symbolsKnown`): false when a side is not indexed, or when a side's index skipped files (`skippedUnits`) and lists no symbol in this Java file, so it may be one it skipped. Such a file's symbols are left out rather than read as removed or added
  - the project `CLAUDE.md` files that apply to it: the root one and the one in every directory above it, as they exist at the merge-base, root first
  - the `/code-review` skill references its path names
- `symbols`: the named symbols the hunks touch, each a `ChangedSymbol` with:
  - its base and head ids and locations, either absent for an added or removed symbol
  - its kinds and the hunks that touch it
  - the layer of its file
  - sorted by file, then first line, then id
- `baseIndex` and `headIndex`: whether each side is indexed, and if not, why (`NOT_INDEXED`, `INDEXING`, `FAILED`). When either side is not `READY`, `symbols` is empty and `symbolsAvailable()` is false. The files and their layers are still listed. An empty symbol list without that flag never means "no symbol changed".
- `baseSkippedUnits` and `headSkippedUnits`: the files each ready side's index could not extract. `symbolsComplete()` is true only when both sides are ready and every file's symbols are known.

### Mapping hunks to symbols

- Each removed line maps to the innermost declaration around it at the merge-base, and each added line to the one at the head: the shortest, then the deepest. Every declaration tied for innermost is touched, such as enum constants or record components on one line. A declaration around them that opens on the line is touched too, so a record made `public` on the line of its components shows.
- A lambda or anonymous class rolls up to the nearest named member outside it, as the graph diff does. Lambdas and anonymous classes are never listed.
- A line outside every method belongs to the type or field around it. A line of code outside every declaration (package, imports) touches the file's top-level types at that side, and a type touched so with nothing else changed is `BODY`, since what its names mean may have changed. A blank or comment line there touches nothing, judged over the whole file, so a line inside a block comment (a licence header) is a comment line. When the file is over 4 MiB, by the line's own text.
- A renamed file's top-level types count as touched at both sides, and a copied file's at the head, so a move with no changed line still shows.

### Pairing and kinds

Touched symbols are paired in this order:

1. **Same id at both sides.** The kinds are what differs:
   - `MOVED`: another file.
   - `VISIBILITY`: the modifiers.
   - `ANNOTATIONS`: the annotations, ignoring their order. The index's names are compared by simple name, since one side may have resolved `org.junit.jupiter.api.Test` where the other wrote `Test`, and qualified names must agree where both sides qualify. The annotations' normalised text is compared too, so a changed argument counts.
   - `SIGNATURE`: the declared shape from the index's signature (return type, field type, parameter types, type kind and type parameters, ignoring modifiers and parameter names), or the source between the parameters and the body (throws), or between a type's name and its body (extends, implements, record components).
   - `BODY`: the normalised body, which is the code from the opening brace, a field's initialiser, or an enum constant's arguments and class body. When a declaration shares its lines with a sibling (`int a = 1, b = 2;`, `ON(1), OFF(2);`), its body ends at the next top-level comma.
   - When none of these differ, a change to comments or Javadoc counts as `BODY`, unless the declaration shares its lines with a sibling, and so does a declaration whose source can't be read (over 4 MiB). A change of formatting alone drops the symbol.
2. **`SIGNATURE`:** a removed and an added member of the same type and name, touched by the same hunk. A changed parameter list changes the id (DESIGN §9.3), so a parameter type change is one change with both ids.
3. **`RENAMED`:** a removed and an added method of the same type and parameters, with another name and an equal normalised body.
4. **`MOVED`, types:** a removed and an added type of the same kind and simple name elsewhere, in the file git paired as a rename, or with an equal own body, or with the same member names.
5. **`MOVED`, members:**
   - Of a type paired in 4: the member of the same id under the type's new name, whatever its body, so an abstract method, a field without an initialiser or a constructor moves with its type.
   - Otherwise: a removed and an added member with the same name and parameters under another type, with an equal normalised body. A constructor moves only with its type.
6. What is left is `ADDED` or `REMOVED`.

An equal body counts only when it says something: an empty body, `{}` or `;` (abstract methods, fields without an initialiser, empty constructors) pairs nothing.

Passes 2 to 5 also add whatever else differs, such as `BODY`, `VISIBILITY` and `ANNOTATIONS`. Each takes base symbols in id order and prefers a head symbol that shares a hunk, then one with an equal body, then the nearest declaration, then the smallest id.

Hunks are kept by their position in the diff, so mapping one hunk takes time in proportion to its lines. Each pass tries only the head symbols that agree with the base symbol on what the pass needs equal (kind, type, name or parameters, body), and a file's nested members are found once, so the analysis takes time near linear in the symbols of a change.

A declaration sharing its line with siblings is found in that line's text where it is declared: not qualified, and followed by an initialiser, arguments, a body or the next item, so `B` in `A(Other.B), B(1);` is the second.

Normalised means comments dropped and whitespace squeezed outside string literals, except between two word characters and between two `+` or two `-`. A type's text leaves out its named members, so adding a method changes the method and not the class.

### Layer rules

`LayerRules` reads `src/main/resources/analyse/changes/layers.json`:

- **`layers`:** ordered rules, each with a name, a weight for the risk formula (DESIGN §6.6) and its path globs. `testOnly` and `docsOnly` mark the layers the risk formula discounts. The first rule with a matching glob wins, so the order is part of the rules:
  1. `generated`
  2. `tests` (test-only). Test directories always, and names such as `*Test.java` (`testNamePaths`) unless the index lists the file's symbols and none is a test method, so `ABTest.java` holding no test is not a test
  3. `docs` (docs-only), except code files under a `docs` directory
  4. `build` (`BUILD`, `*.bzl`, `maven_install.json`, `package.json`)
  5. `migrations`, except frontend code (`firewatch/`, `.ts`, `.js`), whose `migrations` directories are not database migrations
  6. `frontend` (`firewatch/`)
  7. `graphql`
  8. `rest`
  9. `dao` (with SQL)
  10. `services`
  11. `model`
  12. `config`
- **`except`:** paths a rule never matches. **`testNamePaths`:** on a test-only layer, the names above.
- **`fallback`:** the layer of a path no rule matches (`other`).
- **`references`:** skill references with their path globs. Every matching rule applies.

**Globs:**

- A glob without `/` matches the file name in any directory, such as `*Test.java` or `BUILD`.
- One with `/` matches the whole path.
- `**/` matches zero or more directories, `*` and `?` stay within one segment, and `[0-9]` is a character class.

**To change the rules,** edit `layers.json`, keeping the most specific rules first, then add a case to `LayerRulesTest` for the paths the change is meant for. `ChangeAnalyser(LayerRules)` takes other rules, built with `LayerRules.parse`.

## Impact (`analyse.impact`, DESIGN §6.4)

`ImpactAnalyser.analyse(changes, facts, intel, overlay)` gives an `ImpactReport` with one `SymbolImpact` per changed symbol, in the change set's order. It reads the index in one snapshot and has no side effects.

- **Side searched:** the head, or the merge-base for a removed symbol, so a removed method's former callers and paths are listed.
- **Callers:** breadth first up to depth 8 (`ImpactAnalyser.DEPTH`) or the first entry point, each once at its smallest depth, with `via` on a dispatch caller. `directCallers()` counts the distinct methods calling it directly.
- **Entry points:** one shortest path per entry point reached. Test entry points are kept apart as **tests**.
- **Callees:** direct, in source order.
- **Graph diff:** edges added and removed from or to the symbol, under its base and head ids.
- **Overlay notes:** `OverlayQuery.forSymbol`, viewed at the side searched, when an overlay is given.
- **Cross-cutting:** a `CrossCuttingReach` when the symbol is cross-cutting itself or runs under a cross-cutting symbol (GRF-2), with the calls from the marker's symbol down to it. `summary()` says it in words: "affects every GraphQL field it wraps (571)".
- **Coverage:** every answer is an `Answer` with a `Coverage`, and only `COMPLETE` lets an empty list mean none. `TRUNCATED` is a search cut at a limit, `INDEX_NOT_READY` a side not indexed, `NOT_RECORDED` an index that records no test entry points (tests unknown), `NOT_SEARCHED` a symbol past `maxSymbols` (500). `knownUntested()` is true only when a complete search found no test.
- When the change set has no symbols because a side was not indexed, `symbolsAvailable` is false, `impacts` is empty and `notes` says why.

## Plan (`analyse.plan`, DESIGN §6.6)

`PlanBuilder.build(PlanInput)` gives a `PlanReport`: the `core.plan.Plan` that WF-5 stores and serves, and each unit's members and risk terms (`PlannedUnit`). It reads no index, since the impact holds every graph answer.

### Units

- One per changed member (`MEMBER`). A changed method or constructor joins another's unit when that changed member of the same type is its only direct caller (a helper) or the only method it calls (a delegating overload). Joins chain, a cycle ends at the smallest id, and a join needs a complete callers or callees answer.
- A type added or removed whole is one unit with its members and nested types (`ADDED_TYPE`, `REMOVED_TYPE`).
- The changed files that hold no changed symbol are one unit per layer (`FILES`): non-Java files, and Java files whose symbols are unknown (the bundle's `notes` says so) or unchanged.
- Units are numbered `U1`, `U2` in risk order. `symbols` holds each symbol's head id, or its base id when removed, the main symbol first.
- **Signals:** each goes to the unit holding its symbol (head or base id), else the unit whose symbol's head declaration holds its line (the innermost), else the first unit holding its file. The rest are the plan's PR-wide `signals`.

### Risk

```
risk = layer weight + ln(1 + callers) + entry points reached + sum(signal weights)
     + (no test reaches it ? noTest : 0) - (test-only or docs-only ? testOrDocsOnly : 0)
```

- **Layer weight:** the unit's layer from `analyse/changes/layers.json`.
- **Callers:** the distinct direct callers of the unit's symbols from outside the unit.
- **Entry points reached:** the distinct entry points but tests, plus the `wraps` of each cross-cutting symbol the unit's symbols are or run under, so a change to a wrapper of 571 fields comes first.
- **Signals:** the sum of the unit's signal weights (`SignalWeights`).
- **No test:** `noTest` when the unit has changed methods or constructors at the head and complete searches found no test reaching any of them. Never for a search that could not tell, a removed member, fields alone, or a test-only or docs-only unit.
- **Test-only or docs-only:** `testOrDocsOnly`, taken away for a unit in such a layer.
- The two weights are in `src/main/resources/analyse/plan/risk.json` (1.5 and 2.0), read by `RiskWeights.defaults()`. `PlanBuilder(RiskWeights)` takes others.
- Risk is rounded to four decimals. Units are ordered by risk, highest first, then by first path, then by first symbol id, so the order is deterministic. `RiskBreakdown` holds each term.

### Bundles

Each unit's `bundleJson` is the `unit` MCP output (`contracts/mcp-tools.json`, `UnitBundle` in `openapi.yaml`): `hunks` (lines prefixed `+`, `-` or a space), `enclosing` (each declaration headed by `// path:start-end`), `callers`, `callees`, `entryPoints`, `crossCutting`, `graphDiff`, `tests`, `signals`, `overlay`, `standards` (project `CLAUDE.md` files and skill references), the risk terms, `symbols`, `changeKinds` per symbol id for the Flow tab, `coverage` per answer and `notes`.

A bundle is at most 64 KiB (`Bundles.MAX_BYTES`). It is rendered under generous limits, then under tighter ones (`Bundles.STEPS`: shorter enclosing code, fewer callers, fewer hunk lines, then no enclosing code) until it fits, and at worst as the id alone. What was left out is listed under `cut`.

### Stories (Explain mode)

`Plan.stories` (`docs/design/explain-mode.md` §5, §7), built from the impact and the ordered units with no further queries:

- **`ENTRY_POINT`:** one per entry point (tests left out) that reaches changed code at the head, titled by its display name. Its `tree` merges the shortest paths from the entry point to every changed symbol it reaches.
- **`CROSS_CUTTING`:** one per cross-cutting symbol that is changed or runs changed code, titled like "CommonFetchers#sync affects every GraphQL field it wraps (571)". Its root is one node with `wraps`, never expanded into the entry points.
- **`NOT_ON_PATH`:** one per layer, "Not on any path: services", for changed code no traced story holds: symbols no entry point reaches, removed symbols (the trees are the head's), and the `FILES` units of layers without a call graph, which make it `traced: false`. Each symbol or file unit is a root of its own.
- **Tree:** flat in preorder, each `StoryNode` naming its parent. Children are ordered by the highest risk in their branch, then by symbol id. A run of more than two unchanged calls is one `FOLDED` node ("3 calls") holding their ids, with the weakest edge of the run. Each edge has its provenance: `RESOLVED` (dispatch included, with `via`), `BY_NAME`, or `OVERLAY` (only an overlay flow says so).
- **`steps`** are the changed symbols in tree order, **`units`** their units, **`risk`** the highest of those units', and **`notes`** what limits the story, such as an entry point search cut at a limit.
- **Order:** traced stories by risk, then title, then root symbol, then the `NOT_ON_PATH` stories by risk, then layer. Numbered `S1`, `S2`.
- **Sources:** `INDEX` until overlay flows exist. `PlanInput.overlayFlows` takes curated flows (`OverlayFlow`: name, entry point, symbol path, stale) once OVL-3 and OVL-4 give them. A flow holding changed code is merged into its entry point's story first, its edges `OVERLAY` where the index does not confirm them, its nodes marked `overlay`, overlay branches first, the story `OVERLAY` or `BOTH`, and a stale flow noted.

### Pending decisions and facts

- `pendingDecisions`: the user's open findings from `FindingQuery.pendingDecisions`, by file id, as `7-W1 WARNING: "title"` with the title quoted. `verdicts` is empty until Phase 5, and there are no Bazel results.
- `PlanFacts.providers(report, facts, compileErrors)` gives the tier 3 and 4 fact providers (DESIGN §6.7) for `FactsBuilder`, after tier 1: `NEW_COMPILE_ERROR` (errors at the head not at the merge-base, matched by file, through renames, and message, read from `CodeFacts.compileErrors()` or the given source, at most 5,000 a side), `CHANGED_SYMBOL` (with direct callers counts), `TEST_REACH`, `UNTESTED_SYMBOL`, `CHANGE_KIND`, `ENTRY_POINT_REACHED` (with the cross-cutting markers), `GRAPH_DIFF` and `RISK`. Each is measured from the index at the head, and a side that could not answer gives a fact saying so (`available: false`), never an empty one.

### Tests

- `PrFixture` (test, `analyse.impact`) builds a PR in `InMemoryGit` with changed symbols located by a marker, the index state in `InMemoryCodeFacts` and canned answers in `StubCodeIntel`.
- `SavePerOrgPr` is the golden fixture: sixteen changed symbols across five layers plus a migration, a frontend file, a config file and a doc, with two mutations sharing a changed service, a REST import through three unchanged calls, a changed GraphQL wrapper, a dispatch call and a by-name call. Its goldens are in `src/test/resources/plan`: the plan, the risk order with every term, the stories as indented trees, the facts and the facts summary. Regenerate them with `UPDATE_GOLDENS=true` and read the diff.
- Bundles and stories are validated against `contracts/mcp-tools.json` by `MiniSchema`, the part of JSON Schema the contracts use.
