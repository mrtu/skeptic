# Skeptic - implementation plan

Status: draft 1, 2026-12-04. Implements `docs/DESIGN.md` draft 2. Section references such as "DESIGN §7.4" point there.

The plan is built so that several agents (or people) can work at once with few conflicts:

- Modules communicate through small interfaces (ports) defined up front.
- Each work package owns a fixed set of paths.
- Every module can be built and tested alone against fakes.
- Milestones are vertical slices, so the system works end to end early and keeps working.

It assumes Claude Code agents in separate git worktrees, coordinated by one main session (the coordinator). It works the same for people.

---

## 1. Principles

1. **Contracts first.** Shared types, ports, the REST and MCP schemas, the replay format and the fixtures are written and reviewed before parallel work starts (gate G0). After G0, changing them is a deliberate, logged step (section 8.4).
2. **Ports and adapters.** Domain logic lives in plain Java modules that depend only on `core`. Processes, git, SQLite, JDT and HTTP sit behind ports. Spring Boot exists only in `app`.
3. **Modules as boundaries.** Gradle modules enforce what may depend on what. A module's `internal` package is private, checked by ArchUnit.
4. **Testable alone.** Every port has a fake and a shared contract test suite. No default test needs the network, `gh`, `claude`, Bazel or a netspring clone.
5. **Fixed ownership.** Each work package (WP) lists the paths it may edit. Shared files are designed out: per-module migrations, one wiring class per module, file-based frontend routes.
6. **Small WPs.** A WP fits in one to five agent sessions, has acceptance tests, and merges on its own. Anything bigger is split.
7. **Vertical slices.** Milestones follow the design's phases (DESIGN §19). M1, the headless review, comes first, because it carries the most risk.
8. **Main always works.** `master` is green after every merge. Unfinished user-visible features merge behind a flag.

---

## 2. Repository and modules

### 2.1 Layout

```
skeptic/
  settings.gradle.kts  gradle/libs.versions.toml  gradlew  .sdkmanrc  .nvmrc  CLAUDE.md
  build-logic/          convention plugins: skeptic.java-module, skeptic.spring-app, skeptic.testing
  modules/
    core/  cli/  git/  store/  reviewfile/  findings/  index/  graph/
    analyse/  overlay/  ai/  mcp/  jobs/  workflows/  app/
  frontend/
  contracts/            openapi.yaml, mcp-tools.json, claude-settings.schema.json, replay-format.md
  fixtures/             git/, review-files/, minispring/, gh/, stream-json/, overlay/, fake-claude/
  spikes/               throwaway spike code and reports, never a module
  bin/                  skeptic (CLI), check, check-ownership
  ops/                  launchd plist, install.sh
  docs/                 DESIGN.md, IMPLEMENTATION.md, DEVELOPMENT.md, WORK.md, wp/<ID>.md briefs
```

Gradle project paths are short (`:core`, `:ai`) with `projectDir` set to `modules/<name>`. Every module is listed in `settings.gradle.kts` from FND-1 onwards, so no WP edits it.

### 2.2 Modules

| Module | Responsibility | DESIGN | May depend on |
|---|---|---|---|
| `core` | Domain types, ports, ULIDs, errors. Test fixtures: fakes and contract suites | §12, §9.3 | JDK, JSpecify |
| `cli` | `ProcessRunner` implementation, `GitHubCli` and `LinearCli` (read-only verbs), pre-flight checks | §4, §14 | core |
| `git` | Object reads, refs, fetch, main and per-job clones, index checkouts, diff and hunks, line mapping | §6.1, §9.1 | core |
| `store` | SQLite data source (WAL, one connection), per-module Flyway runner, `TestDatabase` | §12 | core, spring-jdbc, Flyway, sqlite-jdbc |
| `reviewfile` | Review file model, parser, writer, editor operations, lint adapter | §1.1, §7.7-7.8 | core |
| `findings` | Finding store, merge of file and submissions, anchors, promotion, pending edits, export | §7.7-7.8 | core, store, reviewfile |
| `index` | JDT indexer, classpath, symbol IDs, references, overrides, entry points, `index.db` | §9.2-9.5 | core, store, JDT |
| `graph` | `CodeIntel`: definition, hover, callers, callees, overrides, paths, graph diff | §9.4 | core |
| `analyse` | Changes, impact, signals, risk, plan | §6.3-6.6 | core |
| `overlay` | Overlay reader, join, staleness, validators, proposals, apply | §9.6, §10 | core, store |
| `ai` | Replay recorder and shims, run directory, settings, addendum, stream parser, assertions, runner, canaries | §7.2-7.6 | core |
| `mcp` | MCP tool handlers and token scoping. The transport lives in `app` | §8 | core |
| `jobs` | Queue, executors, PR writer lock, stage results, states, recovery, cost cap, events | §5 | core, store |
| `workflows` | Job handlers that combine modules: sync, review, export, index, analyse, overlay-apply. PR snapshot store | §5.1, §6, §7 | all except app |
| `app` | Spring Boot wiring, configuration, filters, REST, SSE, MCP transport, poller | §11-13 | all |

Most modules depend only on `core`, so they can be built at the same time.

### 2.3 Package and code conventions

- Package root `dev.joao.skeptic.<module>`. Public API at the root, the rest under `.internal`. ArchUnit in `app` fails the build if any class reaches another module's `internal` package.
- `@NullMarked` (JSpecify) on every package. No nulls across module APIs. Use `Optional` for absent values.
- Records for values and DTOs. No setters. Lombok only for `@Slf4j`, `@RequiredArgsConstructor` and `@Builder`, as in splash.
- Modules expose plain classes with constructor injection. Only `app` uses Spring annotations, through one `@Configuration` class per module (`app/wiring/<Module>Wiring.java`).
- Expected failures are result types (`LintResult`, `ValidationResult`). Exceptions are for bugs and infrastructure faults.
- Time through an injected `java.time.Clock`. IDs through the `core` ULID generator.
- Job id in the SLF4J MDC for every log line written during a job.
- Process calls only through `ProcessRunner`, with argument arrays. No shell strings, no `~`.

### 2.4 Data ownership

Each module that stores data owns its tables, its Flyway location (`db/<module>`) and its own Flyway history table (`flyway_<module>`). `app` runs the module migrations in dependency order at start-up. Two WPs adding migrations at once can't collide. There are no foreign keys across owners, only IDs.

| Store | Owner | Tables (DESIGN §12) |
|---|---|---|
| `skeptic.db` | jobs | `job`, `job_event`, `stage_result`, `cost_ledger` |
| | workflows | `pr`, `pr_head`, `replay_call`, `changed_file`, `review_unit` |
| | findings | `finding`, `finding_anchor`, `finding_flow`, `pending_edit`, `disposition`, `hint`, `review_file` |
| | overlay | `overlay_proposal`, `overlay_finding_out` |
| | app | `viewed` |
| `index.db` | index | `commit_index`, `symbol`, `reference`, `override`, `entry_point` |

---

## 3. Contracts

### 3.1 Core ports

FND-2 writes these with Javadoc. The sketch below gives the intent, not final signatures.

```java
// dev.joao.skeptic.core.model - immutable records and enums
record CommitSha(String hex)                 // 40 lowercase hex, validated
record PrNumber(int value)
record RepoPath(String value)                // repo-relative, forward slashes
record LineRange(int start, int end)         // 1-based, inclusive
enum Side { BASE, HEAD }
record SymbolId(String value)                // fqn#method(erasures), DESIGN §9.3
enum Severity { BLOCKER, WARNING, SUGGESTION, NIT }
record FindingFileId(PrNumber pr, Severity letter, int n)    // "18163-W1"
record FindingKey(String ulid)
record Anchor(CommitSha commit, RepoPath path, Side side, LineRange lines,
              String quotedSha256, AnchorRole role, boolean derived)

// dev.joao.skeptic.core.port
interface ProcessRunner { ProcessResult run(ProcessSpec spec); RunningProcess start(ProcessSpec spec); }
interface GitObjects    { Optional<byte[]> blob(CommitSha c, RepoPath p); CommitSha resolve(String ref);
                          CommitSha mergeBase(CommitSha a, CommitSha b); List<RepoPath> files(CommitSha c, String glob); }
interface DiffSource    { PrDiff diff(CommitSha base, CommitSha head); }
interface LineMapper    { Optional<LineRange> map(RepoPath p, LineRange r, CommitSha from, CommitSha to); }
interface CodeFacts     { Optional<SymbolFact> symbol(CommitSha c, SymbolId id);
                          Optional<SymbolId> symbolAt(CommitSha c, RepoPath p, int line, int column);
                          List<ReferenceFact> referencesTo(CommitSha c, SymbolId id);
                          List<ReferenceFact> referencesFrom(CommitSha c, SymbolId id);
                          Set<SymbolId> overrides(CommitSha c, SymbolId id); List<EntryPointFact> entryPoints(CommitSha c); }
interface CodeIntel     { Definition definition(...); Hover hover(...); List<CallSite> callers(CommitSha c, SymbolId s, int depth);
                          List<CallSite> callees(...); List<EntryPath> pathsToEntryPoints(...); GraphDiff graphDiff(...); }
```

| Port | Implemented by | Fake in `core` test fixtures | Contract suite |
|---|---|---|---|
| `ProcessRunner` | cli | `ScriptedProcessRunner` | `ProcessRunnerContract` |
| `GitObjects`, `DiffSource`, `LineMapper` | git | `InMemoryGit` (built from a small DSL) | yes |
| `CodeFacts` | index | `InMemoryCodeFacts` (builder DSL) | yes |
| `CodeIntel` | graph | `StubCodeIntel` | yes, run against graph over `InMemoryCodeFacts` |
| `OverlayQuery`, `ProposalSink` | overlay | in-memory | yes |
| `SubmissionSink`, `FindingQuery` | findings | in-memory | yes |
| `PlanSource` | analyse | stub | no |
| `PrSnapshots` | workflows | in-memory | yes |
| `JobEvents` | jobs | `RecordingJobEvents` | no |

The contract suites are abstract JUnit classes. The fake and the real implementation both extend them, so fakes can't drift from reality.

Ports that a spike informs (`CodeFacts` from S1, the AI types from S4 and S5) are marked provisional at G0. They are frozen when their spike reports.

### 3.2 Files in `contracts/`

| File | Content | Checked by |
|---|---|---|
| `openapi.yaml` | Every endpoint in DESIGN §13 with request, response and SSE event schemas, plus `/api/meta` (version, feature flags) | Lint in `bin/check`. Backend contract tests validate real responses. Frontend generates its types from it |
| `mcp-tools.json` | Tool names, descriptions and input and output JSON schemas from DESIGN §8 | `mcp` conformance tests. The addendum generator reads tool names from it |
| `claude-settings.schema.json` | The published Claude Code settings schema if one is available (SchemaStore), otherwise a subset covering every key the template uses | AI-2 validates generated settings against it before launch |
| `replay-format.md` | Replay record (argv, stdout, stderr, exit code) and the hashed lookup layout the shims read | AI-1 tests |

---

## 4. Fixtures and testing

### 4.1 Shared fixtures

| Fixture | Content | Used by |
|---|---|---|
| `fixtures/git/make-repo.sh` | Builds a deterministic repo: master, a PR with base and head, a rename, a binary file, a stacked PR, a re-review head, a rebase-only head | git, findings, analyse, workflows |
| `fixtures/review-files/` | Synthetic review files: initial, re-review, voided, severity change, carried forward, unknown sections, lint-failing | reviewfile, findings |
| `fixtures/minispring/` | A small Java project with netspring's quirks: packages not matching directories, wiring classes, factory fetchers, `sync` wrappers, REST, filters, migrations, threads, overloads, generics, lambdas, method references, dispatch. A `maven_install.json` and jars for it | index, graph |
| `fixtures/gh/` | `pr_context.sh --fixture` payloads, from S5 recordings with personal data removed, or synthetic | ai, workflows |
| `fixtures/stream-json/` | `claude` traces from S5: success, `not-a-pr`, MCP missing, wrong skill, lint failure, budget exceeded, denials | ai, workflows |
| `fixtures/overlay/` | A copied overlay checkout subset and a `repo-overlays` subset | overlay |
| `fixtures/fake-claude/claude` | Replays a chosen `stream-json` trace, writes a staged review file to `REVIEWS_DIR`, and exits with the scenario's code. Optionally connects to the canary port | ai, workflows, app |

Real review files are never copied into the repo. Corpus tests read them in place.

### 4.2 Test tags

| Tag | Needs | Runs in |
|---|---|---|
| (none) | Nothing external | `./gradlew check`, every merge |
| `corpus` | The real review files (`SKEPTIC_CORPUS_DIR`, defaulting to `pr-analysis`), read only | `bin/check --all` |
| `skill` | The user's skill scripts (`SKEPTIC_SKILL_DIR`), read only | `bin/check --all` |
| `netspring` | A netspring clone and the Bazel repository cache | `bin/check --all` |
| `live` | `claude` and Vertex. Costs money | Only on request, with a stated budget |

`skeptic.testing` defines a Gradle task per tag. Tests use `build/test-data` for databases, as splash does.

### 4.3 Test layers

- **Unit:** pure logic in each module, against fakes.
- **Contract:** port suites on fakes and real implementations, OpenAPI response validation, MCP schema conformance.
- **Integration:** `workflows` and `app` tests on the fixture repo with `fake-claude`. No model calls.
- **End to end:** Playwright smoke on a fixture PR, plus milestone checks on real PRs (tagged `live`).
- **Security:** escape tests from S4 kept as `live` tests, run whenever the `claude` version or the settings template changes.

---

## 5. Build and quality gates

- **Toolchain:** JDK 25 (`.sdkmanrc`), Node from `.nvmrc`, yarn v1. JVM only, no native image (DESIGN D2).
- **Formatting:** Spotless with palantir-java-format (4-space indent, matching splash). Prettier and oxlint for the frontend.
- **`bin/check`:** `./gradlew check` (compile, unit and contract tests, Spotless, ArchUnit), then in `frontend/`: `yarn lint`, `yarn prettier`, `yarn ts-lint`, `yarn test`, and an OpenAPI lint. `bin/check --all` adds the `corpus`, `skill` and `netspring` tags.
- **`bin/check-ownership <WP>`:** compares the branch's changed files with the `owns` globs in `docs/wp/<WP>.md` and fails on anything outside them.
- **Feature flags:** `skeptic.features.<name>` in configuration, exposed at `/api/meta`. The UI hides flagged features. The addendum generator advertises only the MCP tools whose feature is on, so the agent isn't told about overlay tools before M4.
- **Security-sensitive WPs** are marked (sec). They get a second review by a fresh agent given only the diff and DESIGN §14, before merge.

---

## 6. Work packages

Sizes: S is one agent session, M two or three, L four or five. Anything heading past L is split. "Depends" lists WPs that must be merged first. Every WP after the foundation also depends on FND-1 and FND-2, which isn't repeated.

### 6.1 Foundation (before G0)

| ID | Size | Owns | Delivers | Acceptance |
|---|---|---|---|---|
| FND-1 | M | Root build files, `build-logic/`, `gradle/`, every module skeleton, `modules/store`, `modules/app` skeleton, `bin/check` | `git init` with trunk `master`, `.gitignore`, `.sdkmanrc`, `.nvmrc`, Gradle wrapper, version catalogue, convention plugins, all 15 modules included. `store` complete. `app` boots on 7779 with `/api/meta` and splash's `LoopbackOnlyFilter`. ArchUnit internal-package rule | `bin/check` is green. The app boots and `/api/meta` answers. An import of another module's `internal` package fails the build |
| FND-2 | M | `modules/core/**` | Section 3.1: types, ports, Javadoc, fakes, contract suites | Value type tests. Every fake passes its contract suite. Reviewed at G0 |
| FND-3 | M | `contracts/**` | Section 3.2 | Specs lint. Examples validate against schemas. Reviewed at G0 |
| FND-4 | M | `fixtures/**` (seed) | Section 4.1, except S5 traces and the full minispring, which their WPs extend | Scripts run from a clean state. Each synthetic review file passes or fails `review_lint.py` as labelled (`skill`) |
| FND-5 | M | `frontend/**` scaffold | Vite, React 19, TypeScript, TanStack Query and Router (file-based routes), oxlint, prettier, Vitest, `openapi-typescript` generation, MSW mocks with fixture responses, Monaco bundled with workers, no inline scripts (CSP), flags from `/api/meta` | All frontend checks pass. `yarn dev:mock` runs with no backend |
| FND-6 | S | `CLAUDE.md`, `docs/DEVELOPMENT.md`, `docs/WORK.md`, `docs/wp/TEMPLATE.md`, module `README.md` stubs, `bin/check-ownership` | Agent instructions, commands, conventions, tracker, brief template (section 8.3) | Reviewed by the user |

FND-1 comes first. FND-2 to FND-6 then run in parallel, because their paths don't overlap. The coordinator writes FND-2 and FND-3 itself, because every other WP builds on them.

**Gate G0:** the user reviews `core` and `contracts`. Parallel module work starts after it.

### 6.2 Spikes (from day 1, alongside the foundation)

Pass criteria are in DESIGN §19. Spike code stays in `spikes/<id>/` with a short `REPORT.md`. Code moves into a module only through the WP that owns the module.

| ID | Depends | Feeds | Extra outputs |
|---|---|---|---|
| S4 sandbox (sec) | - | AI-2, AI-4 | Working settings template and `allowRead` list. Escape test scripts. Whether `!` preamble commands are sandboxed |
| S5 headless skill | S4 | AI-1, AI-3, M1 | `fixtures/stream-json/` traces. Inventory of `gh` and `linear` argv beyond the preamble. Cost and duration at `high` and `xhigh`. Whether `Skill` is needed in `--tools` |
| S3 MCP library | - | APP-5 | Library choice and a minimal servlet registration on Boot 4.1 |
| S1 JDT batch bind | - | IDX-1 | Indexer prototype, classpath resolver, resolution metrics on netspring-declared receivers |
| S6 entry points | S1 | IDX-2 | Extraction prototype, schema match rate |
| S2 diff view | FND-5 | UI-3 | Monaco per file or a light stacked diff |

S4 and S5 call Vertex, so they need a budget agreed with the user before they start.

### 6.3 M1 - headless review

| ID | Size | Owns | Depends | Delivers | Acceptance |
|---|---|---|---|---|---|
| CLI-1 (sec) | M | `modules/cli` | - | `ProcessRunner` implementation: argv only, stdin from `/dev/null`, timeouts, process-group kill, large output to file. `GitHubCli` and `LinearCli` read-only verb allow lists. `Preflight`: gh auth, linear, ADC, `claude` version | Contract suite passes. Allow lists reject every write form (`gh pr review`, `gh api -X POST`, GraphQL mutations, `linear issue update`). Kill leaves no orphan children |
| GIT-1 (sec) | M | `modules/git` (objects, refs, clones) | FND-4 | `GitObjects` over `cat-file --batch`, refs, fetch with refspecs, merge-base, main clone, `JobClone` (clone `--shared`, pinned `refs/review/<N>` and `origin/<base>`, origin URL kept, `.claude/` and `.mcp.json` removed) | Contract suite on the fixture repo. A job clone has exactly the pinned refs and no `.claude/` |
| RVF-1 | L | `modules/reviewfile` (model, parser, writer) | FND-4 | The model lands first, as a separate commit, so FIN-1 can start. Block parser that keeps unknown content verbatim. Typed views: metadata, findings, log entries, dispositions. Writer | Synthetic files round-trip byte-identical. All 215 corpus files round-trip (`corpus`) |
| RVF-2 | S | `modules/reviewfile` (`lint/`) | RVF-1 model | `ReviewLint` adapter: runs `review_lint.py --json`, `--previous` or `--no-previous`, typed result | Labelled synthetic files give the expected rules (`skill`) |
| FIN-1 | L | `modules/findings` (store, merge, promote) | RVF-1 model | Tables, repository, merge of file and submissions (DESIGN §7.7 table), `SubmissionSink` and `FindingQuery`, `Promoter` (byte check against `previous.md`, temp file and atomic rename, three-way diff on conflict) | One test per merge case. Promotion race tests: a file changed during the job is never overwritten |
| AI-1 (sec) | M | `modules/ai` (`replay/`) | FND-3 | Recording wrapper for `gh` and `linear` (read-only checks, GraphQL mutation refusal), record writer, hashed lookup layout, POSIX `sh` replay shim (`shasum` lookup, no JSON parsing), unrecorded-call message, canary hook | Record then replay of `pr_context.sh --markdown` on `--fixture` payloads gives identical output (`skill`). Write calls refused while recording |
| AI-2 (sec) | M | `modules/ai` (`rundir/`) | FND-3, S4 | Run directory builder (DESIGN §7.2), settings template and schema validation, `mcp.json` with the `mcpServers` wrapper, skill copy and SHA-256, addendum generator: project CLAUDE.md files from the merge-base via `GitObjects`, the Writing Style section, flagged tool sections, the facts summary (DESIGN §6.7) | Golden tests of every generated file. Invalid settings stop the launch. Every path absolute |
| AI-3 | M | `modules/ai` (`stream/`) | S5 | `stream-json` parser, start-up assertions (DESIGN §7.6), result and `permission_denials`, trace writer with byte offsets | Every S5 trace gives the expected assertions and outcome |
| AI-4 (sec) | L | `modules/ai` (`runner/`) | AI-1, AI-2, AI-3, CLI-1 | `ClaudeRunner`: argv and env (DESIGN §7.3), launch, stream, cancel, resume, budget. Per-run canary listener that attributes connections to in-flight Bash calls. Pre-flight canary job | Every `fake-claude` scenario. A fake that connects to the canary during a Bash call is killed. S4 escape scripts as `live` tests |
| MCP-1 | M | `modules/mcp` (`read/`, `auth/`) | FND-3 | Token scoping. Snapshot read tools: `github_pr`, `github_threads`, `github_checks`, `linear_issue`, `source`, `grep`, `facts`, `ci_log`, `history`. Output trimming | Schema conformance. A token for PR A can't read PR B. An expired token is refused |
| MCP-2 | M | `modules/mcp` (`submit/`) | FND-3 | `submit_finding`, `submit_disposition`, `submit_hint`, and the overlay tools storing to `ProposalSink` (advertised only from M4). Validation from DESIGN §8.2 with fix-it messages for the agent | One test per validation rule. Handlers call only `SubmissionSink` and `ProposalSink` |
| JOB-1 | L | `modules/jobs` | - | Job table, queue, dedup with params hash, priority, executors (2 and 1), PR writer lock that queues, stage results, states (DESIGN §5.2), cancellation, start-up recovery, cost-cap ledger, `JobEvents` | Two reviews on one PR run one after the other. Restart turns running jobs into `interrupted`. Cap arithmetic tests |
| APP-1 (sec) | M | `modules/app` (`config/`, `security/`, `wiring/`) | - | `SkepticProperties`, session token filter, CSP and security headers, module migration orchestration, one wiring class per module | Header tests. Cross-site and non-loopback requests refused |
| APP-2 | M | `modules/app` (`api/jobs`, `api/prs`) | JOB-1, APP-1, CLI-1, WF-1 | Jobs and PR endpoints, SSE progress | OpenAPI contract test |
| APP-5 (sec) | S | `modules/app` (`mcp/`) | S3, S5, MCP-1 | MCP transport at `/mcp`, bearer token check | Token rejection unit test. `claude -p` lists the tools (`live`) |
| APP-6 | M | `bin/skeptic`, `ops/` | APP-2 | `bin/skeptic review <N> [--effort] [--wait]` with streamed progress and the final file path. Launchd plist and install script | CLI tests against a test app. Manual install check |
| WF-1 | M | `modules/workflows` (`sync/`, `snapshot/`) | CLI-1, GIT-1, AI-1, JOB-1, ANA-0 | Sync handler (DESIGN §6.1): refs, job clone, recording runs, `PrSnapshots`, diff summary, facts pack tier 1 | Integration test on the fixture repo with `fixtures/gh` |
| WF-2 | L | `modules/workflows` (`review/`) | WF-1, AI-4, FIN-1, RVF-2, MCP-2 | Review handler: run directory, launch, assertions, reconcile (head check, lint, one repair, parse, merge, promote), queued overlay findings stored for M4 | `fake-claude` scenarios end to end: success, repair, `needs-attention`, `aborted`, budget exceeded, cancel, resume |
| UI-1 | M | `frontend/src/routes/{queue,jobs}`, `src/features/jobs` | FND-5 | Queue, open by number or URL, job list and detail, SSE progress, trace viewer, denials and canary results | Vitest with MSW |
| UI-2 (sec) | M | `src/features/review` | FND-5 | Sanitised Markdown renderer (raw HTML off, no remote images, visible link targets), rendered review file, findings list and finding panel | Sanitiser tests with hostile inputs. A remote image in review text doesn't load under the CSP |
| ANA-0 | M | `modules/analyse` (`facts/`) | FND-2 | Facts pack tier 1 (DESIGN §6.7): `FactsBuilder` over `PrSnapshot`, `PrDiff` and `GitObjects`, text-level signals, summary renderer with a token cap, `facts.json`. Tiers 2-4 are added by FIN-2, IDX-1 and ANA-2 through a `FactProvider` extension point | Golden `facts.json` and summary for `fixtures/git` and `fixtures/gh/pr101`. Hostile file names and CI logs stay quoted. Summary under the cap |
| SKL-1 | S | `~/.claude-optz/skills/code-review/SKILL.md` | - | Skill edits 1 and 3 (DESIGN §7.9). Backup first, user approval at the time | A manual `/code-review <N>` still writes to `pr-analysis`. A forced failure shows the reason before `not-a-pr` |

**M1 exit:** `bin/skeptic review <N>` on three real PRs (a first review, a re-review and a stacked PR). Each file lints clean and is promoted. The equivalence table in DESIGN §7.1 holds. S4's escape tests pass on the final settings. Cost, denials and canary results show in the UI.

### 6.4 M2 - review in the diff

| ID | Size | Owns | Depends | Delivers | Acceptance |
|---|---|---|---|---|---|
| GIT-2 | M | `modules/git` (`diff/`, `mapping/`) | GIT-1 | `DiffSource` (three-dot, renames, unified diff parser into files and hunks), `LineMapper` | Golden tests: renames, binary files, no newline at end of file, mode changes. Property tests for mapping |
| RVF-3 | M | `modules/reviewfile` (`edit/`) | RVF-1 | Editor operations: append a log entry (`initial review`, `re-review`, `human pass`), remove a finding block, insert a finding under its letter, update status lines | Each operation's output lints clean (`skill`). A diff test shows only the targeted blocks change |
| FIN-2 | M | `modules/findings` (`anchors/`) | FIN-1, GIT-2 | Anchors from `Where` (basename resolution within changed files), carried-forward anchoring by log entry, remapping to new heads | Unit cases. Corpus resolution rate reported (`corpus`) |
| FIN-3 | M | `modules/findings` (`edits/`, `export/`) | FIN-1, RVF-3 | Pending edits, ID allocation at write under the PR lock, `Exporter` (DESIGN §7.8), lint-failing files read-only | Exported files lint clean (`skill`). Export refused for lint-failing files |
| WF-3 | M | `modules/workflows` (`export/`) | FIN-3, JOB-1 | Export handler, and export before a re-review | Integration test: edit, export, manual-style re-review on the fixture repo |
| APP-3 | M | `modules/app` (`api/findings`, `api/diff`) | FIN-3, GIT-2 | Findings, edits, export, files and diff endpoints | OpenAPI contract test |
| UI-3 | L | `src/features/diff` | S2 | File tree, the diff (S2 choice), collapsed regions, split and unified, viewed state, view zones for findings, hints and threads | Playwright smoke on a 40-file mock PR |
| UI-6 | M | `src/features/edits` | UI-2 | Accept, void, change severity, edit, add, export, pending state | Vitest with MSW |
| SKL-2 | S | `review_lint.py`, `SKILL.md` Review log section | - | `human pass` log kind (DESIGN §7.9 edit 2) | Existing files lint as before. A `human pass` fixture passes |

**M2 exit:** every importable corpus file shows its findings anchored in the diff. A human pass exports and lints clean. A manual `/code-review` after it still works.

### 6.5 M3 - navigate

| ID | Size | Owns | Depends | Delivers | Acceptance |
|---|---|---|---|---|---|
| IDX-1 | L | `modules/index` (core indexing) | S1 | Classpath from `maven_install.json` and the Bazel cache, single-batch JDT bind at JLS 21, symbol IDs, references, overrides, `index.db`, commit lifecycle and pruning, `CodeFacts`, a visitor extension point for IDX-2 | Contract suite on minispring. Netspring smoke within S1's budget and resolution rate (`netspring`) |
| GRF-1 | M | `modules/graph` (`query/`) | - | `CodeIntel`: definition, hover, references, callers with dispatch expansion, callees, overrides | Contract suite over `InMemoryCodeFacts` scenarios: dispatch, lambdas, method references, unresolved types |
| MCP-3 | M | `modules/mcp` (`nav/`) | GRF-1 contract | `plan`, `unit`, `symbol`, `definition`, `callers`, `callees`, `overrides`, `paths_to_entry_points`, `call_graph_diff`, `overlay`, `compile_errors`, `tests_for` | Schema conformance, results match `StubCodeIntel` |
| WF-4 | M | `modules/workflows` (`index/`) | IDX-1, JOB-1 | Index handler: temporary checkout, index, delete, nightly master | Fixture-repo integration test |
| APP-4 | M | `modules/app` (`api/code`) | GRF-1 | Code intelligence endpoints | OpenAPI contract test |
| UI-4 | L | `src/features/code` | FND-5 | Monaco providers backed by the API, context menu (DESIGN §11.3), trail, code screen, symbol panel | Provider unit tests, Playwright smoke |

**M3 exit:** on a real PR, definition, callers and call hierarchy match IntelliJ for S1's sample of about 20 methods.

### 6.6 M4 - impact, flow and overlay

| ID | Size | Owns | Depends | Delivers | Acceptance |
|---|---|---|---|---|---|
| IDX-2 | M | `modules/index` (`entry/`) | IDX-1 extension point, S6 | Every entry point kind in DESIGN §9.5, factory fetchers, cross-cutting markers, schema and overlay cross-checks | minispring has one example of each kind and all are found. At least 95% of netspring root schema fields matched (`netspring`) |
| GRF-2 | M | `modules/graph` (`paths/`, `diff/`) | GRF-1 | Paths to entry points (breadth first, depth cap, expand), graph diff, cross-cutting handling | Scenario tests. Performance test on a synthetic graph of 50,000 edges |
| ANA-1 | M | `modules/analyse` (`changes/`) | - | Hunks to enclosing symbols at base and head, change kinds, layer classification | Scenario tests with fakes |
| ANA-2 | M | `modules/analyse` (`impact/`, `plan/`) | ANA-1 | Impact, review units, risk score, plan with pending decisions and verdicts, `PlanSource` | Scenario tests. Golden risk ordering |
| ANA-3 | S each | `modules/analyse` (`signals/<Name>.java`) | ANA-1 types | One class per signal in DESIGN §6.5 behind a `Signal` interface. Can be split across agents, one signal each | One positive and one negative test per signal |
| OVL-1 | M | `modules/overlay` (`read/`) | - | Reader for `.ai/*.json` and `global-index.yaml`, reload on change, join to symbols, staleness through `GitObjects`, `OverlayQuery` | Tests on `fixtures/overlay` |
| OVL-2 (sec) | M | `modules/overlay` (`propose/`, `apply/`) | OVL-1 | Validators for finding, learn, flow and flag (DESIGN §10), proposal store, `ProposalSink`, `OverlayApplier`: status checks, CLI calls, push, `git add` of touched paths only, `g_commit` | Temporary checkout and `repo-overlays` through `OVERLAY_CHECKOUT_BASE`, fake `g_commit`. A duplicate-question flow is rejected. A dirty tree defers push |
| WF-5 | M | `modules/workflows` (`analyse/`) | IDX-2, GRF-2, ANA-2 | Analyse handler with idempotent stages | Fixture-repo integration test |
| WF-6 | M | `modules/workflows` (`overlay/`) | OVL-2, WF-2 | Overlay findings import at review end, overlay-apply handler | Integration test against temporary overlay trees |
| APP-7 | M | `modules/app` (`api/overlay`, `poller/`) | OVL-2, APP-2 | Overlay proposal endpoints, PR poller | Contract test. Poller test with a scripted `gh` |
| UI-5 | M | `src/features/flow` | FND-5 | React Flow with ELK, styling, expand, "Record this path" | Layout unit tests, smoke |
| UI-7 | S | `src/features/overlay` | FND-5 | Proposal screen: validation results, approve, edit, reject, replace diff | Vitest with MSW |
| UI-8 | M | `src/features/plan` | FND-5 | Plan panel, hints, signals | Vitest with MSW |

**M4 exit:** for a real PR, the Flow tab shows every entry point reaching each changed symbol, matching S6's cross-check. An approved flow proposal reaches `repo-overlays` as a `g_commit` commit.

### 6.7 Later (Phase 5, briefs written when M4 ends)

VER-1 verify job, ASK-1 ask job, SIG-R signals promoted to rules, BZL-1 opt-in Bazel checks, TS-1 TypeScript sidecar, GNX-1 GitNexus, SPL-1 "Open in Skeptic" from splash.

---

## 7. Dependencies and scheduling

### 7.1 Waves

```
Wave 0   FND-1 ─► FND-2 FND-3 (coordinator) · FND-4 · FND-5 · FND-6          ─► G0
         S4 ─► S5        S1 ─► S6        S3        S2 (after FND-5)

Wave 1   M1 modules:  CLI-1  GIT-1  RVF-1  RVF-2  FIN-1  AI-1  AI-2  AI-3
                      MCP-1  MCP-2  JOB-1  APP-1  UI-1  UI-2  SKL-1  ANA-0
         Free slots:  IDX-1  GRF-1  GRF-2  ANA-1  ANA-3  OVL-1           (depend only on core)

Wave 2   M1 wiring:   AI-4  WF-1  APP-2  APP-5  APP-6  ─►  WF-2  ─►  M1 exit

Wave 3   M2:          GIT-2  RVF-3  FIN-2  FIN-3  WF-3  APP-3  UI-3  UI-6  SKL-2
         M3:          MCP-3  WF-4  APP-4  UI-4                              (IDX-1, GRF-1 done in wave 1)

Wave 4   M4:          IDX-2  ANA-2  OVL-2  WF-5  WF-6  APP-7  UI-5  UI-7  UI-8
```

M3 and M4 modules depend only on `core`, so free agents build them during wave 1. Only their wiring (`workflows`, `app`) waits for the platform.

### 7.2 Critical path

```
FND-1 ─► FND-2/FND-3 ─► G0 ─► AI-2 ─► AI-4 ─► WF-2 ─► M1 exit
S4 ─► S5 ─► AI-3 ──────────────┘          ▲
                 JOB-1 ─► WF-1 ───────────┤
                 RVF-1 ─► FIN-1 ──────────┘
```

S4 and S5 start on day 1, because they gate AI-2, AI-3 and the final settings. AI-1, AI-2 and AI-3 are independent of each other, so three slots shorten the path.

### 7.3 Scheduling rule

With AI agents, a lane needs no specialist, so the plan uses concurrency slots instead of fixed teams. When a slot is free, the coordinator gives it the highest-priority ready WP:

1. A WP on the critical path.
2. A WP for the current milestone.
3. A WP for a later milestone whose dependencies are met, preferring L before S.

A WP is ready when its dependencies are merged, its brief is written and the contracts it uses are frozen.

**Recommended:** 4 to 5 slots plus the coordinator. Above that, review and merging become the bottleneck.

Example with 5 slots, up to the M1 exit:

| Slot | Wave 0 | Wave 1 | Wave 2 |
|---|---|---|---|
| 1 | S4, S5 | AI-2, AI-3 | AI-4, WF-2 |
| 2 | FND-4 | CLI-1, GIT-1, AI-1 | WF-1, APP-6 |
| 3 | S1, S6 | RVF-1, RVF-2, FIN-1 | IDX-1 |
| 4 | S3 | JOB-1, APP-1, MCP-1, MCP-2 | APP-2, APP-5, GRF-1 |
| 5 | FND-5, S2 | UI-1, UI-2 | UI-3 |
| Coordinator | FND-1, FND-2, FND-3, FND-6, G0 | Reviews, merges, SKL-1 | M1 exit check |

---

## 8. Working practices for parallel agents

### 8.1 Git

- Trunk `master`, pushed to `origin` (`git@github.com:mrtu/skeptic.git`) after each merge. No pull requests. Commits through `g_commit -m "..."`.
- One worktree per WP: `git worktree add ../skeptic-worktrees/<ID> -b wp/<ID>`. With Claude Code agents, use worktree isolation.
- Agents commit small steps and rebase onto `master` before finishing.
- The coordinator merges with `git merge --ff-only` after review, then removes the worktree.
- Other agents rebase at their next checkpoint after a merge.

### 8.2 Ownership

- A WP edits only the paths in its brief's `owns` list, plus its own tests and its own `fixtures/<module>/` subfolder. `bin/check-ownership` enforces this.
- `core`, `contracts/`, shared fixtures, `build-logic/`, `settings.gradle.kts` and `gradle/libs.versions.toml` belong to the coordinator.
- In the WP tables, "`modules/ai` (`replay/`)" means `modules/ai/src/{main,test}/java/dev/joao/skeptic/ai/internal/replay/**` plus `modules/ai/src/main/resources/ai/replay/**`. The brief lists the exact globs.
- A module's root API package, `README.md` and `build.gradle.kts` belong to its first WP in the table (for example AI-1 for `ai`). Later WPs ask that WP's owner, or the coordinator once it has merged, for changes.
- Designed-out hotspots:
  - Module list fixed in FND-1.
  - Version catalogue seeded with every known dependency.
  - Migrations per module.
  - One wiring class per module in `app`.
  - One controller per resource.
  - File-based routes in the frontend.
  - One file per signal.

### 8.3 WP brief

Each WP has `docs/wp/<ID>.md`, written by the coordinator before the WP is ready:

```markdown
---
id: AI-2
milestone: M1
depends: [FND-3, S4]
owns: ["modules/ai/src/*/java/dev/joao/skeptic/ai/rundir/**", "modules/ai/src/test/resources/rundir/**"]
sec: true
status: ready            # todo, ready, in-progress, review, merged
---
Goal: one paragraph.
Read: DESIGN §7.2-7.5, IMPLEMENTATION §2-5, modules/ai/README.md, spikes/s4/REPORT.md.
Consumes (do not edit): GitObjects, contracts/claude-settings.schema.json.
Fakes: InMemoryGit.
Deliver: ...
Acceptance: ...
Out of scope: ...
Checks: ./gradlew :ai:check, bin/check, bin/check-ownership AI-2.
Report: what was built, deviations from the design, contract change requests, follow-ups.
```

`docs/WORK.md` is the tracker: one row per WP with status, slot, branch and notes, plus the contract change log.

### 8.4 Contract changes

- An agent that needs a change to `core`, `contracts/` or shared fixtures asks for it in its report and works around it with a local adapter meanwhile. It doesn't make the change itself.
- The coordinator makes the change in one commit on `master`, updating fakes, contract suites and every dependant in the same commit, and logs it in `docs/WORK.md`.
- Additive changes are preferred. A breaking change keeps the old form deprecated until every dependant has moved.

### 8.5 Definition of done

- The brief's acceptance tests exist and pass.
- `bin/check` is green on the rebased branch, and `bin/check-ownership` passes.
- Public API has Javadoc. The module `README.md` states purpose, public API and how to test it.
- No `TODO` without a WP ID.
- User-visible but incomplete work is behind a flag.
- For (sec) WPs, the second review found nothing open.
- Tracker updated.

---

## 9. Risks to the plan

| Risk | Mitigation |
|---|---|
| Wrong contracts cause churn across WPs | G0 review. Spike-informed ports stay provisional until their spike reports. Additive changes only |
| A spike fails | Only its dependants are re-planned: S1 → IDX-1, S2 → UI-3, S3 → APP-5, S4 or S5 → the AI WPs, and possibly DESIGN D9 |
| Fakes drift from real implementations | Shared contract suites run on both |
| Late integration surprises | M1 is a vertical slice. WF-2 tests run against `fake-claude` from its first day |
| Merge conflicts | Ownership globs, per-module migrations and wiring, file-based routes |
| Coordinator bottleneck | Small WPs, automated checks, at most 5 slots, second reviews only for (sec) WPs |
| Vertex spend in spikes and live tests | Budgets agreed per spike. `live` tests run only on request |
| Edits to the user's skill break manual runs | SKL WPs back up first, keep the defaults, and are checked with a manual run |

---

## 10. First steps

1. You review this plan.
2. The coordinator runs FND-1: `git init`, build skeleton and module list.
3. In parallel, once you've agreed a Vertex budget: S4, then S5. Also S1, S3 and FND-5.
4. The coordinator writes FND-2 and FND-3. FND-4 and FND-6 run in parallel.
5. G0: you review `core` and `contracts`.
6. The coordinator writes wave 1 briefs and starts the slots.
