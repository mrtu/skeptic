# Skeptic - plan

> Superseded by `DESIGN.md` (2026-12-04). Kept for history only.

A local app for reviewing netspring PRs. It shows the PR diff the way GitHub does, lets you navigate the code at the PR's head and base like an IDE (callers, callees, definitions, docs), and places every review finding on the lines it is about, together with the flow that reaches those lines from the application's entry points.

An AI engine raises findings and hints the way `/code-review` does. It runs on top of a deterministic analysis that does everything that doesn't need judgement.

## Goals

1. Understand a PR fast: what changed, in which flows, reached from which entry points (GraphQL fields, REST routes, Opal tools, scheduled jobs).
2. Understand each finding: where it is, how execution gets there, which use cases it affects, and how sure the engine is.
3. Navigate freely: any file at head or base, go to definition, callers, callees, overrides, docs and signatures from a right-click menu, with a back/forward trail.
4. Automate the mechanical part of a review and spend AI only on judgement.
5. Stay compatible with `/code-review`: same standards, same permanent finding IDs and dispositions, same review file in `_investigations/pr-analysis/`.

## Non-goals

- Posting to GitHub. Skeptic never writes comments, reviews or approvals. It can copy a finding as Markdown for you to paste.
- Repos other than netspring in v1. The design keeps the repo a parameter.
- Editing code. Navigation is read-only.
- Replacing CI. Bazel-backed checks run only when a build worktree is configured.

## A review, end to end

1. Open a PR from the queue (review requested from you) or by number.
2. Stages 1-6 run in seconds to a minute: diff, index, changed symbols, impact, checks, review plan. No AI yet.
3. Read the plan: review units ordered by risk, each with its flow from entry points, signals and overlay notes.
4. Press Review. The AI works through the units top first. Findings and hints appear inline in the diff as they are submitted, each with its flow path.
5. Walk the findings: open the flow, follow callers and callees, check the verifier's verdict, accept, reject, edit, or ask a follow-up.
6. Export the review file. Re-review on a new head carries IDs forward and asks for a disposition per finding.

## Decisions

| Concern | Choice | Why |
|---|---|---|
| Shape | Same as splash: one Spring Boot process on `127.0.0.1:7779`, React SPA built into `static/`, launchd agent | Proven setup, one thing to run |
| Runtime | Java 25, Spring Boot 4.1, **JVM, not native** | The indexer is CPU and memory heavy and benefits from JIT. Eclipse JDT and the MCP SDK aren't worth the native-image hints. Start-up time doesn't matter here |
| Storage | SQLite (WAL, one connection), `JdbcClient`, Flyway | As splash |
| External data | Local `git`, `gh`, `linear` and `claude` CLIs through a `CliRunner`. No tokens stored | As splash. `gh` and `linear` logins are reused, `claude` reuses the Vertex set-up of `claude-optz` |
| Code checkout | Skeptic's own clone of netspring in its data directory, one worktree per indexed commit (LRU, capped) | Never touches your checkouts or their worktree list |
| Java code intelligence | Skeptic's own index, built with **Eclipse JDT Core** `ASTParser` with bindings, per commit, stored by blob SHA | Compiler-grade resolution of overloads, generics, lambdas and method references at the PR's own commit. GitNexus is approximate and pinned to one commit |
| Other code intelligence | Overlay `.ai/` (prose, entry points, surfaces, findings), GitNexus (optional fallback, and TypeScript until Phase 5), `git grep` | Each one labelled by source and confidence in the UI |
| AI engine | `claude -p` headless, `--output-format stream-json`, model `claude-opus-5-5`, Skeptic's own MCP server for navigation and for submitting findings | Reuses the Claude Code harness and the Vertex login. Findings arrive as validated tool calls, not free text |
| Review standards | Read from `~/.claude-optz/skills/code-review/` (`SKILL.md`, `references/`, `scripts/`) at run time | One source of truth with `/code-review` |
| Frontend | Vite, React, TypeScript, TanStack Query and Router, Monaco editor, React Flow (`@xyflow/react`) with ELK layout, Vitest, oxlint, prettier, yarn v1 | Monaco gives the diff, hover, definition, peek views and context menus. React Flow draws call chains |

## Architecture

```
┌──────────────────────────── skeptic (JVM, 127.0.0.1:7779) ─────────────────────────────┐
│                                                                                        │
│  React SPA ──► REST + SSE API ──► Review pipeline ──► AI runner ──► claude -p (Vertex) │
│                      │                  │                                │             │
│                      │                  ▼                                ▼             │
│                      │          Code intelligence ◄─────────────── MCP server (/mcp)   │
│                      │          ├─ Java index (JDT, by blob SHA)                       │
│                      │          ├─ Overlay reader (.ai/)                               │
│                      │          ├─ GitNexus client (optional)                          │
│                      │          └─ git grep                                            │
│                      ▼                  │                                              │
│                SQLite (WAL) ◄───────────┘                                              │
│                                                                                        │
│  CliRunner ──► git (own clone, worktrees) · gh · linear · code-review scripts          │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

The MCP server exposes the same code intelligence the UI uses. The agent and you navigate the same graph, and a finding's flow path is made of symbol ids the UI can open.

## The review algorithm

A review run is a pipeline of stages for one PR at one head SHA. Each stage writes its result to SQLite, so the UI shows partial results, a failed stage can be retried alone, and a re-review reuses what didn't change. Stages 1-6 are deterministic. AI is confined to stages 7-8 and to hints you ask for.

| # | Stage | Kind | Produces |
|---|---|---|---|
| 1 | Ingest | deterministic | PR metadata, stack, CI, existing GitHub threads, Linear issues, merge-base, commits. From `pr_context.sh --json --linear` plus `gh pr view --json files` |
| 2 | Index | deterministic | Java index for base and head, incremental (only blobs not indexed before) |
| 3 | Changes | deterministic | Diff with GitHub's three-dot semantics and rename detection. Hunks mapped to the symbols that enclose them at base and head |
| 4 | Impact | deterministic | Per changed symbol: callers up to entry points, callees, overrides, tests that reach it, call-graph diff, overlay context |
| 5 | Checks | deterministic | Findings that need no judgement, and signals that do |
| 6 | Plan | deterministic | Review units ordered by risk, each with a context bundle |
| 7 | AI review | AI | Findings and hints per unit, submitted through MCP |
| 8 | Verify | deterministic + AI | Anchors checked, duplicates merged, Blockers and Warnings challenged by a second agent |
| 9 | Your pass | human | Accept, reject, edit, add, ask. Dispositions |
| 10 | Export | deterministic | Review file in the `/code-review` format, linted with `review_lint.py` |

### 3. Changes

Change kinds per symbol: `added`, `removed`, `body`, `signature`, `visibility`, `annotations`, `moved`, `renamed`. Base and head symbols are matched by FQN and parameter types, then by body similarity to catch renames.

Non-Java files are classified by layer from path rules (`firewatch`, `opal-config`, `graphql-schema`, `migration`, `bazel`, `config`, `generated`, `test`, `docs`), so the plan knows which `references/*.md` standards apply.

### 4. Impact

- **Callers**: transitive, breadth first, stopping at entry points or at depth 8 (configurable). Calls through an interface or superclass method count, marked "via `Iface.method`".
- **Entry points**: GraphQL fields and REST routes from overlay `surfaces.json`, plus annotations the indexer finds (`@Scheduled`, `@*Mapping`, `@KafkaListener`, `@EventListener`, Opal tool controllers), plus `main` methods and tests. Each has a kind and a readable name, such as "GraphQL mutation `updateExperiment`".
- **Paths**: up to k shortest paths from each reachable entry point to the changed symbol (k = 3 by default). The flow view draws these.
- **Call-graph diff**: edges at head and not at base, and the reverse. "`ExperimentService.update` now calls `DaoRepo.save`" is often the most useful single line in a review.
- **Tests**: test methods that reach the changed symbol, and whether any of them changed in the PR.
- **Overlay**: contract and logic of each changed symbol, module flags, open overlay findings on touched files, and whether the overlay entry is stale (`[file changed since review]`).

### 5. Checks

Two outputs. **Findings** are certain enough to raise without AI (source `rule`). **Signals** are reasons to look, handed to the AI with the unit and shown to you.

Existing `/code-review` scripts, run as they are with `--json`:

| Script | Needs | Gives |
|---|---|---|
| `pr_context.sh` | gh | Stage 1 |
| `rebase_check.sh` | gh, git | Re-reviews: `REBASE_ONLY` carries findings forward |
| `spellcheck_diff.sh` | typos | Warnings on added lines, locale mixing |
| `test_targets.sh` | Bazel worktree | Blocker: new test no target runs |
| `generated_freshness.sh` | Bazel worktree | Blocker: generated artefact stale |
| `fragment_consumers.sh` | git | Opal fragment consumers, as signals |
| `measure_key_terms.py` | python3 | Opal tool measurements table |

Native rules on the index, applied to added or changed lines only:

- **Findings**: `TODO`/`FIXME` without a ticket, `@Disabled`/`@Ignore` added, a test deleted together with the code it covered, an applied Flyway migration edited, a removed public method still referenced, an empty catch block.
- **Signals**: new entry point (check authorisation), `catch (Exception | Throwable)`, outbound call with no timeout nearby, query or HTTP call inside a loop, DAO access without an org or app id argument (tenant scope), new config key, new dependency, GraphQL field removed or retyped, changed symbol no test reaches, high fan-in symbol changed.

The list grows from use. A finding you raise by hand that a rule could have found is a candidate rule.

### 6. Plan

A review unit is one changed symbol, or a group such as a new class, with its context bundle: hunks, enclosing code at head, callers and paths, callees, call-graph diff, tests, signals, overlay notes and the standards that apply. Units are ordered by risk:

```
risk = layer weight (migration, auth, persistence, query pipeline weigh most)
     + log(callers) + entry points reached
     + signal weights
     + no test reaches it
     - test-only or docs-only change
```

The plan is what you walk through in the UI and what the AI spends its budget on, top first. Trivial units (renames with no behaviour change, generated files) are grouped and marked "skim".

### 7. AI review

One `claude -p` run per review. A lead agent reads the plan and works through the units top first with Skeptic's MCP tools. Above a size threshold the run fans out: one sub-run per group of units, in parallel (3 by default), then a consolidation run.

The prompt is built from:

- `SKILL.md`'s review process, discipline and severity rules, and the `references/*.md` files for the layers the PR touches. They're read from disk, so changes to the skill flow in.
- PR metadata, Linear context and the plan. Context bundles are MCP resources, so the agent pulls what it needs rather than getting everything up front.
- The instruction to submit each finding through `submit_finding` with an anchor and a flow path, and each hint through `submit_hint`.

MCP tools, served by Skeptic and scoped to the run's PR and commits by a per-run token:

| Tool | Returns |
|---|---|
| `source(path, side, from, to)` | Lines at head or base |
| `symbol(query)`, `definition(path, line, col)` | Symbol id, signature, Javadoc, location |
| `callers(symbol, depth)`, `callees(symbol)`, `overrides(symbol)` | Call sites with `file:line` |
| `paths_to_entry_points(symbol)` | Entry-point paths |
| `call_graph_diff(symbol)` | Edges added and removed |
| `overlay(symbol or module)` | Contract, logic, flags, overlay findings |
| `grep(pattern, side)` | `git grep` at the commit |
| `plan()`, `unit(id)` | The review plan, one context bundle |
| `submit_finding(...)` | Validates, stores and streams to the UI. Errors when the anchor doesn't exist or the quoted text doesn't match, so the model corrects it |
| `submit_hint(...)` | The same, for hints |
| `mark_not_verified(what, why)` | Feeds the review's "Not verified" section |

Built-in tools are limited to `Read`, `Grep` and `Glob` on the head worktree (`--tools`, `--add-dir`, `--strict-mcp-config`). No Bash, no writes, no network. The final message is a JSON summary (`--json-schema`): summary, Linear context, rollout, verdict.

Runner details:

- Same environment as `claude-optz` (`CLAUDE_CONFIG_DIR`, `CLAUDE_CODE_USE_VERTEX`, `ANTHROPIC_VERTEX_PROJECT_ID`, `CLOUD_ML_REGION`), configurable. A dedicated `--settings` file, so your personal hooks and plugins don't fire in Skeptic's runs.
- `--model claude-opus-5-5`, with `--effort xhigh` for the review, `high` for verification and `low` for quick hints. Configurable per stage. Opus 5.5 defaults to `medium`, so effort is always passed explicitly.
- `stream-json` events are parsed and pushed to the UI over SSE: which files the agent opened, which tools it called. The trace is kept with the run, so you can see what a finding rests on and what was never looked at.
- The session id is stored per run. A follow-up question about a finding resumes the session that raised it (`--resume`).
- Cost, tokens, turns and duration from the result event are stored per run.

**Finding shape** (matches the review file):

```
id           18287-W3, assigned by Skeptic, never by the model. Permanent-id rules enforced in code
severity     B | W | S | N
title, what, failure, rule
anchors      [{commit, path, side, startLine, endLine, quoted}], primary first, then evidence
flow         [{symbolId, path, line, note}], entry point → … → defect
introduced   introduced | pre-existing
source       rule | ai | human
verdict      CONFIRMED | PLAUSIBLE | REJECTED (stage 8)
confidence   high | medium | low
```

**Hints** are lighter than findings. They point your attention somewhere instead of claiming a defect:

| Kind | Example |
|---|---|
| `intent` | What this unit is trying to do, from the PR body, Linear and the code |
| `risk` | What could break, and where |
| `question` | "Is the org id carried into `EntityDao.list` here?" |
| `use-case` | Which product flows reach this, in domain terms, from overlay prose and `_docs` |
| `test-gap` | A scenario no test covers |

### 8. Verify

- Anchors re-checked against head. The quoted text must match, and the line must be inside the diff unless the finding is marked pre-existing.
- Duplicates merged. One defect at several sites becomes one finding with several anchors, as `SKILL.md` asks.
- Each Blocker and Warning goes to a verifier run told to disprove it, with the same MCP tools. It returns CONFIRMED, PLAUSIBLE or REJECTED with its reasoning. REJECTED findings are kept but hidden by default.

### 9. Your pass

You accept, reject (recorded as Voided, with your reason), change severity or text, or add findings anywhere in the code. Every action is recorded. "Ask" on a line, symbol or finding runs a short hint session.

### 10. Export and re-review

- **Export** writes `{ISSUE}_pr_{N}_review.md` in the exact `/code-review` format and runs `review_lint.py` on it. A file that fails isn't written. SQLite is the source of truth and the file is a rendering of it.
- **Import** parses existing review files, so their findings show up anchored in the diff, and a re-review continues their IDs. This works before any AI is wired in, and is the first useful milestone.
- **Re-review** on a new head runs `rebase_check.sh` first. `REBASE_ONLY` carries everything forward. Otherwise anchors are re-mapped through the diff between the old and new head, and every prior finding needs a disposition (Open, Fixed, Not relevant, Voided, Regressed) before export. The AI proposes them, you confirm.

## Code intelligence

### Java index

- **Input**: a worktree at the commit. Source roots come from Bazel `BUILD` files (`srcs` of the Java library rules), falling back to the package directory convention. Library jars come from Bazel's external Maven repository when present (`bazel info output_base`), so calls on Spring, Guava and the JDK resolve. Missing jars degrade resolution, they don't fail it.
- **Parse**: JDT `ASTParser` with `setResolveBindings(true)` and `setBindingsRecovery(true)`, `createASTs` in batches.
- **Extract per file**: declarations (types, methods, constructors, fields) with ranges, modifiers, annotations, signature and Javadoc. References (calls, constructor calls, method references, field access, type uses) with the resolved target and the enclosing method. Overrides and implementations.
- **Store by blob SHA**: a file's rows are shared by every commit with the same blob. A commit is a `commit → path → blob` table filled from `git ls-tree -r`. Indexing a PR head after master parses only the files the PR changed, plus files whose resolution could change: those that mention a changed type's simple name (text prefilter, then re-resolved).
- **Symbol id**: the JDT binding key normalised to `fqn#method(paramTypes)`. Stable across commits while the signature is unchanged, which lets a finding's flow survive a rebase.
- **Budget**: measured in Phase 0. Target: a full index of netspring (about 1,900 Java files) in under 3 minutes and 4 GB, an incremental PR head in under 20 seconds.

### Overlay

`OverlayReader` loads `**/.ai/{index,meta,surfaces,findings,deps}.json` and `global-index.yaml` from `_repo_overlays/netspring`, reloads them when they change, and joins overlay symbols to index symbols by module `scopePath`, `file` and `name`. This is a program parsing JSON, so the "never read `index.json`" rule for agents doesn't apply. Agents get overlay content through the `overlay` MCP tool, trimmed to the symbol.

The UI shows contract and logic in the hover card and symbol panel, the module's entry-point questions, open overlay findings as gutter markers, and staleness ("reviewed at `38e690`, file changed since").

Write-back is explicit and comes later: "Record in overlay" on a verified flow or a confirmed finding runs `overlay flow` or `overlay finding` after you confirm.

### GitNexus (optional)

When `gitnexus serve` is running, Skeptic uses its Cypher endpoint for TypeScript symbols and calls until Phase 5, for Process (execution flow) nodes as extra entry-point hints, and as a fallback where JDT couldn't resolve a call. Edges from GitNexus are drawn dashed and labelled "approximate, indexed at `<commit>`".

### Beyond Java

Until Phase 5: syntax highlighting, text search, GitNexus when available. GraphQL schema fields link to their handler methods through `surfaces.json`. Phase 5 adds TypeScript through a small Node sidecar running the TypeScript language service over firewatch's `tsconfig`, so a firewatch operation → GraphQL field → Java handler reads as one flow.

## Frontend

### Screens

- **Queue**: PRs requesting your review (same query as splash), recent runs, and a box for a PR number or URL.
- **PR workspace**: the main screen, below.
- **Code**: any file at any indexed commit, with the same viewer and menu. Opened from the workspace or by URL (`/code/<sha>/<path>#L120`).
- **Runs**: run history, stage timings, cost, agent trace.

### PR workspace

```
┌───────────────┬──────────────────────────────────────────┬─────────────────────────┐
│ Plan          │ Diff (all files, stacked like GitHub)    │ [Flow] [Symbol]         │
│  ▸ unit 1  ●B │  ExperimentService.java        ☐ viewed  │ [Finding] [Ask]         │
│  ▸ unit 2  ●W │  @@ -201,7 +201,12 @@                    │                         │
│  ▸ unit 3     │   ...                                    │  entry points → callers │
│ Files         │  +  dao.save(exp);                       │  → changed → callees,   │
│ Findings      │  ┌ 18287-W3 Missing org scope ─────────┐ │  findings on nodes      │
│  B1 W3 S2     │  │ what · failure · rule · flow ▸      │ │                         │
│ Signals       │  └─────────────────────────────────────┘ │  callers, callees,      │
│ Trail  ◂ ▸    │   ...                                    │  docs, overlay notes    │
└───────────────┴──────────────────────────────────────────┴─────────────────────────┘
```

- **Diff**: one Monaco `DiffEditor` per file, rendered lazily as you scroll, unchanged regions collapsed with "expand" as on GitHub, side by side or unified. Findings and hints sit inline under their lines as view zones, severity markers in the gutter, existing GitHub review threads inline and read-only. A file marked viewed stays viewed until its content changes.
- **Plan**: review units in risk order with their findings and hints, so starting at the top is the default way to review.
- **Flow**: React Flow graph of the selected unit or finding, left to right: entry points → callers → changed symbol → callees. Changed nodes coloured by change kind, finding badges on nodes, edges added and removed by the PR in green and red, approximate edges dashed. Click a node to open it, an edge to open the call site, expand a node to load more callers. For a finding, its flow path is highlighted and the entry points it reaches are listed as "affects".
- **Symbol**: signature, Javadoc, overlay contract and logic, callers, callees, overrides, tests that reach it.
- **Finding**: the finding in full, every anchor, the verifier's verdict and reasoning, the agent trace that produced it, and actions (accept, reject, change severity, copy as Markdown).
- **Ask**: a short conversation about the selection (line, symbol or finding), resuming the session that raised the finding.
- **Trail**: every navigation (definition, caller, node click) goes on a back/forward stack shown as breadcrumbs, so following a chain five calls deep never loses the diff.

### Context menu

Right-click any symbol, in the diff or the code view:

| Action | Shortcut |
|---|---|
| Go to definition | F12, ⌘-click |
| Peek definition | ⌥F12 |
| Docs and signature (Javadoc, overlay contract and logic) | hover, ⌘K ⌘I |
| Find callers, as a peek view, with "via interface" marks | ⇧F12 |
| Call hierarchy, incoming and outgoing | ⌥⇧H |
| Show callees | |
| Implementations and overrides | ⌘F12 |
| Trace to entry points (opens Flow) | |
| Compare with base | |
| Ask about this | |
| Add finding here | |

These are Monaco hover, definition, reference and action providers backed by the REST API, so peek views and the menu behave as in VS Code. Monaco is bundled, not loaded from a CDN.

## Data model

Sketch of `V1__init.sql`:

- `pr`: number, title, author, url, base ref, head SHA, merge-base, state, stack (JSON), Linear ids, fetched at.
- `review_run`: id, PR, head SHA, base SHA, skill version, status, current stage, model, cost, tokens, session id, started, finished.
- `stage_result`: run, stage, status, payload (JSON), error, duration.
- `changed_file`: run, path, old path, status, additions, deletions, layer, generated, viewed blob.
- `review_unit`: run, position, risk, symbols (JSON), bundle (JSON), state (to do, done, skimmed).
- `finding`: id (`18287-W3`), PR, letter, current severity, title, what, failure, rule, introduced, source, verdict, confidence, status, raised on, first run.
- `finding_anchor`: finding, commit, path, side, start, end, quoted text hash, role.
- `finding_flow`: finding, position, symbol id, path, line, note.
- `disposition`: finding, run, disposition, rationale, by (AI or you).
- `hint`: run, unit, anchor, kind, text, state.
- `agent_event`: run, sequence, type, payload (the stream-json trace).

Index tables, in a separate database file so review data stays small and easy to back up:

- `blob` (SHA, path, language, status, error), `commit_file` (commit, path, blob), `symbol` (blob, id, kind, name, FQN, signature, Javadoc, range, modifiers, annotations), `reference` (blob, from symbol, target id, kind, line, column), `override` (symbol, overridden), `entry_point` (commit, symbol, kind, name).

Expected size per distinct blob set: around 100k symbols and 1M references. Checked in Phase 0. Commits no open PR references are pruned.

## API

REST under `/api`, SSE for run progress and the agent trace, MCP at `/mcp` (per-run token, loopback only).

```
GET   /api/prs?filter=review-requested
POST  /api/prs/{n}/runs                       start a run (stages, effort)
GET   /api/runs/{id}
GET   /api/runs/{id}/events                   SSE
GET   /api/prs/{n}/files
GET   /api/prs/{n}/diff?path=
GET   /api/prs/{n}/units
GET   /api/prs/{n}/findings
POST  /api/prs/{n}/findings
PATCH /api/findings/{id}
GET   /api/code/{sha}/file?path=
GET   /api/code/{sha}/definition?path=&line=&col=
GET   /api/code/{sha}/hover?path=&line=&col=
GET   /api/code/{sha}/callers?symbol=&depth=
GET   /api/code/{sha}/callees?symbol=
GET   /api/code/{sha}/overrides?symbol=
GET   /api/code/{sha}/entry-paths?symbol=
GET   /api/code/{sha}/graph-diff?base=&symbol=
POST  /api/ask                                hint session, SSE
POST  /api/prs/{n}/export
```

## Layout

```
skeptic/
  .sdkmanrc  .nvmrc  settings.gradle.kts  gradlew
  backend/src/main/java/dev/joao/skeptic/
    config/    SkepticProperties, LoopbackOnlyFilter, DataDirEnvironmentPostProcessor
    cli/       CliRunner, CliCheck
    git/       RepoClone, Worktrees, DiffService, Blobs (cat-file --batch)
    github/    PullRequests, ReviewThreads
    linear/    LinearIssues
    index/     JavaIndexer (JDT), SourceRoots, ClasspathResolver, SymbolIds, EntryPoints, IndexRepository
    overlay/   OverlayReader, OverlayJoin
    gitnexus/  GitNexusClient
    graph/     CallGraph (callers, callees, paths, graph diff)
    review/    Pipeline, stage/*, RiskScorer, Rules, CodeReviewScripts, FindingIds, Dispositions
    ai/        ClaudeRunner, StreamJsonParser, PromptBuilder, McpServer, McpTools
    export/    ReviewMarkdownWriter, ReviewMarkdownParser, ReviewLint
    api/       controllers
    store/     repositories
  frontend/src/
    workspace/ PlanPane, DiffPane, ContextPane, FlowGraph, SymbolPanel, FindingPanel, AskPanel, Trail
    code/      CodeView, monacoProviders (hover, definition, references, actions)
    queue/  runs/
  docs/      PLAN.md, DEVELOPMENT.md
  ops/       dev.joao.skeptic.plist, install.sh
```

## Phases

Each phase ends with something usable on its own.

### Phase 0 - spikes

- [ ] JDT index of netspring master: time, memory, share of call sites resolved with and without library jars. Decides JDT against JavaParser.
- [ ] Monaco `DiffEditor` in Vite with view zones, `hideUnchangedRegions`, hover and definition providers. How 40 files on one page perform.
- [ ] `claude -p` launched from Spring with `--mcp-config` pointing at an HTTP MCP endpoint the app serves, `stream-json` parsed, on Vertex. Which MCP server library works with Boot 4.1 (the MCP Java SDK servlet transport or Spring AI's starter).
- [ ] Overlay join rate: share of overlay symbols matched to index symbols.

### Phase 1 - see a PR, no AI

- [ ] Skeleton as splash: Gradle, Flyway, SQLite, frontend built into `static/`, launchd.
- [ ] Own clone, `refs/review/<PR>`, ingest through `pr_context.sh --json`.
- [ ] Diff API and GitHub-like diff view: file tree, collapsed unchanged regions, viewed state, GitHub threads inline.
- [ ] Import review files from `pr-analysis/` (325 today): findings inline at their anchors, list by severity.

Usable: read a `/code-review` review in context, instead of jumping between the Markdown and GitHub.

### Phase 2 - navigate

- [ ] Java index (JDT), incremental by blob, worktree management.
- [ ] Code view for any file at head or base.
- [ ] Hover (signature, Javadoc, overlay), definition, callers, callees, overrides, call hierarchy, context menu, trail.

Usable: explore a PR's code as in IntelliJ, at the PR's own commit, without checking it out.

### Phase 3 - impact and flow

- [ ] Changed symbols with change kinds.
- [ ] Entry points (surfaces and annotations), paths, call-graph diff.
- [ ] Flow tab.
- [ ] Rules and code-review scripts as stage 5. Plan with risk order.

Usable: a deterministic review plan with signals and flows, at no AI cost.

### Phase 4 - AI engine

- [ ] MCP server and tools, per-run token.
- [ ] Claude runner, stream-json trace over SSE, cost tracking.
- [ ] AI review stage with `submit_finding` and `submit_hint`, fan-out for large PRs.
- [ ] Verify stage.
- [ ] Ask tab with session resume.
- [ ] Export through `review_lint.py`, re-review with dispositions.

Usable: Skeptic replaces running `/code-review` in a terminal.

### Phase 5 - breadth

- [ ] TypeScript sidecar, GraphQL glue, firewatch → handler flows.
- [ ] Overlay write-back, with confirmation.
- [ ] Rule suggestions from findings you add by hand.
- [ ] "Open in Skeptic" link on splash's Review requested rows.
- [ ] Keyboard map: `j`/`k` units, `n`/`p` findings, `a` accept, `x` reject, `v` viewed, `?` help.

## Risks

| Risk | Mitigation |
|---|---|
| JDT resolves poorly without the Bazel classpath | Phase 0 measures it. Jars from Bazel's output base. Unresolved calls fall back to GitNexus or name matching, drawn as approximate |
| Framework dispatch (Spring wiring, GraphQL resolvers by name, reflection) hides callers | Entry points from surfaces and annotations close most of the gap, and interface calls count through overrides. The UI says "no callers found" rather than implying dead code |
| AI findings anchored to the wrong line | Validated in `submit_finding`, quoted text must match, verifier pass |
| Cost and time per review | Budget follows the plan order, effort per stage, fan-out only above a size threshold, cost shown per run |
| Drift from `/code-review` | Standards read from the skill directory at run time, export linted by the skill's own linter |
| Index size | Blob-addressed deduplication, separate index database, pruning |
| Agents with repo access | Read-only built-in tools limited to the worktree, no Bash, no network, strict MCP config, dedicated settings |

## Open questions

1. Is Vertex usage for automated runs fine under the project `claude-optz` uses, or should Skeptic have its own project or budget?
2. Should stages 1-6 pre-compute in the background when a review is requested (as splash's collectors poll), with the AI stage on demand only? The plan assumes yes.
3. Should confirmed findings also go to the overlay findings log (`overlay finding`), or stay in Skeptic?
