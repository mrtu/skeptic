# Wave 0 review (independent agent, 2026-12-04)

**Verdict: not ready for G0.** The skeleton, `core` value types, `store` and the S1 result are sound, but the contracts are incomplete where wave 1 consumes them, the fixtures cannot support the acceptance tests assigned to them, and three of four spike conclusions do not follow from their evidence.

Each finding is marked [ran] or [read].

## Blockers

1. **`fixtures/verify.sh` fails on master** (exit 1, not "27/27") [ran]. `fixtures/gh/pr101/golden.md:43` embeds an agent worktree path and `:13` today's date, so it fails again tomorrow. `verify.sh:72` pipes into `while read`, so lint failures are counted in a subshell and lost: with every label inverted it still reports only the golden failure. `verify.sh:67` hard-codes the skill path. Fix: fixed `--reviews-dir`, normalise date/path, `done < <(jq …)`, compare rule codes, `SKEPTIC_SKILL_DIR`.

2. **Fixtures disagree with each other** [ran]. `gh/pr101/pr.json:8` head `a3b7947…`; `git/expected-manifest.json` has `c539087…`, merge-base `438752d…`; review files and `overlay/meta.json` use further SHAs that exist nowhere. WF-1's integration test, ANA-0's golden `facts.json` and the §7.6 "Reviewed at head" assertion cannot all pass. Fix: generate payloads and review files from the manifest, add a consistency check.

3. **`minispring` lost its GraphQL wiring and REST controller** [ran]. Commit `14d8cf2` deleted `ExperimentHandler` and `ExperimentController`; `minispring/expected.json:5,10,15,31` still names them. No `dataFetcher(…, sync(this::m))`, no `@RestController`, no `@Test`, no `maven_install.json` or jars; stubs live under `io.example.third_party`, not the real FQNs. IDX-1's contract run and IDX-2's "one example of each kind" cannot be written.

4. **`fake-claude` cannot drive WF-2 or AI-4** [ran]. `scenarios/success/review.md` fails `review_lint.py` (R002, R022, R030), so "success" ends in repair. It ignores argv, so resume/repair look like a first run. SIGTERM is honoured only after the foreground `sleep` ends, so the cancel test hangs. The canary connection happens after the `result` event, never during a Bash call. No trace carries skill text, `not-a-pr` or the head line §7.6 asserts on. The stream-json shapes are guesses until S5 (`mcp_servers` as strings, top-level `content`, `permission_denials` as `{tool,args}`).

5. **Facts-pack contracts are unwritten but four wave 1 WPs consume them** [read]. `docs/WORK.md` logs `core.facts`, tools `facts`, `ci_log`, `history`, `compile_errors`, `tests_for`, and `ci_logs` in the snapshot as pending. ANA-0, MCP-1, AI-2 and WF-1 are not "ready" by §7.3's own rule.

6. **`contracts/replay-format.md` refuses the skill's own call** [read]. The recorder allow list forbids `gh api` with `-f`/`-F`; `pr_context.sh:200` runs `gh api graphql -f query=… -F owner=…`. Threads would be silently missing from every review (N9 forbids). AI-1's acceptance uses `--fixture`, which makes no `gh` calls, so the test passes anyway. The spec says the allow list "lives in `cli`" but the recorder is a PATH executable owned by `ai`, which may not depend on `cli`. The shim is "python3 -I" there and "POSIX sh, no JSON parsing" in IMPLEMENTATION §6.3. Replaying duplicate keys "in recorded order" needs a counter, and `control/` is not writable. Fix: allow GraphQL queries and refuse mutations, specify the recorder mechanism, pick one shim language, give AI-1 a fake `gh` serving `fixtures/gh`.

7. **`CodeFacts` cannot support go-to-definition, whole-graph diff or paths through lambdas** [read]. `ReferenceFact` has a start column only and there is no `referenceAt`; `CodeIntelContract.definitionAndHoverResolveTheInnermostSymbol` probes inside a declaration, never a use site. No way to enumerate symbols or edges, so `graphDiff(base, head, empty)` and the 50,000-edge path test mean per-symbol queries. `CodeFactsContract` gives the lambda its own references but pins no edge from `main` to the lambda, and `CodeIntelContract` has no lambda: IDX-1 emits none, GRF-1 assumes one, every path to an entry point dies at a lambda. Fix: end column, `referencesIn(path)`, a bulk edge query, a name position on `SymbolFact`, a lambda case in both suites.

8. **S3 did not meet its pass criterion** [ran]. "Tools listed and called from `claude -p`" was never tested and no `spikes/s3/REPORT.md` exists. The chosen `HttpServletMcpTransport` rejects `initialize` for protocol 2025-03-26, 2025-06-18 and 2025-11-25, accepting only 2026-07-28. If the installed CLI negotiates an older revision, every AI job fails "MCP connected". Fix: one live run before APP-5, with the legacy provider in the same jar as fallback.

## Should fix

9. **Settings schema rejects the design's own template** [read]. `permissions` is `additionalProperties: false` without `blockReadsOutsideWorkingDirectories`; the string occurs 67 times in the installed 2.1.322 binary, so the schema probably lags. Fix: a local schema overlay, confirmed in S4.
10. **S4 and S5 are still `todo`** [read]. They gate AI-2, AI-3, the final settings and real traces.
11. **S6's 59% is a regex artefact** [ran]. `GraphQLSchemaCrossCheck.java:83` counts arguments as fields (480 against 306 real); `EntryPointExtractor.java:114` misses 149 calls with a line break after `(`. Fixed, name matching gives about 96%. Zero filters and error handlers are extractor bugs (`extends OncePerRequestFilter`, `@RestControllerAdvice`). Factory fetchers have no evidence. Re-run on S1's ASTs before sizing IDX-2.
12. **S1 "Pass" overstates** [ran]. Numbers reproduce (99.78% strict, 13 s, 2.06 GB). The IntelliJ check is under "Not checked" and M3's exit depends on it. Generation is not in DESIGN §9.2, D4 or the IDX-1 row, was tested on one commit, and its `javac` exits 1 on success. The in-code gate uses the circular counter (`BindingExtractor.java:171-172`). `ImmutablesGenerator.java:49` picks the processor jar by name from the PR's `maven_install.json`: pin by coordinate and sha.
13. **S2's measurements are invalid** [ran]. Taken on the Vite dev server with 27,384 CSP style violations, so Monaco was unstyled. Option B renders three hunks per file (`OptionB.tsx:168`). DESIGN §11.4 still says `default-src 'self'`; no header is served; `check-csp.js` is not in `bin/check` and reads only `dist/index.html`. Fix: decide the policy, re-measure on a production build, add a Playwright zero-violations test.
14. **Most §2.3 conventions have no gate** [ran]. A class in `jobs` with `@Autowired`, `return null`, `Instant.now()`, `new ProcessBuilder` and an unannotated package passed `check`. The internal-package rule skips test and testFixtures code and runs only in `:app:check`. JSpecify is inert (no NullAway).
15. **`./gradlew build` and `:app:bootJar` fail** [ran]. `modules/app/build.gradle.kts:26`: `developmentOnly` devtools has no BOM. Add `bootJar` to `bin/check`.
16. **`bin/check-ownership` has holes** [ran]. A `git mv` out of `core` is not reported; uncommitted and untracked files are ignored; brace globs from the plan are literal; it flags the WP's own brief; `docs/wp/` holds only the template.
17. **Session token is a constant** [ran]. `X-Skeptic: 1` in `openapi.yaml` and `LoopbackOnlyFilter.java:61`, against "per-session header token" in DESIGN §13 and §14.2. GETs skip the `Origin` and `Sec-Fetch-Site` checks. `/mcp` POSTs from `claude` get 403 today.
18. **Overlay tools in `mcp-tools.json` do not match DESIGN §1.5 and §10** [read]. `overlay_flag` is described as a feature-flag note, the CLI flags a symbol's contract. `overlay_learn` takes `section`/`text`, the CLI takes a question and files. `overlay_flow` uses `title` and 500-character notes against "question" and 200. Finding summary is 500 against 300. `ProposalSink.propose` gets no `ReviewScope`, so §10's base-text and per-job checks are impossible.
19. **`mcp-tools.json` is too loose** [read]. Twelve tools have output schema `{"type":"object"}`; no per-tool feature key for flagged advertising (§5).
20. **Missing ports for work that depends only on `core`** [read]. No git grep, log or blame for MCP-1's `grep` and `history`. No pending decisions or dispositions on `FindingQuery`, for ANA-0 and ANA-2. No PR listing on `PrSnapshots`. `PrSnapshot.contextJson` is an opaque string three modules will each parse. `RunningProcess` has no stdin stream, so GIT-1's persistent `cat-file --batch` is impossible. `ProcessSpec` has no output-to-file.
21. **Contract suites pin too little** [read]. `SubmissionSinkContract.baseAnchorsAreCheckedAtTheMergeBase` uses a linear history, so merge-base equals base tip. `InMemoryFindings` compares quoted text with `strip()` and hashes the agent's text, breaking `Anchor.quotedSha256`'s meaning. `GitContract` has no nested `.md`, so `*` semantics are untested. `FileDiff` has no mode fields though GIT-2 needs mode-change goldens. `ProcessRunnerContract` never tests `cleanEnvironment`, `terminate` or closed stdin. `CodeFactsContract` has no overloads, generics, nested types, `this::m`, or a target id for unresolved calls.
22. **OpenAPI lacks endpoints the plan's UI work needs** [read]. Review file content (UI-2); trace slice, canary and replay misses (UI-1); threads and viewed state (UI-3); proposal edit and replace (UI-7). MSW mocks cover `/api/meta` only.
23. **Ownership and build coupling** [read]. Owned globs such as `ai/rundir/**` are neither root nor `.internal`, and nobody owns a module's root API, README or build file. No module declares Jackson, JDT, the MCP SDK or the schema validator; the catalogue's `mcp` alias is not the artefact S3 used; no YAML library for OVL-1. APP-2's PR endpoints need CLI-1 and WF-1, which its row does not list.

## Minor

- Git fixture [ran]: no deleted file or mode change, the rename is exactly `R050`, the build is not isolated from global git config.
- `review-files/` [ran]: no `human pass`, no bare-basename `Where`, no Blocker.
- `overlay/` [read]: a guessed flat layout with no `repo-overlays` subset.
- Javadoc cites `OverlayQueryContract` and `ProposalSinkContract`, which do not exist. `GitObjects.resolve` should pin rejection of `-`-prefixed input.
- No SPA fallback, `mockServiceWorker.js` ships in the bundle, `ops/` is empty, `.playwright-mcp/` is not ignored, `fixtures/STATUS.md` is stale.

## Questions

- Per-job `--shared` clones and anchors read by SHA: what stops `gc` in the main clone pruning force-pushed heads within the 30-day window?
- The per-run canary fires only when the agent calls a shim. Is a run with no `gh` call considered checked?
- WORK.md says the Vertex budget is "no cap" while `CLAUDE.md` requires an agreed budget. Which holds?

## Sound

- `bin/check` green: 94 backend tests, 9 frontend tests, OpenAPI lint clean [ran].
- App binds `127.0.0.1` only, `store` complete, Spotless and test tags behave as claimed, module dependencies match §2.2 [ran].
- Every DESIGN §13 endpoint is in `openapi.yaml`, core enums match it [read].
- Spikes and fixtures contain no netspring source, real review files or personal data [read].
