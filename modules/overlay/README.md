# overlay

Overlay reader, join, staleness, validators, proposals and apply (DESIGN §9.6, §10).

- **Public API:** `dev.joao.skeptic.overlay` and its sub-packages. Everything under `dev.joao.skeptic.overlay.internal` is private to this module.
- **May depend on:** core, store.
- **Test:** `CI=true ./gradlew :overlay:check`

## Reader (`read`, OVL-1, OVL-3)

The reader reads the real overlay as it is today, with no change to its format (`docs/design/overlay-format.md` §1 and phase 0 of §5).

| Type | What it is |
|---|---|
| `OverlayReader` | The `OverlayQuery` (core) and `OverlaySurfaces`. Built from the checkout path, `GitObjects` (Skeptic's main clone), `CodeFacts` (the index), a `Clock` and optional `OverlayLimits` |
| `OverlaySurfaces`, `OverlaySurface` | `route` (verb, path) and `gql-field` (type, field) surfaces with file and line, for IDX-2's `SurfaceCheck` |
| `SymbolOverlay` | One entry joined to a symbol: its `name` as written, contract, logic, flags, open findings, `stale`, `reviewedAt`, `JoinKind` and `ambiguous`. What the `overlay` MCP tool and the Symbol panel need beyond `OverlayNote` |
| `ModuleOverlay` | One module: its directory as name, scope path, `status.sourceHash`, `lastReviewedAt` and `lastReviewedBy`, dependencies, flags, open findings, surfaces, questions |
| `OverlayEntry` | One `index.json` entry as listed: `name`, `kind`, resolved file, and whether the join can use it |
| `OverlayQuestion` | A question and the files that answer it, from `meta.json` or a hand-written `global-index.yaml` |
| `OverlayFlag`, `OverlayFinding`, `OverlayEvidence` | Parts of the views. `OverlayFinding.KINDS` is the overlay's eight finding kinds |
| `OverlayStatus` | What is loaded, the overlay commit, modules without a usable commit, and every file error |
| `OverlayLimits` | The bounds below |

`OverlayReader` beyond `OverlayQuery`: `symbol(SymbolId, viewed)`, `module(name, viewed)`, `modules()`, `entries(module)`, `surfaces()`, `status()`.

### Modules

- A module is a directory holding `.ai/meta.json`, found by walking the checkout as the CLI's `find_ai_dirs` does. Links are not followed, an `.ai` that is a link is no module, and the CLI's skipped directories (`node_modules`, `.git`, `build` and others) are pruned.
- Its name is its directory relative to the checkout root, `.` for the root module, as every CLI command takes `<module>`.
- Its scope is `meta.json` `scope.path`. Without one, or with one that leaves the repository, it is the directory. The root module's scope is empty, so it owns every path no other module does.
- Every path in its files is relative to that scope, or to the repository with a leading `/`. Flag notes and questions written from the repository root (starting with the scope) are taken as they are.

### What `OverlayQuery` answers

- `overlayCommit()`: the root module's `status.sourceHash`, the snapshot base the builder moves only when every module has closed. Without a root module, the module commit every other one is an ancestor of, or none. It is for display: each module's notes are judged against its own commit.
- `moduleOf(path)`: the directory of the module whose scope path is the longest prefix (DESIGN §10). Two modules with one scope path are reported, and the first in path order owns it.
- `forSymbol(symbol, viewed)`: `contract`, `logic`, `flag` and `finding` notes of every entry joined to the symbol. Findings name no symbol in the real format, so a finding is on a symbol when, through the index, one of its evidence ranges overlaps the symbol's lines, and its file is unchanged between the finding's commit and the viewed one. A join by name shows no finding.
- `OverlayNote.byName`: true on a `forSymbol` note whose entry was joined by type and member name only (`JoinKind.NAME`, below). False for a join the index confirmed and for every `forModule` note.
- `forModule(module, viewed)`: the module's `flag`, open `finding` and surface notes (`route`, `gql-type`, `gql-field`). Contract and logic stay per symbol, and finding notes name no symbol.

Note text: a flag is its note, which cites its own evidence, a finding `<id> [<status>] <summary>`, a route `<VERB> <path>`, a GraphQL field `<Type>.<field>`.

### Commits

Each module's `status.sourceHash` and each finding's own `sourceHash` are resolved through `GitObjects` (the checkout is shallow) as `<hash>^{commit}`, so a tree or blob id never passes, each distinct hash once per load. A top-level `sourceHash` (the root's snapshot base) is not a module's commit. Modules without a usable hash are in `status().sourceHashIssues()`. An unresolved module hash is retried at the next check, in case the main clone has fetched it since.

### Join

Entry names are `[ns.]Outer.Inner.member` by simple names, with no package and no parameters, and `kind` says whether the last segment is a member. A lower-case namespace prefix (`svc.`, `mdl.`) is dropped. A constructor is `Type.Type`, joined to `Type#<init>(…)`. Kinds other than Java types (`class`, `interface`, `enum`, `record`, `annotation`) and members (`method`, `constructor`, `field`, `variable`, `constant`, `property`) are listed but never joined.

Entries are found by the innermost type's simple name and the member. An entry is a candidate when its types are the innermost of the symbol's type, segment by segment, so `Inner.run` and `Outer.Inner.run` both name `a.b.Outer$Inner#run(int)`. Then:

- **Viewed commit indexed and the symbol in the index:** the entry's file must be the symbol's file. Names carry no parameters, so an entry about a method goes to every overload and is marked `ambiguous` when there is more than one. `JoinKind.INDEX`.
- **Otherwise** (not indexed, still indexing, index busy, symbol unknown to the index): every candidate, `JoinKind.NAME`, which the UI shows as a guess.
- **No candidate's file matches the indexed symbol's:** the code may have moved, so candidates are joined by name, but only those whose file holds no code at the viewed commit. An entry whose file still declares code is about that code.
- Lambdas (`m(..)$lambda1`) get no entries.

### Staleness

An entry is stale at a viewed commit when its file's blob differs between its module's own commit and the viewed commit, or the file is gone there. Also stale, because it can't be checked: the module's `status.sourceHash` is missing, malformed or unresolved, no file known, a file over `maxCompareBytes`, or a git failure. Flags are stale by the evidence file their note cites, else the entry's file. Findings are stale by any evidence file, against their own `sourceHash` when it resolves, else their module's. Surfaces are stale by their file. Answers are cached per (commit, viewed commit, file).

### Reload

Files load on the first query. Afterwards, at most once per `reloadInterval` (3 seconds) on the injected clock, every file the state depends on is stamped (modification time and size, never read), and any change reloads. At most once per `walkInterval` (a minute) the checkout is walked again, and a module added or removed reloads. Unchanged files keep their parse, unless their module's scope changed. A clock set back before the last check restarts the interval from then.

Only the first load makes a query wait. A reload runs in the one query that found it due, and every other query answers from the last state meanwhile: no lock a query takes is held while files are read, parsed or resolved.

- A module file that fails to read or parse is skipped with an error, or keeps its last good parse when it had one. A module whose `meta.json` fails is still a module, scoped by its directory.
- A hand-written `global-index.yaml` that fails costs only its questions.
- A checkout that is gone or can't be walked keeps the whole last good state, with the error in `status()` under `.`.

### Limits (untrusted input, DESIGN §14)

| Bound | Default |
|---|---|
| File size, checked before and while reading | 16 MiB |
| Entries per file, each kind counted over the whole file (symbols, flags, findings, evidence, surfaces, dependencies, question files) | 50,000 |
| Modules, in path order | 500 |
| Directories one walk visits | 200,000 |
| Bytes of all module files in one load, in path order | 64 MiB |
| Entries of all module files in one load | 250,000 |
| Note text (contract, logic, flag, finding summary, question) | 2,000 characters, cut with `…` |
| Identifiers, statuses, paths | 1,024 characters, one line |

- Past the per-file bound, items are counted rather than parsed, and the file gets one error per kind cut (such as `12 flags past the limit of 50000 are ignored`), so a cut is never silent.
- Text loses control and format characters (escape sequences, bidi overrides, zero-width characters, line and paragraph separators) except newline and tab. Cleaning stops once the text is sure to be cut, so a huge string costs no more than the limit.
- Evidence is looked for only in text already cut: in a flag's note with a linear scan, never a backtracking expression, and in a finding's evidence string by its last colon. Evidence that is not `file:line` or `file:start-end` is counted per file.
- A file whose real path another module already read (through a link) is skipped, so one file is parsed once per load.
- Symbols asked for over 1,024 characters have no notes, and a type name is checked one character at a time.
- YAML aliases fail a `global-index.yaml` ("aliases are not supported"): they are never expanded. The YAML parser also caps the file at about 3 MiB.
- Surfaces of a kind other than `route`, `gql-type` and `gql-field` are dropped and counted.
- Paths are resolved through links and refused when the real file is outside the checkout's real root, not a regular file, or too big. The real file is then opened without following links. Paths and scope paths that are absolute or contain `..` are ignored.
- Malformed JSON or YAML is an error for that file, never an exception to the caller.

## Layout read (overlay format §1.3)

```
<checkout>/<dir>/.ai/meta.json          {scope: {path}, status: {sourceHash, lastReviewedAt, lastReviewedBy}, entryPoints: {question: [file]}}
<checkout>/<dir>/.ai/index.json         {symbols: [{name, kind, file, contract, logic, flags: [{note, at} | note]}]}
<checkout>/<dir>/.ai/findings.json      {findings: [{id, status, kind, severity, summary, sourceHash, evidence: ["file:line" | "file:a-b" | "/file:line"]}]}
<checkout>/<dir>/.ai/surfaces.json      {entries: [{kind: route | gql-type | gql-field, name, file, line}]}
<checkout>/<dir>/.ai/deps.json          {outbound: [{target, targetAi}]}
<checkout>/<dir>/.ai/global-index.yaml  hand-written, {entryPoints: {question: [repository path]}}
```

`<dir>` is empty for the root module, whose `meta.json` is `<checkout>/.ai/meta.json`. Every file but `meta.json` may be missing. Unknown keys are ignored, among them `members`, `fileOverviews`, `flows`, `inbound`, `internal`, `layers` and the rest of `global-index.yaml`. `call-graph.json`, `tracking.yaml`, `index.<p>.json` and journals are never read. `fixtures/overlay` is a synthetic example over `fixtures/minispring`.

## How to test

- `CI=true ./gradlew :overlay:check`.
- `OverlayReaderFixtureTest` states what a reader answers over a temporary copy of `fixtures/overlay`. `OverlayQueryContract` (core test fixtures) runs against `InMemoryOverlay` and the reader, with its cases that name the old fixture switched off in `OverlayReaderContractTest` until the coordinator moves them to the new names.
- `OverlayReaderTest` covers each §1.7 fix, the join with and without an index, overloads, findings by evidence lines, staleness with `InMemoryGit`, reload and walks on `MutableClock`, malformed and oversized files, cut notes and links out of the checkout. Tests change only their temporary copy.
- `OverlayFindingKindsTest` checks that the `overlay_finding` MCP tool takes `OverlayFinding.KINDS`.
- Nothing needs the network, git, an index or the real overlay, except `OverlayReaderLiveTest`, tagged `live`: `./gradlew :overlay:liveTest` reads `~/IdeaProjects/repo-overlays` and the netspring checkout read only (`SKEPTIC_OVERLAY_REPOS` and `SKEPTIC_OVERLAY_CHECKOUT` point elsewhere).
