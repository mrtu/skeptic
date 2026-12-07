# Work tracker

One row per work package (IMPLEMENTATION §6). Status: todo, ready, in-progress, review, merged. A WP is ready when its dependencies are merged, its brief `docs/wp/<ID>.md` exists and the contracts it uses are frozen. The coordinator owns this file.

## Gates

| Gate | Status | Notes |
|---|---|---|
| G0 - user reviews `core` and `contracts` | passed | 2026-12-04, delegated by the user after the wave 0 review fixes (`docs/reviews/wave0-review.md`). AI stream types stay provisional until S5 |
| Vertex budget for S4 and S5 | no cap | Every live call recorded in `docs/COSTS.md` |

## Work packages

| WP | Milestone | Sec | Status | Branch | Notes |
|---|---|---|---|---|---|
| FND-1 | W0 |  | merged |  | FND-1b: ArchUnit rules generated for every module (main, test, testFixtures), NullAway everywhere, bootJar in bin/check, ownership holes, per-session token, SPA fallback, catalogue. Coordinator fixed inverted clock and field-injection rules |
| FND-2 | W0 |  | merged | 7a53e53 | FND-2b: core.facts, CodeFacts positions and bulk queries, CONTAINS_LAMBDA, git grep/log/blame, typed PrContext, stdin and output-to-file, contract gaps closed |
| FND-3 | W0 |  | merged | ee4c2e6 | FND-3b review fixes: facts and overlay tools, output schemas, feature keys, GraphQL replay, per-session token, UI endpoints, mocks |
| FND-4 | W0 |  | merged | 7506023 | FND-4b review fixes: deterministic verify.sh, SHAs from manifest, minispring entry points, fake-claude scenarios |
| FND-5 | W0 |  | merged |  |  |
| FND-6 | W0 |  | merged |  |  |
| S4 | W0 | yes | merged | f48ce97 | All escapes blocked with scoped file-tool allows. `--bare` dropped (skills don't load). Preamble sandboxed. $0.022. Opus confirmation skipped |
| S5 | W0 |  | partial | 181b923 | 2 live runs at `high`, $0.4437. Skill loads only with `Skill` in `--tools`. No review file (skill hard-codes the `pr-analysis` path, needs SKL-1). MCP not connected, no offline replay, no `xhigh` run. Coordinator rewrote `fixtures/stream-json/README.md` (it described traces that don't exist) and amended DESIGN §7.3, §7.6, §20.3. S5b after SKL-1. fake-claude shapes need correcting in AI-3 and AI-4 |
| S3 | W0 |  | merged |  | S3b: live PASS with claude 2.1.322 (stateless transport, no initialize, protocol 2026-07-28 in `_meta`). $0.0056 |
| S1 | W0 |  | merged | 977b6bb | S1b: 3 commits over 6 months, 99.64-99.78% strict, 13-14 s, under 2.2 GB. Immutables pinned by coordinate and SHA-256. Precision 30/30. IntelliJ check moves to M3 exit |
| S6 | W0 |  | merged | 977b6bb | S6b: bindings find 574 fetcher registrations, filters, advice, migrations. Root versus type classification not achieved, so the 95% root match is unproven. IDX-2 must track wiring builders |
| ANA-0 | M1 |  | merged | f17f85f | 11 tier 1 providers, FactsBuilder, capped summary with quoting. Coordinator made goldens compare (they were write-only), removed a hard-coded worktree path, and sorted payload keys (facts.json was not deterministic). Golden repo is a simplified InMemoryGit, not the manifest: follow-up for WF-1 |
| S2 | W0 |  | merged | c52f059 | S2b rerun on production build: CSP header decided (style-src 'unsafe-inline'), Option B |
| CLI-1 | M1 | yes | merged | 6438c77 | JdkProcessRunner with concurrent stream readers, GitHubCli, LinearCli, Preflight, allow-list validator. Second security review found `gh repo` allowed every verb (delete, edit, fork) and GraphQL subscriptions: fixed. Coordinator also fixed `@me` being refused, the conformance test's regex JSON parser, and two wrong ProcessRunner contract tests in core (FND-2c) |
| GIT-1 | M1 | yes | merged | d1b5c04 | `GitObjects` over git, `MainClone`, `JobClone` (shared clone, pinned refs, hooks off, `.claude` and `.mcp.json` removed), long-lived `cat-file --batch` with restart. Security review fixed: `git grep -e` (the pattern could be read as `--open-files-in-pager`), clean env without inherited `GIT_*`, `GIT_ALLOW_PROTOCOL`, base branch validation, no symlink following on delete. Diffs and line mapping are GIT-2 |
| RVF-1 | M1 |  | merged | 43bd60e | Parser, writer, typed view. 258 corpus files round-trip byte-identically and all build views. Agent goldens were dumped from buggy output (no findings, no log entries): coordinator fixed nested sections swallowing findings and log entries, multi-field lines, Raised and Head committed formats, separator rows and decorated labels, then hand-checked goldens. Shared fixture pr_104 used `Accepted`, not a skill label: fixed (f9c755d). Follow-ups: corpus view problems are legacy shapes (94 old-style IDs such as bare `W1`, 25 unknown labels, 8 date-times). Problem line numbers are 1 for metadata and block-relative for dispositions |
| RVF-2 | M1 |  | merged | 5f7c5cf | `ReviewLint` adapter. Agent's skill test silently skipped and only printed rule mismatches: coordinator rewrote it to assert outcome and exact rule set, and fail when the skill is missing (mutation-checked). Passes keep warnings, violations carry severity. Shared fixtures were broken: manifest had collapsed to 2 of 10 entries, verify.sh read the wrong JSON key and ignored exit codes, FAIL files tripped incidental rules, pr_103 Base SHA was 42 chars (affa139). `cli` gained public `ProcessRunners.jdk()` (a75c417) |
| FIN-1 | M1 |  | merged | 9a19379 | Store, merger, promoter. Agent first delivered only the store and called merger and promoter follow-ups, then a merger with no surrogate keys, random order, invented `INTRODUCED` defaults and no Where check: all fixed on request. Coordinator added a unique (pr, file_id) index. Follow-ups: the conflict "three-way diff" is three dumps, not a diff (FIN-3 or UI). Symlink target throws rather than returning a result |
| AI-1 | M1 | yes | merged | 4452e58 | Recorder with the Java allow list (refusals recorded), `ReplayRecords` with locked `dupIndex`, POSIX sh shim with a string-aware awk reader. Coordinator rewrote the shim: text bodies with quotes were truncated, the duplicate counter could not survive across processes, and no test ran the shim. Skill test runs `pr_context.sh` without `--fixture` behind the recorder, then on the shim only. Security review fixed: run dir from the shim path not the env, pinned PATH, two `query=` fields refused in both allow lists |
| AI-2 | M1 | yes | merged | df227e9 | Run directory builder, schema-validated settings, mcp.json, skill copy with hash, addendum. Security review fixed: symlinks in the skill fail the build, project CLAUDE.md fences escaped, mcp.json 0600, single-pass placeholders with an unresolved check. `rundir` README text pending in `modules/ai/README.md` (AI-1 owns it) |
| AI-3 | M1 |  | merged | 97185f8 | Streaming parser with byte offsets and parse problems as events, start-up assertions with reason codes, trace writer with index, 6 isolated live traces ($0.0066, the first attempt's $1.56 discarded). Coordinator: agent wrote Jackson 2 code and blamed the catalog, tests had never run, first traces carried the user's hooks, plugins and MCP servers, the recapture committed raw run dirs with Claude config (removed before merge), model prose left in fixtures. Coordinator redacted prose with a test, made the manifest test call the real assertions, fixed denials parsing (it read `tool` and `args`, real traces have `tool_name`, `tool_use_id`, `tool_input`), removed nulls, added trace writer and fake-claude tests, converted the 13 old fake-claude scenarios. `skeptic` connected trace still unseen (S5b or AI-4) |
| AI-4 | M1 | yes | merged | f4cc824 | `ClaudeRunner` (argv and env golden against §7.3, shims, trace, start-up assertions, budget, cancel, resume), canary listener, pre-flight canary gate, fake-claude parses every §7.3 flag. 186 tests, 11 live (S4 escape ports and pre-flight), $0.045. Found the skill expansion is in the session transcript, not stream-json. Security review fixed by the coordinator: "not-a-pr" anywhere in PR text aborted the run (now positional), processes the agent leaves running could rewrite `work/review` after checks (review files now snapshotted into `control/` with hashes, descendants killed), canary hits before the first Bash call were not fatal (now all fatal). Follow-ups: per-run canary token so stray local connections are not counted, add the argv template and binary hash to the pre-flight key, `Reviewed at head` check moves to WF-2, cancel tree test is timing-sensitive under load |
| MCP-1 | M1 | yes | merged | 14fe425 | Read tools (`github_pr`, `github_threads`, `github_checks`, `ci_log`, `linear_issue`, `facts`, `source`, `grep`, `history`), bearer tokens stored as hashes, registry validated against `contracts/mcp-tools.json`. Coordinator: token hash was over decoded bytes, so four spellings of one token validated (now hashed over the text), conformance test read a packaged copy of the contract (now reads the repo file), deprecated Jackson calls, no scoping test (added `TokenScopingTest`). Security review: no critical or high, fixed the medium (2 MiB blob cap in `source` and `history`) and the low (contract `validation` blocks now enforced, nested paths, unknown rules fail closed) |
| MCP-2 | M1 |  | merged | ec2bc5f | `submit_finding`, `submit_disposition`, `submit_hint`, and `overlay_*` behind a flag (off until M4), through `SubmissionSink` and `ProposalSink` only, fix-it messages, 103 tests. Coordinator verified 215 mcp tests from the XML and two independent mutations (whitespace-tolerant quote match, blank overlay summary), both caught. Follow-ups: share the contract loader between `ReadTools` and `SubmitTools`. `overlay_finding.evidence[]` lacks `additionalProperties: false`, and the contract doesn't say a new ID's letter must match its severity (contract change, coordinator). APP-5 wires `SubmitTools.register` |
| JOB-1 | M1 |  | merged | 79e1c33 | Queue with Condition signalling, PR and global locks, recovery, cost caps, events. Coordinator replaced the remaining fixed sleeps with condition waits and restored contracts/replay-cases.json (stale squash had reverted it) |
| APP-1 | M1 | yes | merged | 2b7a9e1 | Properties, CSP from `contracts/csp.txt`, headers on every response incl. rejections, constant-time session token, Origin and Sec-Fetch-Site on `/api` and `/mcp`, migrations per module, Core and Store wiring. Second review done, findings fixed |
| APP-2 | M1 |  | merged | 181c750 | Jobs API (list, enqueue with deduplication, detail with stages, cancel, resume), SSE events with `Last-Event-ID` replay, PR list and detail, wiring for jobs, workflows, git, cli, analyse, findings, SQLite `FactsStore`. Every response validated against `contracts/openapi.yaml`, 9 of 40 operations served, the rest listed in `pending-operations.txt`. Coordinator: landed public factories in jobs, workflows, findings and analyse (the agent was blocked on internals), fixed a racy test, mutation-checked SSE replay (caught). Deviations: `review-requested` filter returns every PR until the poller exists, cost fields omitted. Requests: filters answer 403 without problem+json, `EnqueueRequest.headSha` should be `Optional`, queue ran one deterministic job at a time and dedup ignored jobs without a PR (both fixed by the coordinator), move `skeptic.git.*`/`skeptic.sync.*` into `SkepticProperties`. Follow-up (APP-6): recorder classpath from a boot jar |
| APP-5 | M1 | yes | in-progress |  |  |
| APP-6 | M1 |  | merged | b07bbd2 | `bin/skeptic` in Python 3 stdlib (review, sync, jobs, cancel, status, SSE with reconnect, exit codes, loopback only, control characters stripped), `ops/` launchd plist, install and uninstall with `--dry-run`, recorder classpath from the unpacked jar. 105 tests, 18 mutations by the agent, one by the coordinator caught. Blocker for real use: the app doesn't serve `POST /api/session` yet. Manual install check in `ops/README.md` for the user |
| WF-1 | M1 | yes | merged | cb55277 | Sync handler (refs, job clone, recording, snapshot, diff, facts), recorder launcher and generated wrappers, SQLite `PrSnapshots`, `app.RecorderMain`. Coordinator: the integration test had never passed (main clone pointed at github.com, missing run dir, `RecorderLauncher` named as main class with no `main`, parser written against invented camelCase keys, wrong shim and misses paths, no comparison with the recorded output) and used `jobs.internal`. Cancellation only set a flag, so a running script was never stopped (now polled with tree kill), and the cancellation test could not fail. Recorders sat in `control/bin`, the shims' path (moved to `<run>/sync/bin`, deleted after recording). Stale clones and replay data discarded on retry. Security review: fixed the medium (16 MiB cap on script output). The cancellation test failed once in about ten runs on a loaded machine, watch it |
| WF-2 | M1 | yes | merged | f236af9 | Review handler: pre-conditions (snapshot, facts, sync recording, pre-flight gate), per-PR lock, run directory, job token issued and revoked, runner launch, reconcile per §7.7 from the review snapshot (SHA re-checked), lint with `control/previous.md`, one repair by resume, merge, promote with the byte check. Review storage (`V003`), `ReviewWiring`. 31 tests, every fake-claude scenario reaches its outcome, 7 mutations by the agent and one by the coordinator caught. Deviations: the queue records every non-success as FAILED (real state in `review_run`), so API resume can't resume a budget-exceeded review yet. Requests: handler outcomes in jobs, findings merger bugs (`FindingQuery.findings` throws after a merge, `INSERT OR REPLACE` drops anchors), job id on submissions, settings schema on the classpath. Security: covered by the Fable review of wave 2c |
| UI-1 | M1 |  | merged | b502caf | Queue, job list, job detail with SSE, paged trace viewer, denial, canary and replay panels. Coordinator fixed SSE: the effect reopened the stream on every refetch, and onerror closed it so it never reconnected. Events deduped by sequence |
| UI-2 | M1 | yes | merged | dd6eb86 | Safe markdown, PR review page, findings list and panel, Playwright CSP tests. Security review found case and whitespace `javascript:` bypasses. Coordinator rewrote URL handling as a parsed allow list (http, https, mailto, raster data images, same-origin), fixed the image fallback that put raw `src` in an href, and made the e2e tests able to fail (Playwright has no securitypolicyviolation event, and the negative control passed with no violations). `yarn e2e` added to bin/check |
| SKL-1 | M1 | yes | merged | skill | Approved by the user on 2026-12-07. Backup at `~/.claude-optz/skill-backups/code-review.2026-12-07.skl1.bak` (a backup inside `skills/` was loaded as a second skill, so moved out). `SKILL.md:36` saves new reviews to the `Review file` path from `pr_context.sh` (same `pr-analysis` default, `REVIEWS_DIR` unset). `SKILL.md:20` prints `not-a-pr: <first stderr line>` on failure, bare `not-a-pr` for a non-number. `pr_context.sh:336` runs the renderer with `python3 -I`. Checked: original and edited script give byte-identical markdown for PR 18300, the preamble line in all four cases against a stub, planted `json.py` and `sitecustomize.py` not imported. Skill version not bumped. Pending: the user's next manual review confirms the file lands in `pr-analysis`, and FIX-4 accepts the new `not-a-pr: ` line |
| GIT-2 | M2 |  | merged | bec7bc3 | Three-dot `DiffSource` with a unified diff parser (renames, binary, modes, no newline, C-quoted paths), `LineMapper` from hunks. Coordinator found the mapper used the merge-base diff, so mapping after a force-push was wrong, and it crashed on files missing from the source commit: added GitContract cases, switched to the direct diff, added source-file and end-of-file checks, moved tests into owned packages |
| RVF-3 | M2 |  | todo |  |  |
| FIN-2 | M2 |  | todo |  |  |
| FIN-3 | M2 |  | todo |  |  |
| WF-3 | M2 |  | todo |  |  |
| APP-3 | M2 |  | todo |  |  |
| UI-3 | M2 |  | todo |  |  |
| UI-6 | M2 |  | todo |  |  |
| SKL-2 | M2 |  | todo |  |  |
| IDX-1 | M3 |  | todo |  |  |
| GRF-1 | M3 |  | todo |  |  |
| MCP-3 | M3 |  | todo |  |  |
| WF-4 | M3 |  | todo |  |  |
| APP-4 | M3 |  | todo |  |  |
| UI-4 | M3 |  | todo |  |  |
| IDX-2 | M4 |  | todo |  |  |
| GRF-2 | M4 |  | todo |  |  |
| ANA-1 | M4 |  | todo |  |  |
| ANA-2 | M4 |  | todo |  |  |
| ANA-3 | M4 |  | todo |  |  |
| OVL-1 | M4 |  | todo |  |  |
| OVL-2 | M4 | yes | todo |  |  |
| FIX-1 | M1 | yes | in-progress |  | Fable 2a: git diffs, mapping, grep, process output cap |
| FIX-2 | M1 | yes | in-progress |  | Fable 2a: sync blocker (PR code ran at recording), rebase_check args, base branch, shim |
| FIX-3 | M1 | yes | in-progress |  | Fable 2a and 2b: mcp read and submit tools, output bounds, contract limits |
| FIX-4 | M1 | yes | in-progress |  | Fable 2a and 2b: stream parser, runner, canary, process groups |
| FIX-5 | M1 | yes | in-progress |  | Fable 2b and WF-2, APP-6 requests: queue, SSE, session endpoint, findings merge, config |
| FIX-6 | M1 | yes | in-progress |  | Fable 2c: review handler params, merge order, interrupt, install schema, pre-flight trigger, CLI and ops |
| WF-5 | M4 |  | todo |  |  |
| WF-6 | M4 |  | todo |  |  |
| APP-7 | M4 |  | todo |  |  |
| UI-5 | M4 |  | todo |  |  |
| UI-7 | M4 |  | todo |  |  |
| UI-8 | M4 |  | todo |  |  |

## Contract change log

- 2026-12-04: `contracts/csp.txt` holds the one CSP value. APP-1 serves it, UI-2's Playwright test reads it.
- 2026-12-04: `contracts/replay-cases.json` gains 8 refused forms from the CLI-1 re-review (repo write verbs, GraphQL subscription, `--web`, unknown search verbs, `-f query=@me`). Now 19 allowed, 44 refused. AI-1 must pass them too.
- 2026-12-04: `contracts/replay-cases.json` refuses two `query=` fields in one `gh api graphql` call (AI-1 security review). Both allow lists refuse it. Now 19 allowed, 45 refused.

| Date | Change | Commit | Dependants updated |
|---|---|---|---|
| 2026-12-04 | Initial `core` ports and `contracts/` | FND-2, FND-3 | - |
| 2026-12-04 | Replay format: the duplicate counter lives in `work/tmp/replay-state/` (a shell variable cannot survive across shim processes), text bodies exclude control bytes, unknown `v` exits 70 | coordinator | AI-1 |
| 2026-12-04 | `GitContract.supportsDiffs()` lets a `GitObjects`-only implementation skip diff and mapping tests | FND-2d | GIT-1 |
| 2026-12-05 | Additive: `jobs` gains `JobEventStream` (`after`, `subscribe`), `JobQueue.stages` and `JobsModule.events`, `costLedger`, `queue`. `workflows` gains `WorkflowsModule.SCHEMA` (order 20) and `prSnapshots`. `analyse` gains `FactsBuilder.tier1(findings, clock)`. `findings` gains `FindingsModule.SCHEMA` (order 30) and `store(dataSource, git, diffs, ids)`. `app` test classpath gains the JSON Schema validator | APP-2 | APP-2, APP-5, WF-2 |
| pending G0 | Facts pack (DESIGN §6.7): `core.facts` (`Fact`, `FactsPack`, `FactProvider`) with a fake, MCP tools `facts`, `ci_log`, `history`, `compile_errors`, `tests_for`, `ci_logs` in the sync snapshot | - | ANA-0, MCP-1, MCP-3, AI-2, WF-1 |

## Open questions

- Fixed (coordinator): `JobQueueImpl` no longer overwrites CANCELLED with SUCCEEDED or FAILED when a cancelled handler returns or throws.
- Follow-up (AI-2): `RunDirectoryBuilder` creates `control/bin` but does not install the replay shims from `shim.sh` yet. WF-1's integration test installs it by hand.
- Follow-up (WF-1): the skill's JSON has no PR body and only a snippet per thread, so `PrContext.body` is empty and thread ids are positional.
- `permissions.blockReadsOutsideWorkingDirectories` does not exist (S4). DESIGN §7.3 and §7.4 amended: scoped file-tool allows, targeted denies, no `--bare`.
