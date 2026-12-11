# Code references and typed annotations (REF)

Design note for the user's requests of 2026-12-11:

1. One standard way to refer to a file and lines, or a symbol, at a commit, so that every reference rendered anywhere acts the same way when clicked. It came from a finding's Flow steps not being clickable while its anchors are (FIX-36, held for this note).
2. One model of typed annotations on code, registered and rendered by kind. GitHub PR comments are code tagging just as the review's findings are, and so are the flow points a change impacts.
3. Code-flow points and agent notes on the call graph itself: a note on a method ("when `x` is true") or on a call ("only reached when the cache misses"), shown in the diff, the code screen and the Flow view.
4. Explain's explanation citing code inline and attaching its stage notes to methods and calls, so it can be read in place.

**Decided (user, 2026-12-11):** the abstraction lives in the backend. `CodeRef` is a `core` value type with its text form and parser, annotations are a `core` model with a registry of kinds, and the app serves them through one API whose types are generated into the frontend. The frontend maps kinds to renderers. Status: proposal for the rest. Briefs to follow: `docs/wp/REF-0.md` to `REF-5.md`.

Constraints that hold throughout: N2 (Skeptic never writes to GitHub), DESIGN §11.4 (untrusted text is text or sanitised Markdown), the CSP in `contracts/csp.txt`, and the ownership rules (`core` and `contracts/` are the coordinator's).

## 1. Inventory

### 1.1 Reference shapes

Eighteen shapes name a place in code today. None of them is a type of its own, and five carry no commit.

| # | Shape | Where | Fields | Commit | Side |
|---|---|---|---|---|---|
| 1 | `Anchor` (finding) | `core.model.Anchor`, `Finding.anchors` | commit, path, side, lines, quoted hash, role, derived, `drifted` | yes (merge-base for BASE) | yes |
| 2 | `Hint.anchor` | `/hints` | an `Anchor` | yes | yes |
| 3 | `FlowStep` | `core.finding.FlowStep`, `Finding.flow` | symbol?, path?, line?, note, computed | no | no |
| 4 | `ReviewThread` | `core.pr.ReviewThread`, `/threads` | path?, line?, side (contract only, not in core) | no (GitHub's lost at sync) | optional, HEAD assumed |
| 5 | `DraftComment` | `/draft` | path, side, lines, `anchorState`, `latestLines` | the draft's head | yes |
| 6 | `Signal` | `core.plan.Signal`, plan and units | symbol?, path?, line? | no (plan head implied) | no |
| 7 | Unit symbols, paths, hunks | `ReviewUnit`, `UnitBundle` | id, baseId, headId, path, start and end line, side. Hunks with starts and counts | plan head | some |
| 8 | `BundleCallSite`, `CallSite`, `Reference` | bundle, code API | caller, callee, path, line (column for references) | the request's sha | no |
| 9 | `StoryNode`, `Story.files` | `Plan.stories` | symbol only, edge kind, via | plan head | no |
| 10 | `OverlayNote` | `Symbol.overlay`, bundle | symbol?, path?, stale, byName. No lines | overlay commit, not sent | no |
| 11 | Overlay flag evidence | MCP `overlay_flag` | a `file:line` token inside free text | no | no |
| 12 | `NewFlowStep` and proposal payloads | `/api/overlay/flow`, `Proposal` | id, file, line, endLine in base numbering, `validation.normalized` | the PR's base | implied BASE |
| 13 | `Symbol`, `Definition` | code API | id, path, lines | the request's sha | no |
| 14 | Since-last-review rows | `/since` | finding key and `AnchorState`, file paths | from, to | no |
| 15 | `FindingSnapshot.anchor` | timeline | commit, path, lines, state | yes | no |
| 16 | Proposal evidence | `PendingEdit` payload `anchors` | `Anchor`s, role RELATED | yes | yes |
| 17 | Explain stage notes | AI-9 `submit_explanation` | story id and symbol id | the explanation's head | no |
| 18 | Locations in the UI | `WorkspaceSearch` (`file`, `line`), `/code/<sha>/<path>#L`, `CodeLocation`, `skeptic-code://` model URIs, GitHub line URLs in the draft | as named | some | no |

`TraceStep.target` also holds a path, as free text, and stays text.

### 1.2 Code-attached items

Twelve kinds of item sit on code: findings, hints, GitHub threads, draft comments, finding flow steps, signals, overlay notes, overlay flags, overlay flow steps, story nodes (and the impacted points among them), Explain stage notes, and proposal evidence. Graph notes (§4) would be the thirteenth.

How they are shown and acted on:

| Item | Diff | Tree | Flow | Lists | Click |
|---|---|---|---|---|---|
| Finding | zone per anchor (`ZoneItem`) | count badge | badge by anchor overlap or a named flow step | Findings pane | anchor button: diff or unchanged file |
| Hint | zone | - | - | Findings pane, Plan hints | button to `jumpToAnchor` |
| GitHub thread | zone | - | - | Findings pane | builds a fake `Anchor` with `commit = head` |
| Draft comment | - | - | - | Review tab | `WorkspaceJump.toLines` |
| Finding flow step | - | - | used to place badges | text in `FindingPanel` | **none** (FIX-36) |
| Signal | - | - | - | Plan | `LineLink` only with path and line |
| Overlay note | - | - | - | Symbol panel | **none** |
| Story node | - | - | node | Plan `CallTree` | symbol panel, not code |
| Proposal evidence | - | - | - | proposal card | button into the diff |
| Timeline anchor | - | - | - | Timeline | **text only** (`anchorText`) |
| Call site, declaration | - | - | - | Symbol panel | code screen through the trail |

### 1.3 Inconsistencies

- **Five click paths.** `FindingsPane.onAnchor` (diff or unchanged file), `WorkspaceJump.toLines` (draft, Plan), the thread's fake anchor, `toCode` through the trail (call sites, symbol panel) and `CallTree.onSymbol` (symbol panel). Each decides "diff or code" on its own. `toLines` gives up on a base-side line of an unchanged file instead of opening the merge-base.
- **Six label formats.** `lines()` in `FindingPanel`, `anchorLabel` and `shortLabel` in `ProposalCard`, `LineLink` in `UnitItem`, `anchorText` in `history/describe.ts`, `lineLabel` in the draft. Some use `revealBidi`, some `revealInvisible`.
- **Not clickable:** flow steps, overlay notes, timeline anchors, signals without a line.
- **Stale handling differs by kind.** Zones place anchors by path and lines and ignore `anchor.commit`, so a finding from an older head lands on whatever is now at those lines. `Anchor.drifted` is in the contract but the app never sets it. `/findings` takes no `head` while `/hints` and `/threads` do. Drafts and the since panel show an `AnchorState`, the timeline prints it, and the zones show nothing.
- **Side and commit gaps.** Flow steps, signals and overlay notes have neither. Threads lose GitHub's commit at sync and their side is in the contract but not in `core`. Overlay flow lines are in base numbering while everything else in the workspace is head numbering.
- **Symbol-only references** (story nodes, unit symbols, most overlay notes, some flow steps) cannot open code: the code API resolves a position to a symbol (`/definition?path&line&col`) but has no lookup from a symbol id to its declaration. UI-5 already asked for per-symbol line ranges for UI-9.
- **Overlay paths** are module-relative or `/`-prefixed and become repository paths only inside proposal validation.

## 2. The code locator: `CodeRef`

### 2.1 Fields

`core.model.CodeRef`, a record:

| Field | Type | Rule |
|---|---|---|
| `commit` | `CommitSha` | Required. The commit whose blob the lines are in: the head for HEAD, the merge-base for BASE, as `Anchor` already does |
| `side` | `Side` | Required. Which column of a PR diff the lines belong to. Kept although the commit implies it within one PR, because a ref outlives the PR's heads |
| `path` | `Optional<RepoPath>` | The existing `RepoPath` checks |
| `lines` | `Optional<LineRange>` | Only with a path |
| `symbol` | `Optional<SymbolId>` | The declaration the ref is about, or the caller of an edge |
| `callee` | `Optional<SymbolId>` | Only with `symbol`. Makes the ref a **call edge**: `symbol` calls `callee`, and `lines`, when present, are the call site |

A ref needs a path or a symbol. A **symbol-only ref is allowed** (story nodes, overlay notes, stage notes) and is resolved to its declaration when shown (§2.4). There is no repository field in v1: Skeptic reviews one repository (`skeptic.git.github-url`), and the scheme's version leaves room (Q1).

Three anchorings come out of one type, so line items and graph items share one locator:

- **Lines:** path and lines (a finding anchor, a GitHub comment).
- **Symbol:** a symbol, with its declaration's path and lines when known (a method note, a story node).
- **Edge:** a caller, a callee and the call site's path and lines when known (a call note, a flow edge).

### 2.2 Text form

```
skeptic:<sha>:<h|b>:[<path>][:L<start>[-<end>]][:S<symbol>[:C<callee>]]

skeptic:3f9c…e1:h:polymon/src/main/java/io/netspring/exp/ExperimentService.java:L201-212
skeptic:3f9c…e1:h::Sio.netspring.exp.ExperimentService%23save(io.netspring.exp.Experiment)
skeptic:3f9c…e1:h:polymon/…/ExperimentService.java:L204:Sio.netspring.exp.ExperimentService%23save(io.netspring.exp.Experiment):Cio.netspring.exp.ExperimentDao%23save(io.netspring.exp.Experiment)
```

- **Parseable:** `:` separates fields and never appears raw inside one. Path segments are percent-encoded except `A-Z a-z 0-9 - . _ ~`. Symbols are percent-encoded except those and `$ ( ) , [ ]`, so `#` becomes `%23`. The sha is 40 lowercase hex, the side `h` or `b`, lines decimal without leading zeros, `end` only when it differs from `start`.
- **URL-safe:** only unreserved characters, `%`, `:`, `/`, `$ ( ) , [ ]`, all legal in a URL path or query value. No `#`, `?`, `&` or space, so it travels as `?ref=` unchanged.
- **Stable:** one canonical spelling per ref (`CodeRefs.format` is the only writer, and `parse(format(r)) == r`). A future incompatible form takes a new scheme name (`skeptic2:`), never a new meaning for this one.
- **Not for display.** People see `ExperimentService.java:201-212` with the full path, commit and side in the tooltip. The text form is for URLs, copy, logs and MCP output.

`CodeRefs.parse(String) → Optional<CodeRef>` and `format(CodeRef)` live in `core`. The TypeScript twin in `frontend/src/features/refs` is tested against the same vectors in `contracts/code-ref-vectors.json` (valid forms, their fields, and rejected inputs), so Java and TypeScript cannot drift.

### 2.3 Validation and bounds

- At most 4,096 characters in text form, paths at most 1,024 decoded, symbols at most 2,048 (the code API's `SymbolQuery`), lines 1 to 10,000,000 with `end ≥ start` and a span of at most 5,000.
- Decoded text must be valid UTF-8 with no control, bidi or zero-width characters (`UntrustedText` rules). A path keeps `RepoPath`'s checks (no `..`, no leading `/`, no empty segment, no NUL).
- **Untrusted text never becomes a `CodeRef` by parsing prose.** Refs are built only from structured fields: stored anchors, index rows, MCP arguments checked against the scope, or URL parameters through `parse`. A `path:line` inside a finding's body or a GitHub comment stays text. Agent citations come through a structured list (§5.2), never by scanning text.
- A ref names a commit the code API may not serve (it reads only commits a synced PR pinned). That is a resolution outcome, not a parse error.

### 2.4 Resolution

The backend resolves each annotation target against the requested head (§3.4) and sends a `resolved` block. The frontend resolver acts on it in this order:

1. **Stale against the current head:** a ref at another commit is carried by re-mapping (§2.6). Moved or unchanged: act on the carried ref and say "moved from :198 at a1b2c3d". Lost: open the code screen at the ref's own commit when that commit is still pinned, labelled "lines gone at the current head", else plain text with that tooltip.
2. **In the PR's diff:** the path is a changed file on that side → reveal in the diff (the existing `jumpToAnchor` and FIX-35's reveal by lines, which expands folded context).
3. **Unchanged file:** HEAD side → the workspace's read-only file view (`?file=&line=`), BASE side → the code screen at the merge-base (today this case does nothing). Outside a workspace, both go to `/code/<sha>/<path>#L<n>`.
4. **Symbol-only:** the declaration from `resolved.at`, else from a new `GET /api/code/{sha}/symbol?symbol=` (declaration by id), else plain text with "the index has no declaration of this symbol" or "the index is not ready".
5. **Edge:** the call site as in 2 and 3. In the Flow view and Explain's tree, the edge is selected as well.

### 2.5 `<CodeRefLink>` and one resolver

- `useCodeRefResolver()` (workspace context, a fallback outside it) holds the rules above. `WorkspaceJump.toLines`, `onAnchor`, `onThread`, `onHint` and the `CallTree` symbol jump become calls to it.
- `<CodeRefLink ref label? compact?>` renders a real `<a>` with an `href` (`/prs/<n>?ref=<text>` in a workspace, the code route otherwise), so middle-click and ⌘-click open a new tab and the link is shareable. A plain click calls the resolver. The label is formatted in one place with `revealBidi`. The tooltip shows the full path, short sha, side and the resolution state. A ref that can't be acted on is a `<span>` with the reason, never a dead button. Keyboard: Tab, Enter, a visible focus ring in both themes.
- `WorkspaceSearch` gains `ref`, validated by `parse`, so any reference is a URL.

### 2.6 Re-mapping

Refs with a quoted-text hash (finding anchors, evidence) keep `AnchorService.remap`. Refs without one (thread lines, flow steps, signals) use line arithmetic over the diff between the two commits: `UNCHANGED`, `MOVED`, `CODE_CHANGED` (the lines are inside a changed hunk) or `LOST`. Symbol refs re-anchor by id at the new commit (ids are stable while the signature is, DESIGN §9.3), then by the plan's `baseId` → `headId` pairs for a changed signature, else `LOST`. Edge refs re-anchor when both ends do and the index still has a call, dispatch or reference edge between them. The call site is the reference row closest to the line-mapped old site. A gone edge is `LOST`, "the call is gone".

### 2.7 `Anchor` and `CodeRef`

`Anchor` becomes a `CodeRef` plus a role, kept in its current shape: `core.model.Anchor` gains `ref()`, the contract's `Anchor` gains nothing, and the tables don't change. A full replacement would touch the findings store, the merger, the event log's snapshots and every adapter for no user-visible gain. The annotation API is where the unified shape is served.

## 3. Typed annotations

### 3.1 The common shape

`core.annotation.Annotation`, served as `Annotation`:

| Field | Meaning |
|---|---|
| `id` | `<kind>:<native id>[:<n>]`, stable across requests |
| `kind` | A registry key (§3.2) |
| `source` | `AGENT`, `USER`, `GITHUB`, `OVERLAY`, `INDEX`, `ANALYSIS` |
| `targets` | 1 to 20 `AnnotationTarget` {`ref`: `CodeRef`, `role` (`PRIMARY`, `RELATED`, `SITE`, `STEP`), `resolved` (§3.4)}. The first is primary |
| `title` | Untrusted, at most 200 code points |
| `excerpt` | Untrusted, at most 500 code points. Never the full body: a finding's block stays on `/findings` |
| `status` | The kind's own state as a string (`OPEN`, `resolved`, `stale`, `proposed`) and a `tone` (`danger`, `attention`, `accent`, `neutral`, `done`) for colour |
| `data` | Kind-specific, typed per kind (a `oneOf` discriminated by `kind`), small: severity and file id for a finding, edge kind for a story node, the condition kind for a graph note |
| `provenance` | `job?`, `commit` (the head it was made at), `at` (time), `by?`, `outOfDate?` (`HEAD_CHANGED`, `OVERLAY_CHANGED`) |
| `owner` | {`kind`, `id`}: the native object, for its own panel and actions |

### 3.2 The registry of kinds

The backend's `AnnotationKinds` lists each kind with its allowed sources and target anchorings, and each `AnnotationProvider` (one per store) declares the kinds it produces. The frontend's `registerKind({kind, label, icon, tone, renderers})` gives each kind a renderer per surface and falls back to a generic one (icon, title, `CodeRefLink`) for a kind it doesn't know, so a new backend kind never breaks the UI.

| Kind | Source | Anchoring | Diff zone | Gutter | Tree badge | Flow chip | List row | Timeline |
|---|---|---|---|---|---|---|---|---|
| `finding` | AGENT, USER | lines | ● | ● | count | ● | ● | ● |
| `hint` | AGENT | lines | ● | ● | dot | ● | ● | |
| `github-thread` | GITHUB | lines | ● | ● | count | | ● | ● |
| `graph-note` | AGENT, USER | symbol, edge | ● | ● | dot | ● label | ● | ● |
| `flow-step` (a finding's) | AGENT | lines, symbol | | ● | | ● | in the finding | |
| `impacted-point` | ANALYSIS | symbol | | ● | dot | ● | ● | |
| `story-node` | ANALYSIS, OVERLAY | symbol, edge | | | | node | tree | |
| `stage-note` | AGENT (explain) | symbol, edge | ○ | ● | | ● label | ● | ● |
| `signal` | ANALYSIS | lines, symbol | | ○ | | ○ | ● | |
| `overlay-note` | OVERLAY | symbol | ○ | ○ | | ○ | ● | |
| `overlay-flag` | OVERLAY | symbol | ● | ● | dot | ● | ● | |
| `proposal-evidence` | AGENT | lines | | ○ | | | in the proposal | |

● shown by default, ○ off by default. Draft comments stay kind-specific (they are generated from findings and edited on the Review tab).

**Filtering** is one control in the workspace toolbar: source and kind chips with counts, the same filter for every surface, kept in the URL (`ann=`) so a link reopens it. Gutter marks show everything the filter allows, zones only the kinds that have one.

### 3.3 What stays kind-specific

The shared model is for locating and rendering, not for collapsing the domain. Finding edits, proposals, threads, rollback, export and the draft stay on `/findings`, `/edits`, `/draft` and the THR endpoints. GitHub threads stay read-only. Overlay proposals keep their screen (UI-7). The explanation keeps its regenerate action (AI-9). An annotation's `owner` opens the kind's own panel, and the actions live there.

### 3.4 Backend: one read-only endpoint

**Recommended and decided:** `GET /api/prs/{n}/annotations?head=&kinds=&sources=&paths=` → `AnnotationPage` {`pr`, `head`, `mergeBase`, `items`, `sources` [{`source`, `state` (`OK`, `OFF`, `NOT_RUN`, `FAILED`), `detail`}], `cut` {kind: count}}. Read-only, loopback, no session header needed.

- **Aggregation:** `app` composes providers over the existing stores (findings and their flows, hints, the threads snapshot, signals and stories from the plan, overlay notes and flags from the reader, explanation stage notes, graph notes). Each target's `resolved` = {`state` (`CURRENT`, `UNCHANGED`, `MOVED`, `CODE_CHANGED`, `LOST`, `UNRESOLVED`), `at` (the ref at the requested head, with symbol refs given their declaration lines), `inDiff`, `reason`}. A provider that fails becomes a `sources` entry, never a failed page.
- **Payload, the 40-file PR:** an estimate at the cap, with excerpts only: 20 findings with 2 anchors and 5 flow steps (140 targets), 30 hints, 50 thread comments grouped in 20 threads, 40 signals, 100 changed symbols with up to 3 overlay notes, about 300 story nodes, 100 graph or stage notes. About 900 items at roughly 450 bytes is 400 KB of JSON, about 60 KB gzipped. Typical PRs are a third of that. `kinds` and `paths` narrow it (the code screen asks for one path), and a hard cap of 5,000 items reports what it cut.
- **Caching:** an `ETag` over the head, the findings' latest event id, the hints' and graph notes' latest ids, the threads snapshot time, the plan id, the overlay commits and the explanation id. `If-None-Match` answers 304 without building the page. Re-mapping results are cached in memory by (ref, target commit), since commits are immutable. The client keys `['annotations', pr, head, filter]` and invalidates on a job's end and on finding mutations, as `/findings` is today.
- **Trade-offs against a frontend aggregation:** the backend owns re-mapping, symbol resolution and `inDiff`, which the frontend can't compute without git and the index. One fetch replaces four. It costs a new endpoint and schemas that grow with each kind, and a second read path beside the kind endpoints, which must agree with them (a contract test compares the two on fixtures).
- **Contract churn:** additive only. New schemas `CodeRef`, `AnnotationTarget`, `ResolvedRef`, `Annotation` (with per-kind `data`), `AnnotationPage`, the new endpoint and `GET /api/code/{sha}/symbol`. No existing schema or endpoint changes, and the kind endpoints stay as they are for the screens that edit.

### 3.5 Mapping existing types

| Existing | Annotation | Targets |
|---|---|---|
| `Finding` + `Anchor`s | `finding` | each anchor's `ref()`, PRIMARY or RELATED |
| `FlowStep` | `flow-step`, owner the finding | path+line at the finding's review head, or symbol-only. Side HEAD unless the path is deleted |
| `Hint` | `hint` | its anchor |
| `ReviewThread` | `github-thread` | path, line, side at the thread's commit (sync starts keeping GitHub's `commit` and `outdated`, older snapshots use the snapshot head) |
| `Signal` | `signal` | path+line or symbol at the plan head |
| `StoryNode` | `story-node`, `impacted-point` when `changed` | symbol, or an edge from its parent's symbol |
| `OverlayNote`, flags | `overlay-note`, `overlay-flag` | symbol at the viewed commit, `provenance.commit` the module's overlay commit |
| Overlay flow step | `story-node` with source OVERLAY | edge from the previous step, base numbering mapped to head |
| Stage note (AI-9) | `stage-note` | symbol at the explanation's head |
| Evidence anchors | `proposal-evidence` | the anchors, RELATED |

## 4. Graph notes

A note on a method or a call: a condition, a guard or an effect that a reader needs while following the flow.

- **Kind `graph-note`,** `data` {`note`: `CONDITION`, `GUARD`, `EFFECT`, `NOTE`}, `title` the note itself, at most 300 code points, untrusted. Targets: one symbol ref or one edge ref.
- **Written through** `submit_graph_note {target: {symbol} | {caller, callee, line?}, side, note, text}` in review, ask and explain runs. The scope pins the commit, so the agent never writes a sha. The server checks the symbol exists in the index at that commit, the edge exists (call, dispatch or reference, at any confidence, with the confidence kept), and a site line lies within the caller's span. A refusal is a fix-it message the agent can act on. At most 30 per review, 10 per ask, 200 per explain run, and duplicates (same target and text) are dropped.
- **Provenance is required:** job, head, time. Stored in a `graph_note` table beside hints. A new push marks a note `HEAD_CHANGED`: it is re-anchored (§2.6) and shown dimmed with "written at a1b2c3d", never silently trusted, never regenerated without a click. The user can add or dismiss notes (source USER).
- **Rendering:** a method note sits at the declaration line, a call note at the call site, as a compact zone or gutter mark in the diff and the code screen. In the Flow view and Explain's tree, it is a label on the node or edge. Story nodes, a finding's flow steps, overlay flow steps and stage notes use the same symbol and edge anchoring, so the Flow view draws all of them through one renderer per kind.
- **The review job:** adding the tool changes the review's expected MCP tool set (start-up assertions) and needs one addendum line, no skill change.

## 5. Explain: references and annotations

### 5.1 Stage notes as annotations

AI-9's `submit_explanation` takes `flowSummary` and `stageNotes` keyed by story id and symbol id, and stores one explanation per PR, head and plan. Each stage note maps onto a `stage-note` annotation with a symbol target at the explanation's head, source AGENT, owner the explanation. The flow summary stays a paragraph on Explain's panel. AI-9 merges as it is, and a provider reads its storage (REF-4).

The evolution, additive to `submit_explanation` (REF-4, after AI-9 merges):
- `stageNotes[]` gain an optional `edge` {`callee`, `line?`}, so a note can sit on a call instead of a method.
- A `refs[]` list of structured citations: {`symbol`} or {`path`, `start`, `end`, `side`} or {`caller`, `callee`}, at most 50. The text cites them as `[[1]]`, `[[2]]`.
- Graph notes from an explain run go through `submit_graph_note`, so conditions on calls are the same kind wherever they come from. Stage notes stay their own kind, since they are the explanation's structure (one per stage, read in order).

### 5.2 Validation of citations

Each cited ref must resolve in the PR's index at the explanation's head: the symbol exists, the path is in the tree and the lines in the file, the edge is in the graph. The server builds the `CodeRef`s and stores them with the text. Anything that doesn't resolve is dropped and counted, like notes outside the tree today, and its marker renders as plain "(reference dropped)". The frontend renders only `[[n]]` markers that match a stored ref, as `<CodeRefLink>`s, with the rest of the text as text. A `path:line` written in prose stays prose.

### 5.3 Staleness

Stage notes and citations take the explanation's `outOfDate` (`HEAD_CHANGED`, `OVERLAY_CHANGED`) into `provenance.outOfDate`. They are re-anchored to the new head for display, dimmed, and labelled with the reason, and nothing is regenerated without the user's click, as AI-9 decided.

## 6. Migration

Each phase ships alone. Nothing breaks mid-way, since the kind endpoints stay and the new path is additive.

**Phase 1 - backend model and endpoint.**
- **REF-0 (coordinator, M):** `core.model.CodeRef`, `CodeRefs` (parse, format), `Anchor.ref()`, `core.annotation` (`Annotation`, `AnnotationTarget`, `ResolvedRef`, `AnnotationKinds`, the `AnnotationProvider` port with an in-memory fake and a contract test), `contracts/code-ref-vectors.json`, the OpenAPI schemas and both endpoints in `pending-operations.txt`, frontend mocks (`mocks/annotations.ts`, a 40-file PR with every kind).
- **REF-1 (app, findings, analyse, L):** the providers for findings and flow steps, hints, threads, signals, stories, overlay notes and flags. Line re-mapping for refs without a quoted hash, symbol and edge re-anchoring, the `ETag` and the re-map cache, `GET /api/code/{sha}/symbol`. Sync keeps GitHub's thread commit and side. Contract test against the kind endpoints.

**Phase 2 - the frontend locator and the diff.**
- **REF-2 (frontend, M):** `features/refs`: the TypeScript `CodeRef` with the shared vectors, `useCodeRefResolver`, `<CodeRefLink>`, `ref` in `WorkspaceSearch`. Applied to every rendered reference: anchors, **flow steps (absorbs FIX-36, which closes as done by REF-2)**, hints, signals, threads, draft comments, proposal evidence, timeline anchors, overlay notes, call sites, story nodes. The five click paths and six label functions go. Can start on REF-0's mocks.
- **REF-3 (frontend, L):** the kind registry and renderers for the diff zone, gutter mark and tree badge, fed by the annotation page, replacing `ZoneItem` and `targetsForPath`. Stale zones show their state. The filter control. Waits for UX-14 (it edits `LightDiff.tsx` and `diff.css`) and FIX-35 (the reveal).

**Phase 3 - graph notes and the remaining surfaces.**
- **REF-4 (mcp, findings, app, workflows, M):** `graph_note` storage, `submit_graph_note` for review, ask and explain, its provider, the stage-note provider over AI-9's storage, and `submit_explanation`'s `edge` and `refs`. After AI-9 merges, with a small coordinator contract commit for the MCP additions.
- **REF-5 (frontend, M):** Flow-view chips and edge labels (`features/flow`), annotations on the code screen (`?pr=` context, one path), the timeline and Activity rows, Explain's tree labels and inline citations. UI-9 should build its badges and stage-note rendering on REF-3's registry instead of its own placement, so it depends on REF-3, and REF-5 adds the citations if UI-9 has already merged. UI-7 renders proposal evidence and flow steps with `<CodeRefLink>` once REF-2 lands (a one-line addition to its brief).

| In flight | Interaction |
|---|---|
| UX-14 | Same files as REF-3 (`LightDiff.tsx`, `diff.css`). REF-3 follows it |
| FIX-35 | The reveal REF-2's resolver calls. REF-2 follows it |
| AI-9 | Unchanged. REF-4 reads its storage and extends `submit_explanation` additively after it merges |
| UI-9 | Depends on REF-3 for badges and notes, on REF-1's `resolved.at` for per-symbol ranges (UI-5's request) |
| UI-7 | Uses `<CodeRefLink>` for evidence after REF-2 |
| FIX-36 | Held, then closed by REF-2 |

At most two backend builds at once: REF-0, then REF-1 alone, then REF-4. The frontend lane runs REF-2, then REF-3, then REF-5.

## 7. MCP and `CodeRef`

- **Inputs: no.** Submit tools keep `side`, `path`, `start`, `end` and `quoted`, and graph notes take symbol ids. The scope pins the commit, so a model never writes a sha or percent-encoding, which would be a new way to fail.
- **Outputs: yes, additively.** Read tools (`source`, `definition`, `callers`, `callees`, `unit`, `plan`) may add a `ref` text field to locations they return, for logs and traces. Agents need not use it (Q5).

## 8. Open questions

- **Q1.** A `repo` field in `CodeRef`? Recommendation: not in v1. Skeptic reviews one repository, and a second scheme version can add it.
- **Q2.** Where does a click on an unchanged file go inside a workspace: the read-only file view in the centre pane, or the code screen? Recommendation: the centre pane, with ⌘-click and "Open in code screen" for the full screen.
- **Q3.** Should a stale finding zone sit at its re-mapped lines with a "moved" label, or above the file as unplaced until the next review? Recommendation: re-mapped with the label, lost ones above the file.
- **Q4.** Graph notes during a full review: on by default, or only in ask and explain runs? Recommendation: on, capped at 30, since the review is where the agent reads the most code.
- **Q5.** Should the agent's read tools return `ref` strings at all? Recommendation: yes, output only, never required in input.
- **Q6.** Can the user write graph notes, and should graph notes become overlay proposals? Recommendation: user notes yes (REF-5), overlay only through an explicit "Propose to the overlay" action, never automatically.
- **Q7.** Signals and overlay notes in the diff: gutter only, or zones too? Recommendation: gutter only by default, zones through the filter.
- **Q8.** Inline citations in finding bodies and thread replies, like Explain's `[[n]]`? Recommendation: later, through the same structured `refs[]` on the submit tools, never by parsing text.

## Decisions (user, 2026-12-11)

All recommendations in §8 are accepted:
- **Q1:** no `repo` field in v1.
- **Q2:** a click on an unchanged file opens it in the centre pane. ⌘-click and "Open in code screen" open the full screen.
- **Q3:** stale finding zones sit at their re-mapped lines with a "moved" label. Lost ones go above the file.
- **Q4:** graph notes are on in full reviews, capped at 30.
- **Q5:** read tools may return `ref` strings, in output only.
- **Q6:** users can write graph notes. Overlay proposals come only from an explicit action.
- **Q7:** signals and overlay notes show as gutter marks by default, and as zones through the filter.
- **Q8:** citations in finding bodies and replies come later, through structured `refs[]`.

The phases REF-0 to REF-5 go ahead.
