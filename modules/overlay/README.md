# overlay

Overlay reader, join, staleness, validators, proposals and apply (DESIGN §9.6, §10).

- **Public API:** `dev.joao.skeptic.overlay` and its sub-packages. Everything under `dev.joao.skeptic.overlay.internal` is private to this module.
- **May depend on:** core, store.
- **Test:** `CI=true ./gradlew :overlay:check`

## Reader (`read`, OVL-1)

| Type | What it is |
|---|---|
| `OverlayReader` | The `OverlayQuery` (core) and `OverlaySurfaces`. Built from the checkout path, `GitObjects` (Skeptic's main clone), `CodeFacts` (the index), a `Clock` and optional `OverlayLimits` |
| `OverlaySurfaces`, `OverlaySurface` | `route` (verb, path) and `gql-field` (type, field) surfaces with file and line, for IDX-2's `SurfaceCheck` |
| `SymbolOverlay` | One entry joined to a symbol: contract, logic, flags, open findings, `stale`, `reviewedAt`, `JoinKind` and `ambiguous`. What the `overlay` MCP tool and the Symbol panel need beyond `OverlayNote` |
| `ModuleOverlay` | One module: scope paths, `sourceHash`, `reviewedAt`, dependencies, flags, open findings, surfaces |
| `OverlayFlag`, `OverlayFinding`, `OverlayEvidence` | Parts of the views |
| `OverlayStatus` | What is loaded, the overlay commit, `sourceHash` disagreements, and every file error |
| `OverlayLimits` | The bounds below |

`OverlayReader` beyond `OverlayQuery`: `symbol(SymbolId, viewed)`, `module(name, viewed)`, `modules()`, `surfaces()`, `status()`.

### What `OverlayQuery` answers

- `overlayCommit()`: every module's `meta.json` `sourceHash`, resolved through `GitObjects` (the checkout is shallow) as `<hash>^{commit}`, so a tree or blob id never passes, each distinct hash once per load. The most common commit wins, the first listed on a tie. Modules that disagree or don't resolve are in `status().sourceHashIssues()`. An unresolved hash is retried at the next check, in case the main clone has fetched it since.
- `moduleOf(path)`: the module whose scope path is the longest prefix (DESIGN §10).
- `forSymbol(symbol, viewed)`: `contract`, `logic`, `flag` and `finding` (open ones on the same symbol) notes of every entry joined to the symbol. A finding that names parameters shows only on that overload, even through an entry without parameters. Open findings are kept by the name of their symbol at load, so a query looks only at the findings of the entry's name, never at the module's every finding per entry.
- `OverlayNote.byName`: true on a `forSymbol` note whose entry was joined by type and member name only (`JoinKind.NAME`, below): a guess that may be about another declaration of that name, which a client shows as one. False for a join the index confirmed and for every `forModule` note. `OverlayQueryContract` checks both, at an indexed and an unindexed commit.
- `forModule(module, viewed)`: the module's `flag`, open `finding` and surface notes (`route`, `gql-type`, `gql-field`). Contract and logic stay per symbol.

Note text: a flag is `<note> (evidence: <file:line>)`, a finding `<id> [<status>] <summary>`, a route `<VERB> <path>`, a GraphQL field `<Type>.<field>`.

### Join

Overlay symbols are `fqn#member`, often without parameters. Entries are found by type and member name (nested types match with `$` or `.`), then:

- **Viewed commit indexed and the symbol in the index:** the entry's `file` must be the symbol's file, or, when the entry names none, the file must lie in the entry's module scope. Parameters must match when the entry gives them, on simple type names. An entry without parameters goes to every overload and is marked `ambiguous` when there is more than one. `JoinKind.INDEX`.
- **Otherwise** (not indexed, still indexing, index busy, symbol unknown to the index): type, member name and any parameters only. `JoinKind.NAME`, which the UI shows as a guess.
- **No entry's file matches the indexed symbol's:** the code may have moved, so entries are joined by name as above, but only those whose file holds no code at the viewed commit (gone, or never named). An entry whose file still declares code is about that code, and is not shown on a same-named symbol elsewhere. Such a note is marked `byName`, as `SymbolOverlay.join()` is `NAME`.
- Lambdas (`m(..)$lambda1`) get no entries.

### Staleness

An entry is stale at a viewed commit when its file's blob differs between its module's own commit (that module's resolved `sourceHash`, not the most common one) and the viewed commit, or the file is gone there. Also stale, because it can't be checked: the module's `sourceHash` is missing, malformed or unresolved, no file known, a file over `maxCompareBytes`, or a git failure. Flags are stale by their evidence file, findings by any evidence file, surfaces by their file. Answers are cached per (overlay commit, viewed commit, file).

### Reload

Files load on the first query. Afterwards, at most once per `reloadInterval` (3 seconds) on the injected clock, every file the state depends on is stamped (modification time and size, never read). Any change reloads. Unchanged files keep their parse. A clock set back before the last check restarts the interval from then.

Only the first load makes a query wait. A reload runs in the one query that found it due, and every other query answers from the last state meanwhile: no lock a query takes is held while files are read, parsed or resolved.

- A module file that fails to read or parse is skipped with an error, or keeps its last good parse when it had one.
- A `global-index.yaml` that fails keeps the whole last good state, with the error in `status()`. Its stamp from before the read is kept, so a file completed while it was read still loads at the next check.
- Problems in `global-index.yaml` are counted per kind (modules without a name, without a usable scope path, listed twice, past the limit), one error each with the first few names.

### Limits (untrusted input, DESIGN §14)

| Bound | Default |
|---|---|
| File size, checked before and while reading | 16 MiB |
| Entries per file, each kind counted over the whole file (symbols, flags, findings, evidence, surfaces, dependencies) | 50,000 |
| Modules | 500 |
| Bytes of all module files in one load, in `global-index.yaml` order | 64 MiB |
| Entries of all module files in one load | 250,000 |
| Note text (contract, logic, flag, finding summary) | 2,000 characters, cut with `…` |
| Identifiers, statuses, paths | 1,024 characters, one line |

- Past the per-file bound, items are counted rather than parsed, and the file gets one error per kind cut (such as `12 flags past the limit of 50000 are ignored`), so a cut is never silent.
- Text loses control and format characters (escape sequences, bidi overrides, zero-width characters, line and paragraph separators) except newline and tab. Cleaning stops once the text is sure to be cut, so a huge string costs no more than the limit.
- Evidence (`file:line`) is looked for only in text already cut, with a linear scan, never a backtracking expression.
- A second module naming a directory another module has is ignored, and a file whose real path another module already read (through a link) is skipped, so one file is parsed once per load.
- Symbols asked for over 1,024 characters have no notes, and a type name is checked one character at a time.
- YAML aliases fail `global-index.yaml` ("aliases are not supported"): they are never expanded, and would otherwise read as the anchor's name. The YAML parser also caps the file at about 3 MiB, below the 16 MiB file bound.
- Surfaces of a kind other than `route`, `gql-type` and `gql-field` are dropped and counted.
- Paths are resolved through links and refused when the real file is outside the checkout's real root, not a regular file, or too big. The real file is then opened without following links. Scope paths and module directories that are absolute or contain `..` are ignored.
- Malformed JSON or YAML is an error for that file, never an exception to the caller.

## Layout expected

```
<checkout>/global-index.yaml          modules: a list of {name, scopePath | scopePaths, dir?}, or a map name -> scope
<checkout>/<dir>/.ai/index.json       {symbols: [{symbol, file?, contract?, logic?, flags?: [{note, evidence}]}]}
<checkout>/<dir>/.ai/meta.json        {sourceHash, reviewedAt?}
<checkout>/<dir>/.ai/deps.json        {dependencies: [name | {module}]}
<checkout>/<dir>/.ai/findings.json    {findings: [{id, status, summary, kind?, severity?, symbol?, evidence: [{file, line} | "file:line"]}]}
<checkout>/<dir>/.ai/surfaces.json    {surfaces: [{kind: route | gql-type | gql-field, file, line, ...}]}
```

`dir` defaults to the first scope path. A file missing from `.ai/` is looked for in `<dir>/`. Unknown keys are ignored and a few other spellings are accepted (`id` or `fqn` for `symbol`, `path` for `file`, `title` for `summary`, the `routes` and `gqlFields` lists). `fixtures/overlay` is a synthetic example over `fixtures/minispring`.

## How to test

- `CI=true ./gradlew :overlay:check`.
- `OverlayQueryContract` (core test fixtures) runs against `InMemoryOverlay` and against the reader over a temporary copy of `fixtures/overlay` (`OverlayReaderContractTest`, `InMemoryOverlayContractTest`).
- `OverlayReaderTest` covers loading, `moduleOf`, the join with and without an index, overloads, staleness with `InMemoryGit`, reload on `MutableClock`, malformed and oversized files, cut notes and links out of the checkout. Tests change only their temporary copy.
- Nothing needs the network, git, an index or the real overlay.
