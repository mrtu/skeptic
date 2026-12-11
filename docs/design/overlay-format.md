# Overlay format

Design note for the user's decision of 2026-12-10: the overlay format and its builder may change where that helps Skeptic. Status: proposal. It replaces the guesses in DESIGN §1.5 and §9.6 and the layout section of `modules/overlay/README.md`, and it comes before OVL-2. Sources, read only on 2026-12-11: `~/IdeaProjects/repo-overlays` at `7646e6e` (DESIGN §1.5 still says `4045f33`), its `bin/overlay` and `tools/*.py`, and the canonical guidance in `~/IdeaProjects/netspring-extra/_repo_overlays/` (`CLAUDE.md`, `MAINTAINING.md`). Quoted lines below have their values replaced.

## 1. The real format today

### 1.1 Where things live

- **`repo-overlays`** is the source of truth: one directory per upstream repo (`netspring/`, `opal-app/`, `cms/` and four more), holding only the `.ai/` trees, plus `bin/overlay`, about 30 Python tools (10,700 lines) and `repos.json`.
- **The checkout** `netspring-extra/_repo_overlays/netspring` is a shallow netspring clone at the overlay's base commit, with the `.ai/` files copied in by `overlay pull` and copied back by `overlay push`. Every CLI write goes to the checkout, and is committed in `repo-overlays` only after a push.
- **Guidance** for agents lives in the checkouts' parent (`_repo_overlays/CLAUDE.md` for answering, `MAINTAINING.md` for updating), mirrored into `repo-overlays` by `tools/sync_guidance.py`. Slash commands `/overlay-update`, `/overlay-index`, `/overlay-close` and two agents (`overlay-refresher`, `overlay-grader`) come from `shared/`.

### 1.2 Modules and scopes

A module is any directory with `.ai/meta.json`. netspring has 42, discovered by walking the tree (`overlay_check.find_ai_dirs`), never from an index file. A module's identity is its directory relative to the repo root (`polymon/handlers`, or `.` for the root), and that is what every CLI command takes as `<module>`.

`meta.json` `scope` declares `path`, `granularity` (`symbol`, `file` or `directory`, binding on how deep entries go), and `includes` and `excludes` globs (tests are usually excluded). Modules nest: `polymon/.ai` and `polymon/handlers/.ai` both exist, and the root module `.ai` covers the whole repo.

`global-index.yaml` is not a repo index. Two exist, in `polymon/.ai` and `firewatch/.ai`, hand-written in September and untouched by any tool. Each holds question-to-files `entryPoints`, `layers`, a `modules` map of short names to `ai:` paths, and a `symbols` map of summaries. `tracking.yaml` and `call-graph.json` (netspring only) are derived from GitNexus.

### 1.3 Files per module

| File | Shape | Written by |
|---|---|---|
| `meta.json` | `$schema`, `version`, `scope`, `status` {`state`, `sourceHash`, `lastReviewedAt`, `lastReviewedBy`, `needsReview`, `reviewNotes`, `deferred`}, module-level `flags` {`isEntryPoint`, `isPublicApi`, `complexity`, `criticalPath`}, `related`, `entryPoints` (question → files), `flows` | close-out, `learn`, `flow`, by hand |
| `index.json` | `$schema` (`index.v1`), `version`, `scopePath`, `symbols[]`, `fileOverviews{}` (path or `dir/` → prose) | partial merge, by hand, `flag` |
| `deps.json` | `scopePath`, `outbound[]` {`target`, `targetAi`, `type`, `symbols`, `description`}, `inbound[]`, `internal[]` | by hand |
| `findings.json` | `findings[]`, see 1.5 | `finding`, `findings import`, `triage`, `relocate` |
| `surfaces.json` | `generated`, `generatedAt`, `sourceHash`, `scopePath`, `entries[]` {`kind`, `name`, `file`, `line`, `detail`} | `overlay surfaces`, regex |

The root `.ai/meta.json` adds `codebase`, a top-level `sourceHash` (the snapshot base), `stats` and a cumulative `changelog`.

### 1.4 Entries

netspring has 1,535 entries, 1,243 of them in Java files. Every entry has `name`, `kind`, `file`, `contract` and `logic`, most have `visibility` and `tags`, and a few carry `line`, `evidence`, `members` or `flags`. An illustrative method entry:

```json
{"name": "svc.FooService.bar", "kind": "method", "file": "graphql/FooService.java",
 "visibility": "public", "contract": "<prose>", "logic": "<prose>", "tags": ["service"]}
```

- **`name`** is `Outer.Inner.member` by simple names, with an optional lowercase namespace prefix (`svc.`, `mdl.`, `rpc.`, about 340 entries) that partial merges add to keep parallel agents' names apart. No package, no `#`, and no parameters: none of the 1,535 names has a `(`.
- **`file`** is relative to the module's `scopePath`, not the repo.
- **Overloads** are never told apart. There is one entry per name per file (no duplicate pair exists), so an entry describes "the `bar` methods". Twelve class entries carry `members[]` with a free-text `signature` such as `(String[] args) -> void`.
- **Kinds** are canonicalised by `tools/kinds.py` (16 in use).

### 1.5 Flags, findings, questions, flows, surfaces

- **Flags** sit on an entry as `flags[]` {`note`, `at`}. Evidence is a `file:line` token inside the note, required by `overlay flag`. A partial correction clears them. One flag exists today.
- **Findings** are the best-structured part. Each has `id` (`F-` plus 6 to 12 hex digits of sha1 over repo, module and summary, stable and unique per repo), `seq` (the per-module ref `netspring/polymon/handlers#3`), `kind` (`bug`, `security`, `reliability`, `perf`, `drift`, `dead-code`, `debt`, `other`), `severity`, `status` (`reported`, `confirmed`, `fixed`, `wontfix`, `false-positive`), `summary`, `detail`, `ticket`, `evidence` (strings, module-relative or repo-relative with a leading `/`), its own `sourceHash` (where the evidence holds), `at`, `updatedAt`, `context` (session, transcript, agent, model, pass, checkout head) and `history[]`. There is no `symbol` key. netspring holds 120 (63 reported, 38 confirmed, 19 fixed).
- **Questions** (`entryPoints`, question → files) are the main retrieval signal: 608 across all repos, written by `overlay learn` or a partial's `entry-point` records. They are not IDX-2 entry points, and Skeptic's UI should call them questions.
- **Flows** are `meta.json` `flows[]` {`question`, `steps[]` {`file`, `symbol`, `note`}}, written by `overlay flow` from `file[:symbol][:note]` arguments. Only the file is checked. The symbol is free text, usually a bare name. A flow with the same question replaces the old one silently. Two flows exist in all repos, both about Bazel images and Terraform, with no Java step.
- **Surfaces** are routes (`name` `"ANY /public/**"`) and GraphQL types and fields (`name` `"Mutation.addX"`) by regex, regenerated after every refresh.

### 1.6 How the overlay is produced, reviewed and committed

Nothing regenerates prose. Agents write it under the user's direction, and the tools only find where it has fallen behind and gate the result.

1. **Refresh pass**, every one to three weeks for netspring (2026-10-19, 11-10, 11-18, 12-01). The checkout is fast-forwarded and re-indexed in GitNexus. `overlay changed` intersects the diff since each module's `status.sourceHash` with the graph's declaration spans, joining on (file, declared name), and buckets symbols as `re-review`, `moved`, `new`, `gone`, `stale overview` or `unparsed`. Only about 3% of entries usually need reading.
2. **Packets and partials.** `overlay packet --split` cuts the worklist into context-budgeted parts. Each `overlay-refresher` agent appends JSON records (`symbol`, `correction`, `overview`, `unchanged`, `entry-point`, `finding-ref`, `note`) to `.ai/index.<p>.journal.jsonl` through `overlay partial append`, and checks itself with `partial check`.
3. **Close-out.** `overlay close-out --preflight` runs the gates (note, partial check, unresolved `moved`, high findings still `reported`, an interrupted close-out). `close-out --merge` merges the partial, sets `status.sourceHash` to the checkout head, `lastReviewedAt` strictly after that commit, appends the note to `reviewNotes` and relocates findings. `--untouched` closes modules nothing touched. The root `sourceHash` moves only when every module has closed.
4. **`overlay pass run`** does steps 3 to 5 per module as agents finish: close-out, `overlay check`, a retrieval golden test, `overlay push`, `git add` of that module and `g_commit`, one commit per module (`netspring/polymon/handlers: refresh to <sha>`).
5. **Triage.** Whoever runs a pass triages its high findings before close-out (`overlay triage <ref> confirmed "<file:line>"`). Confirmed highs become taskwarrior tasks, Linear is the user's call.
6. **The answering path** writes too: any agent session that answers a question from source records `learn`, `flag`, `flow` or `finding`, then pushes and commits. Most of the 504 commits are refresh passes and `learn` entries. All are by the user's account, and `repo-overlays` is never pushed to a remote by the tools.

### 1.7 Where Skeptic's assumptions differ

As written, OVL-1's reader would load no module from the real checkout: it requires `global-index.yaml` at the checkout root with `scopePath` per module, and none exists there.

| Skeptic assumes | Reality | Fix in Skeptic |
|---|---|---|
| Modules from `<checkout>/global-index.yaml`, `modules[].scopePath` | Modules are `.ai/meta.json` directories, scope in `meta.json` `scope.path` (and `index.json` `scopePath`), with `includes` and `excludes` | Walk for `.ai/meta.json`, read `scope`. Ignore `global-index.yaml` except its questions |
| Module name such as `polymon-graphql` | Identity is the directory, `polymon/handlers`, or `.` | `moduleOf` returns the directory. `OverlayProposal.module` holds it, as the CLI expects |
| `meta.json` top-level `sourceHash`, `reviewedAt` | `status.sourceHash`, `status.lastReviewedAt`, `status.lastReviewedBy` | Read `status.*` |
| Overlay commit by majority vote | Each module has its own commit. The root `sourceHash` is the snapshot base, and the checkout head is what CLI writes are checked against | Per-module commit for staleness, checkout head for validating writes. Drop the vote |
| Entry key `symbol` as `fqn#member(params)` | `name` as `[ns.]Outer.Inner.member`, no package, no parameters | Strip the prefix, split by `kind`, resolve the type by simple name among the file's declarations in the index |
| `file` repo-relative | Relative to `scopePath` | Prefix the module's scope |
| Flags {`note`, `evidence`} | {`note`, `at`}, evidence inside the note | Already scans the note. Use `at` as the flag's time |
| Findings: `symbol`, evidence {`file`, `line`}, ids like `F-polymon-0001` | No `symbol`, evidence strings with `/` for repo paths and ranges `a-b`, ids `F-[0-9a-f]{6,12}` | Parse strings and ranges, derive symbols from evidence lines, staleness from each finding's own `sourceHash` |
| `deps.json` `dependencies` | `outbound[].targetAi`, `inbound`, `internal` | Read `outbound` |
| `surfaces.json` `surfaces[]` | `entries[]`, files relative to `scopePath` | Read `entries`. SurfaceCheck sees no overlay surface today |
| `overlay_finding` kinds `performance`, `maintainability`, `docs` | `perf`, `debt`, `drift`, others. `findings import` rejects the whole file on one unknown kind | Change the MCP contract to the overlay's eight kinds |
| `overlay_flag.symbol` is a Skeptic id | `overlay flag` takes the entry `name`, refusing an ambiguous bare name | WF-6 maps the id to the joined entry's full `name` |
| Evidence for `findings import` | Module-relative, or repo-relative with a leading `/` | Write `/`-prefixed repo paths |

`fixtures/overlay` should be rebuilt in the real shape (module directories, `status`, `scope`, `name`, `entries`, real id format), still synthetic over minispring, as part of phase 0 below.

## 2. What Skeptic needs from overlays

- **Reader:** a deterministic join from an entry to one symbol id, with overloads told apart, and staleness per entry against a viewed commit, cheap enough for every hover. It also needs `moduleOf` that agrees with the CLI's notion of module.
- **M4 plan and signals (ANA-2, ANA-3, WF-5):** contract and logic per changed symbol for unit bundles, open findings on impacted symbols as a signal, module flags (`criticalPath`, `isPublicApi`) as risk weights, and surfaces for IDX-2's SurfaceCheck.
- **Explain and Flow (explain-mode §7, UI-5):** named flows that start at an IDX-2 entry point and list symbol ids in call order, so a call tree can be built without guessing, with freshness per flow.
- **Proposals (OVL-2):** a validation target that matches what the CLI will check (the checkout head), symbol references the CLI accepts, a finding vocabulary the import accepts, and stable ids to point at existing findings and flows.
- **Apply (WF-6):** the existing `learn`, `flow`, `flag`, `findings import`, `push` and `g_commit` sequence. It already works, provided the module and symbol arguments are the overlay's.

## 3. Proposed changes to the format and the builder

All changes are additive keys in the existing files, read by both sides as optional. The builder's tools ignore unknown keys today, except `findings import` (`ROW_KEYS`) and `partial append` (record keys), which need one line each.

### P1. Symbol ids on entries

- **Problem:** names carry no package and no parameters, so the join is a guess and overloads are always ambiguous.
- **Change:** an optional `id` per entry and per `members[]` item, in DESIGN §9.3 form (`io.x.FooService#bar(io.x.Baz)`). Java only. Other languages keep the name join.
- **How ids get written:** Skeptic computes them, the builder stores them. Skeptic writes a mapping file for a commit, `{module, name, file} → candidate ids`, from its index at the module's `sourceHash` (a read-only `GET /api/overlay/ids?module=` or a file in `~/.skeptic`). A new builder command `overlay ids <repo> --from <file>` writes `id` where there is exactly one candidate and lists the rest for the user. `pass run` calls it after close-out, and `partial append` accepts `id` on `symbol` records. An entry about every overload gets `ids[]`.
- **Compatibility:** the name stays the human key and the CLI's argument. Readers without ids fall back to the name join.
- **Cost to the user:** one builder command (about 100 lines) and a one-off backfill. About 306 Java method entries, of which only overloaded ones need a choice.

### P2. One recorded commit per module

- **Problem:** OVL-1 guessed a majority vote.
- **Change:** none to the format. `status.sourceHash` per module already exists and close-out keeps it honest. Lint should require it on every module (the root currently also has a top-level copy).
- **Cost:** nil.

### P3. Review time and provenance per entry

- **Problem:** staleness is per file. A module closed at commit C vouches that unchanged spans still hold, but Skeptic cannot tell an entry rewritten at C from one last read months earlier, nor who wrote it.
- **Change:** an optional `rev` {`at`: sha, `by`: pass or session, `kind`: `written` | `confirmed`} per entry, stamped by `partial merge` for `symbol` and `correction` records and by `unchanged` records as `confirmed`. Backfill: the module's `sourceHash` with `kind: confirmed`, which is what close-out already asserts.
- **Skeptic use:** an entry is stale when its symbol's span changed between `rev.at` and the viewed commit (span diff, as `changed.py` does), not when anything else in the file changed.
- **Cost:** a few lines in `partials.py`, one backfill run.

### P4. Flows as symbol-id paths from an entry point

This answers the coordinator's four points for Explain.

**(a) Today.** Two flows exist, neither in Java. The shape is an ordered list of files with a free-text symbol and a note, keyed by question. Nothing says where a path starts, whether consecutive steps call each other, or at which commit it was true. They are close to an entry-point-to-symbol path only in being ordered. Skeptic would have to guess the symbol from text, the entry point from the first step, and the edges from nothing.

**(b) Format.** A new `flows.json` per module (keeping `meta.json` for status, since `learn` and `flow` both rewrite it today), owned by the module of the entry point:

```json
{"$schema": ".../flows.v1.json", "version": "1", "scopePath": "polymon/handlers",
 "flows": [{
   "id": "FL-3f2a9c",
   "name": "Save an experiment",
   "description": "<one or two sentences, up to 300 characters>",
   "question": "how is an experiment saved?",
   "entry": {"kind": "GRAPHQL_MUTATION", "id": "io.x.Fetchers#save(...)", "display": "GraphQL mutation saveExperiment"},
   "steps": [
     {"id": "io.x.ExperimentService#save(io.x.Experiment)", "file": "/polymon/handlers/x/ExperimentService.java",
      "edge": "call", "note": "<up to 200 characters>"},
     {"id": "io.x.ExperimentDao#save(io.x.Experiment)", "file": "/polymon/model/dao/ExperimentDao.java", "edge": "dispatch"}
   ],
   "at": "<sha the path was verified at>",
   "by": {"kind": "user | agent | skeptic", "session": "...", "pass": "...", "at": "<time>"},
   "checked": {"at": "<sha>", "result": "fresh | changed | broken"}}]}
```

- `id` is sha1 over module and entry id plus step ids, so a proposal and a story can cite it. `name` is required, `question` optional (it keeps `find` working).
- `entry.kind` is IDX-2's `EntryPointKind`, `entry.id` the symbol the entry point names. `steps` follow from it in call order. `edge` says how step *i* reaches step *i+1*: `call`, `dispatch` (an override), `ref` (a method reference or lambda), `via` (a wrapper, named in an optional `via` id) or `skip` (calls folded on purpose). Steps may cross modules, so `file` is repo-relative with a leading `/`.
- **A tree** is the union of a module's flows with the same `entry.id`, merged on their common prefix. Branches come from flows that diverge, so no flow needs a tree syntax.
- **Builder:** `overlay flow` gains `--entry`, `--name` and `--id-steps`, and writes v1 when given ids. The old `file[:symbol][:note]` form still works and writes a flow without ids. A repeated question or id is refused unless `--replace`, ending today's silent replacement.

**(c) Staleness.** For a viewed commit, Skeptic checks each flow against its index:
- **broken:** the entry point or a step id is gone, or an edge has no matching call, dispatch or reference edge at that confidence (a `name` edge confirms only a `name`-confidence claim).
- **changed:** all ids and edges hold, but a step's span changed since `at`.
- **fresh:** neither.

Broken steps are drawn dashed and labelled "the index can't confirm this step" (explain-mode §7). `checked` is Skeptic's record, written back only through a proposal, never silently. A refresh pass can re-verify flows cheaply with the same check, as `changed.py` does for entries.

**(d) Index paths missing from the overlay.** When ANA-2's story for an entry point in an overlaid module has no overlay flow with that `entry.id` covering its steps, the tree shows it "not in the overlay", and Skeptic offers "Record this path" on it. The proposal is built from the path at the overlay commit (the base side), so every id and edge validates there. A path that exists only at the head, through new code, waits until the PR has merged and the overlay has caught up. Skeptic never files these automatically: one click per path, at most a few per PR, with `name` defaulting to the entry's display name and `description` left for the user. A proposal duplicating an existing flow id is refused, and one sharing the entry with different steps offers "add as a branch" or "replace".

- **Migration:** move the two existing flows into `flows.json` with no ids. The reader accepts both places during the change.
- **Cost:** about 150 lines in `find.py` and a schema file. The flows themselves are new work, which Skeptic's proposals mostly produce.

### P5. Findings: symbol ids and one vocabulary

- **Problem:** findings are already stable (`F-` ids, per-module refs), but they carry no symbol, so "no duplicate on the same symbol" needs a guess, and Skeptic's kinds differ.
- **Change:** an optional `symbols[]` of ids, accepted by `findings import` (`ROW_KEYS`) and written by Skeptic on import. Old findings get them from a backfill over their evidence lines at each finding's own `sourceHash`. Skeptic adopts the overlay's eight kinds in its MCP contract.
- **Cost:** one line in `findings.py`. The backfill is Skeptic's.

### P6. Flags with structured evidence and an id

- **Problem:** the flag's evidence is inside the note, and a flag has no author or id to cite.
- **Change:** optional `evidence` (the `file:line` the CLI already insists on, extracted at write), `by` {`kind`, `session`} and `id` (`FG-` hash of entry name and note). `overlay flag` accepts `--id <symbol id>` once P1 exists.
- **Cost:** a few lines in `find.py`.

**Not proposed.** Rewriting `index.json` around ids, a repo-level manifest (walking for `meta.json` works), or Skeptic writing contract and logic. `call-graph.json`, `tracking.yaml` and `global-index.yaml` stay as they are and Skeptic ignores them, except the questions.

## 4. A call graph both sides can navigate

The user's idea: the overlay, or its construction, provides a call graph Skeptic can navigate.

### 4.1 How the builder finds calls today

- **GitNexus**, a tree-sitter code graph with name-based, approximate call resolution (DESIGN §1.6), indexed at one commit with `npx gitnexus analyze --index-only --force`. `changed.py`, `reconcile.py`, `closeout.py` and `find.py` query it through Cypher for declaration spans and fan-in. Agents use its MCP tools (`context`, `impact`, `trace`) live while writing prose.
- **`call-graph.json`**, generated from GitNexus by `gen_call_graph.py`, exists for three netspring modules only. `polymon`'s is 12 MB, at `38e690851d` (2026-09-30), five refreshes behind. Methods are keyed `Class.method` with a parameter count but no parameter types, and callees are listed by bare name (`executeAsync`). The generator says itself that GitNexus resolves supertypes for about 11% of Java types and keeps no modifiers. An earlier JavaParser-based v1 was dropped because it could not be refreshed.
- **AI reading** the source writes the meaning: contracts, logic, the two flows. **git diff** scopes the work. No javac, JDT or IDE is involved anywhere in the builder.

So the builder's edges are approximate and usually stale, and nothing in the overlay is a call graph Skeptic could trust over its own.

### 4.2 Options

| | A. Builder emits a graph per module and commit | B. Skeptic exports its graph, the builder adds meaning | C. One shared versioned format, both produce and read |
|---|---|---|---|
| **Accuracy** | GitNexus: name-based calls, overloads merged, no dispatch expansion, lambdas and method references mostly lost, about 11% of supertypes | JDT with bindings: 99.7% strict resolution on netspring, exact overloads, override dispatch, lambdas, method references, factory fetchers and wrappers (§9.4) | As good as the weaker producer for any edge it writes, unless edges carry their source and confidence |
| **Freshness** | One commit per refresh, weeks behind master. A PR needs base and head, which the overlay never has | Any commit on demand, about 16 s for netspring, base and head exactly | Each producer's own freshness, with two snapshots to reconcile |
| **Cost to the user** | Keep GitNexus indexed and the generator alive, 12 MB files in `repo-overlays` per refresh | None new: Skeptic runs anyway. The builder reads an export when it wants edges | Design and maintain a schema across a Python and a Java codebase, migrate both |
| **No overlay for a module** | No graph there, navigation has holes | Unaffected: Skeptic indexes every `.java` file whatever the overlay covers | Holes where only the builder produces |
| **Duplicated effort** | Two call graphs of the same code, Skeptic's better | None: one graph, one curated layer | Two producers of the same edges, by design |

C sounds tidy, but it is B plus a second, worse producer of the same edges. The only edges GitNexus has that Skeptic lacks are for non-Java code, which DESIGN §9.7 leaves to Phase 5.

### 4.3 Recommendation: B

- **Edges come from Skeptic's index.** It is exact at the commits a PR needs and costs nothing extra. Skeptic offers a read-only export for one commit and module scope: declarations by symbol id with spans, and edges with kind and confidence (`resolved`, `dispatch`, `name`) and `via`. It is a JSON Lines file or a `GET /api/code/{sha}/graph?scope=` answer, never committed to `repo-overlays`.
- **Meaning comes from the overlay.** Contracts and logic, flow names, descriptions and boundaries, which wrappers are cross-cutting and why, questions, flags and findings. That is what the overlay alone can supply and what agents are paid to write.
- **The builder consumes the export** where it uses GitNexus for Java today: `changed.py` spans, fan-in ordering, `overlay ids` (P1), and flow checks (P4 (c)). GitNexus stays for TypeScript, Python and Go until Skeptic covers them. `call-graph.json` is retired for Java modules (and regenerated or dropped for the rest, the user's choice), since it is stale and nothing in Skeptic reads it.
- **Format:** the export uses DESIGN §9.3 ids and IDX-2's edge kinds, so P1 and P4 refer to the same ids. If a shared, versioned format is ever wanted, it is the export's schema with Skeptic as the only Java producer, which is C without the duplicate.

Plainly: **Skeptic's index is the source of truth for edges, at every commit. The overlay is the source of truth for meaning, at its recorded commits.** Where they disagree on an edge, the index wins and the overlay entry is flagged. Where the overlay names a flow the index can't confirm, the flow is marked broken, not the index.

## 5. What Skeptic changes, and in what order

| Proposal | Reader (OVL-1 follow-up) | OVL-2 validators | WF-6 apply |
|---|---|---|---|
| §4 graph export | None | None | None. The app serves `GET /api/code/{sha}/graph?scope=` for the builder |
| §1.7 fixes | Module walk, `status.*`, `name` and `scopePath` handling, `entries`, `outbound`, string evidence | Module = directory. Validate CLI writes at the checkout head | Pass the directory as `<module>`, the entry `name` to `flag`, `/` paths to import |
| P1 ids | Join on `id` first (`JoinKind.ID`, never ambiguous), then the name join | Flag: resolve the id to one entry or refuse | Serve the id map. `flag --id` when available |
| P3 `rev` | Span staleness from `rev.at`, file staleness as fallback | None | None |
| P4 flows | Read `flows.json` and `meta.json` flows. A `FlowCheck` (fresh, changed, broken) for ANA-2's `Plan.stories` | Flow: ids resolve, edges confirmed at the overlay commit, no duplicate id, replace or branch only by choice | `overlay flow` with the new arguments, `--replace` only after the user chose it |
| P5 findings | `symbols[]` first, evidence lines as fallback | Duplicate check by symbol id, kinds in the overlay's vocabulary | `symbols` on import rows |
| P6 flags | `evidence` key, `id` | Duplicate flag by id | None |

DESIGN §10's flow rule "no step is in code the PR changes" should become "every step and edge holds at the overlay commit". Symbol ids survive body edits, and impacted flows pass through changed code by definition.

**Phases, each shippable on its own:**

0. **Skeptic reads reality (no format change).** OVL-1 follow-up with the §1.7 fixes and a rebuilt `fixtures/overlay`, plus the MCP kinds change. Before OVL-2 starts. Afterwards the name join works on real entries, still ambiguous on overloads.
1. **Builder, additive.** Skeptic's graph export (§4) first, then the `ids` command, `rev` stamping, `ROW_KEYS` `symbols`, flag `evidence`, `flows.json` with `overlay flow` v1 arguments. Old readers and old files keep working. The user runs the backfills once, at the next refresh.
2. **Skeptic uses the new keys.** Id join, span staleness, `FlowCheck`, OVL-2 flow and flag validators on ids, WF-6 passing ids. Name join stays as the fallback.
3. **Tighten.** Lint in the builder warns on a Java entry without `id` and a flow without `entry`. Skeptic reports such entries in `OverlayStatus` rather than failing.

Nothing breaks mid-way: every phase reads the previous phase's files, and the builder never requires a key Skeptic hasn't started writing.

## 6. Open questions for the user

1. **Where ids come from.** Skeptic exports a mapping and the builder writes it (recommended), or the builder computes ids itself from GitNexus, whose ids differ from Skeptic's and lose overloads?
2. **Where flows live.** A new `flows.json` per module (recommended), or keep `meta.json` `flows`?
3. **Which tree Skeptic reads.** The checkout (recommended, since CLI writes land there and proposals validate against its head), or the committed `repo-overlays` HEAD, which is a cleaner snapshot but misses applied-not-pushed changes and in-progress passes? Either way Skeptic ignores `index.<p>.json` and journals.
4. **Flow proposals from the index.** Only on the user's click (recommended), or also suggested in the Overlay screen after each analysis, capped per PR?
5. **Re-verifying flows in a pass.** Add the fresh, changed, broken check to `overlay changed` so refresh agents see broken flows (recommended), or leave flows to Skeptic?
6. **Finding kinds.** Adopt the overlay's eight kinds in Skeptic's contract (recommended), or map Skeptic's five onto them at import?
7. **`global-index.yaml`.** Leave the two hand-written files alone and read only their questions (recommended), or retire them into the modules' `meta.json`?
8. **Call graph (§4).** Skeptic's index as the only Java edge source, with the builder reading its export (B, recommended), or keep GitNexus `call-graph.json` beside it (A or C)? If B, retire `call-graph.json` for every module or only for Java ones?

## Decisions (user, 2026-12-11)

- **P1 to P6:** accepted in full, with the recommendations to questions 1 to 7. Skeptic computes ids and the builder writes them. Flows go in `flows.json`. Skeptic reads the checkout. Flow proposals from the index need a user click. `overlay changed` re-checks flows. Skeptic adopts the overlay's eight finding kinds. The two `global-index.yaml` files stay as they are.
- **Call graph (Q8): option B.** Skeptic's index is the source of truth for edges, and the overlay carries the meaning. The GitNexus-derived `call-graph.json` is retired, but the overlay tooling must still provide a call graph properly. The builder generates `call-graph.json` from Skeptic's export for Java modules, so existing consumers keep working with correct edges. Non-Java modules keep GitNexus as their source until Skeptic indexes them.
- **Builder changes:** made by an agent on a local branch of `repo-overlays`, never pushed. The user reviews and merges.
- **DESIGN §10's flow rule:** now "every step and edge holds at the overlay commit".
