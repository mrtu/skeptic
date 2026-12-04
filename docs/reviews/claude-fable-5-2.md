# Review of `docs/DESIGN.md` - Claude Fable 5.2

Reviewed: `docs/DESIGN.md`, draft of 2026-12-04 (1,046 lines). Review date: 2026-12-04.

This file follows the reply format in section 21 of the design: Verdict, Issues, Questions, Simplifications. Two extra sections follow: positions on the section 3 decisions, and an evidence appendix so each claim can be re-checked.

**How the claims were checked**

- Read in full: `SKILL.md`, `review_lint.py`, `pr_context.sh`, `lib/common.sh`, `bin/overlay`, and the `learn`, `flag` and `flow` functions of `tools/find.py`.
- Measured: the 215 review files, netspring at `6e42f46d14` (the overlay checkout), Bazel caches on this machine, splash.
- Claude Code behaviour: code.claude.com docs plus local `claude --help` (version 2.1.322). The docs were read through a summarising fetcher, so re-check exact wording before relying on a quote.
- Nothing was run against a model. The skill was not run. No file was changed by the review itself.

Section numbers refer to `DESIGN.md`. File and line references are listed in the appendix.

---

## Verdict

Build with changes, and rethink D9 (sections 7.5 and 14) before fixing the Phase 0 pass criteria. D3 is sound: the docs confirm that `/skill-name` expands in `-p`. The security design does not hold as written, for three reasons:

- The Bash sandbox does not cover the file tools.
- The localhost-only network exception cannot be expressed.
- The sandbox fails open.

Section 7 also contradicts the skill's own scripts in ways that fail silently. Four section 1 claims did not survive checking:

- The review files are not tracked in git.
- There are no `HttpServlet` subclasses in netspring.
- The package prefix is `io.netspring`, not `com.netspring`.
- The overlay checkout is a shallow clone.

---

## Issues

| # | Severity | Section | Issue | Why it matters | Suggested change |
|---|---|---|---|---|---|
| 1 | Blocker | 7.2, 7.4, 7.5, 14.2 | The sandbox covers shell commands only. Read, Edit and Write run outside it. The skill's frontmatter grants bare `Read Write Edit`, which pre-approve paths outside the working directories. `Write(path)` rules never match, and `/abs` anchors at the settings source (`//abs` is absolute). | The "write to the skill's path fails" premise is false. The Edit tool can rewrite `<run>/settings.json`, `<run>/shims/*`, the skill scripts Skeptic runs unsandboxed, and `g_commit`. That is a route to unsandboxed code and breaks N2. Read reaches `~/.config/gcloud`, so 14.2's "Read is limited to cwd and `--add-dir`" is wrong. | Set `permissions.blockWritesOutsideWorkingDirectories` and `blockReadsOutsideWorkingDirectories`. `--add-dir` only `<run>/review`. Keep settings, MCP config, shims and addendum outside every working and writable directory. Add `Edit(//...)` deny rules on the read-only add-dirs. Test each in S4. |
| 2 | Blocker | 7.5, 14.3, 20.2.3 | Docs: on macOS the sandbox blocks everything but its proxy, and `allowLocalBinding` opens every localhost port. "Only `127.0.0.1:7779`" cannot be expressed. | With localhost open, the agent reaches Skeptic's own `/api` (enqueue jobs, export, overlay sync), GitNexus and any DB tunnel. The 14.3 fallback is no boundary: `python3` plus `/opt/homebrew/bin/gh` on PATH. | Give Bash no network at all. Record the `gh` and `linear` calls at `sync` and replay them from files by argv. Offer typed MCP read tools for anything else. MCP needs no sandbox exception. If a live broker must stay, use a per-job Unix socket (`sandbox.network.allowUnixSockets`). |
| 3 | Blocker | 7.3, 7.5, 15 | The sandbox fails open. It is off unless enabled, runs unsandboxed if unavailable unless `failIfUnavailable` is set, and `-p` silently ignores invalid settings files. A matching allow rule also approves an unsandboxed retry. `--setting-sources ""` is undocumented, and bare mode still reads settings files. | A typo in `settings.json` gives an unsandboxed run with `Bash(python3 *)` pre-approved. If user settings load, they allow `Bash(gh api:*)`, `Bash(curl:*)` and `Bash(linear:*)`. netspring tracks `.claude/settings.json`, so a PR could merge `sandbox.excludedCommands` if project settings load. | Prove the sandbox per run: a canary in the shim's first call that kills the job if a TCP connect succeeds. Set `failIfUnavailable: true` and `allowUnsandboxedCommands: false`. Validate settings before launch. Delete `.claude/` and `.mcp.json` from the agent worktree. Refuse to run without a sandbox. |
| 4 | Blocker | 6.1, 7.5 | The broker and refs contradict the skill's first command. `pr_context.sh` calls `gh auth status` (`lib/common.sh:32`), which is not on the allow list. It fetches threads with `gh api graphql -f ... -F ...` (`pr_context.sh:200`), which the `-f`/`-F` rule refuses. It reads `refs/review/<PR>` (`pr_context.sh:103`), but Skeptic fetches into `refs/skeptic/pr/<N>`. | `SKILL.md:20` discards stderr and prints `not-a-pr`, so the skill silently stops treating the run as a PR review. Threads silently read "None". A missing ref turns `Base SHA` into a note, which fails lint R003. | Create `refs/review/<N>` and `origin/<base>` in the job's repo. Serve exactly the calls the scripts make (issue 2). Treat `not-a-pr` in the trace as a job failure. |
| 5 | Major | 1.1, 7.2, 7.7 | The review files are not tracked: `git ls-files _investigations/pr-analysis` returns 0, and all 215 are untracked. | `previous.md` never exists. `--previous <missing>` exits 2 (`review_lint.py:607`). The linter's default silently skips R040-R043, so the ID-permanence checks never run today. There is no git undo after a promotion. | Make `previous.md` a byte copy of the on-disk file at job start, the same bytes hashed for promotion. Use `--no-previous` on a first review. Keep the copy as the backup. |
| 6 | Major | 5.3, 7.1, 9.1 | The head is not pinned. `refs/review/<N>` is shared by all worktrees, and `pr_context.sh` reads `headRefOid` live. Docs: in a linked worktree the sandbox allows writes to the main repo's whole `.git`, except `hooks/` and `config`. | After a head move the file can say "Reviewed at head `<new>`" over an old diff. The agent can also move refs or delete objects in Skeptic's clone. | Use a per-job `git clone --shared` with pinned refs. Serve GitHub data from the sync snapshot. Check at reconcile that `Reviewed at head` equals the job's head. Never run git inside agent-writable directories. |
| 7 | Major | 7.4 | The output path is overridden by prompt only. `pr_context.sh:37` already honours `REVIEWS_DIR`. The scripts also `mktemp` under `TMPDIR` (`lib/common.sh:70`). | Without `REVIEWS_DIR` the script tells the agent "Exists at `<real path>`, rewrite it in place", against the addendum. With issue 1 unfixed, that write succeeds. | Set `REVIEWS_DIR=<run>/review` and a writable `TMPDIR`. Change `SKILL.md:36` to "save to the path in the Review file section". |
| 8 | Major | 7.1, 7.3, 20.2.1 | `--bare` drops the project CLAUDE.md files a manual run loads (root 47 lines, `polymon` 79, `firewatch` 281). Skill discovery under bare is contradictory: the headless page says skipped, `--help` says `/skill-name` resolves. A bundled `/code-review` exists. `mcp.json` lacks the `mcpServers` wrapper, and invalid entries are skipped silently. | F5 "same standards" is not met. A run could use the bundled skill, or no MCP, and still "succeed" because 7.7 accepts the file alone. | Append CLAUDE.md from the merge-base, not the head, for the touched layers. Assert from `system/init` that the personal `code-review` loaded and `skeptic` connected, and fail before spending if not. Add both to the S5 criteria, and test `--tools` without `Skill`. |
| 9 | Major | D8, 7.7, 7.8, 12 | `finding.id` is the file ID, but rule findings, "submitted only" drafts and human-added findings exist before they have one. Unexported edits are invisible to a re-review. A review at head A, a review at head B and an export can all target one file. | A human-added `W5` and the agent's `W5` collide. The agent re-raises voided findings. The hash check then fails after the money is spent. | Use a surrogate key, and assign the file ID at promotion. Allow one writer per PR. Make a review start by exporting pending edits. Queue, don't fail. |
| 10 | Major | 7.8 | Export is not a surgical edit under the linter. The newest log entry must be `initial review` or `re-review`, with a row and rationale for every ID (R022, R025). Voided findings must leave Findings (R024). An ID keeps its letter and section for life (R014, R041). | "Change severity" cannot move a block. 75 of the 215 files fail lint today, so export on those is blocked. | Specify export as writing a full log entry. Add a `human pass` kind to the linter. Record severity changes as a log row plus a Skeptic field. Treat lint-failing files as read-only imports. |
| 11 | Major | 14.1, 14.2 | "No outbound channel" is wrong. Agent-written Markdown is rendered in the UI, where a remote image URL is an exfiltration channel and raw HTML can call the API. Review files and overlay notes are later read by unsandboxed sessions. | An injection can persist in an overlay note or review file and act later with full permissions. That defeats the sandbox by time-shift. | Set a CSP of `default-src 'self'`, block remote images and sanitise. Hold overlay writes for approval and cap free-text lengths. Say in 14.3 that review files are untrusted input to later runs. |
| 12 | Major | D10, 10 | `overlay flow` replaces any flow with the same question (`find.py:1007`). `learn`, `flow` and `flag` have no lock, journal or provenance. Only `findings.json` has them. `flag` only checks for a `file:line`-shaped string (`find.py:965`). Writes apply immediately, and the clean-tree check is taken at first write. | An agent can overwrite curated flows. Cancelled, failed or verifier-rejected work leaves writes behind. `overlay push` at job end copies the user's concurrent edits, and shared `meta.json` and `index.json` get committed with them. | Validate at submit and queue in SQLite. Apply, push and commit in one short step at job end, after verify and a fresh clean check. Reject any flow whose question already exists. |
| 13 | Major | D4, 9.2, 9.3, 12 | References keyed by blob cannot be right, because resolution depends on other files. Packages are `io.netspring.polymon...` under `polymon/...`, so no directory is a source root. Batches of 200 probably won't resolve across batches (inferred from the layout, not tested). | The same blob binds to different targets at base and head, which are the edges `call_graph_diff` exists to show. | Bind each commit in one `createASTs` call (1,848 files). Key declarations by blob and references by commit. Fix the `com.netspring` example in 9.3. |
| 14 | Major | 1.4, 9.5 | Three entry-point gaps (detail below the table): the Servlet kind is empty, 191 of 277 type-field fetchers are factory calls the extraction rule misses, and several kinds are missing. | Changes to shared fetchers, filters or wrappers show "no entry points reached" although they touch every request. | Drop Servlet. Resolve factory calls to the lambda they return and list all fields bound to it. Add filters, advice and migrations. Mark wrappers as cross-cutting. |
| 15 | Major | 5.3, 5.5, 5.6, 7.9, 7.10 | Ask forks the whole review transcript, so a 1 USD budget can go before the first answer. Docs: the budget counts only the current call and can overshoot. Transcripts expire after 30 days. The worktree is deleted, though repair, resume and ask need it. Dedup on (type, PR, head) merges distinct asks. | Spend per review is unbounded across repair, resume and ask. Ask fails on older reviews. | Keep a cumulative cap per review in Skeptic. Start Ask as a fresh session with the review file and selection. Recreate the worktree on demand. Add a params hash to the dedup key. State that verify and ask run under the same sandbox. |
| 16 | Minor | 9.2, 20.2.4 | There are 35 Bazel output bases on this machine, so "the existing output base" is ambiguous. | The classpath would track one worktree's state, not the indexed commit. | Read `maven_install.json` at the indexed commit and take jars by sha256 from the repository cache. 424 of 426 are present under `/private/var/tmp/_bazel_<user>/cache/repos/v1/content_addressable/sha256/`. |
| 17 | Minor | 7.3 | `ProcessBuilder` does not expand `~`. `Bash(~/.claude-optz/.../scripts/*)` will not match the `$CLAUDE_CONFIG_DIR/...` text the skill runs. | Rules silently don't match. | Use absolute paths. Write file rules as `Edit(//abs/**)`. |
| 18 | Minor | 7.7 | Of 1,152 `Where` lines, 1,104 have a `file:line` and only 854 a directory path. `Where` carries no commit. | Derived anchors are ambiguous by basename, and stale for carried-forward findings. | Resolve the basename within the PR's changed files. Anchor at the head of the log entry where the block last changed, then re-map. |
| 19 | Minor | 19 (S1) | "90% of call sites resolved" is inflated by JDK calls. | S1 can pass with a poor netspring-to-netspring graph. | Measure call sites whose receiver type is declared in netspring, plus about 20 methods checked against IntelliJ. Generated code is a small risk: 37 files use `@Value.Immutable`. |
| 20 | Minor | 7.3 | `pr-analysis/~/.aws/credentials` exists (1,355 bytes, in a literal `~` directory, contents not read). `--add-dir pr-analysis` exposes it to Read, and so to Vertex. | It is a credential leak path, and proof that an unexpanded `~` already bit once. | Remove the stray directory. Add only the single review file's directory. |
| 21 | Minor | 15 | Missing failure modes: sandbox not active, MCP entry skipped, wrong or no skill loaded, `not-a-pr` fallback, session expired, `permission_denials` in the result, overlay checkout refreshed mid-job. | Each one looks like success today. | Add a row for each, with detection from `system/init` and the `result` event. |

### Detail for issue 14

From the 598 `.dataFetcher(` calls and greps at `6e42f46d14`:

- **Servlets.** No class extends `HttpServlet`, and `PublicApiServlet` does not exist. The "32 files" in 1.4 matches the 31 files that import the servlet API.
- **Query and Mutation.** 293 of 297 fetchers are method references, so S6's 95% is reachable.
- **Type fields.** 191 of 277 are `sync(commonFetchers_.x(...))` factory calls, which 9.5 does not cover. That includes its own example, `Experiment.org`.
- **Missing kinds.** 7 servlet filters, 6 exception-handler or advice classes, 11 Flyway Java migrations, lifecycle callbacks, and `new Thread`.
- **Wrappers.** `CommonFetchers.sync` and `async` wrap 571 fetchers (`polymon/handlers/graphql/CommonFetchers.java:164-168`). A change there reaches every field, but the graph would show only `updateWiring` callers.
- **Not present, so no kind needed.** `@Controller`, `@Scheduled`, Kafka consumers, gRPC services, websockets.

### Is the 14.3 fallback acceptable?

No. Unattended, it is weaker than today's manual run, where a human watches. Today's manual run is itself exposed: the user settings pre-approve `Bash(gh api:*)`, which can POST. With no-network Bash and replayed data the fallback is not needed. If the sandbox cannot start, the job should refuse to run.

---

## Questions

1. Which `gh` and `linear` calls does the agent make beyond those in `pr_context.sh` and `rebase_check.sh`? If none in three S5 traces, the live broker can go. This settles D9.
2. Will small skill edits be accepted (path wording, a `human pass` log kind)? If yes, several addendum overrides disappear and "same skill" stays true.
3. Should review files be committed in netspring-extra? The repo has a GitHub remote, so committed agent text can leave the machine by the user's own push. It also decides whether lint can use `HEAD`.
4. May SQLite hold review state the file cannot (severity overrides, verifier verdicts, acceptance)? If N8 means "no loss both ways", those need a home in the file.
5. Can the overlay take a `proposed` state for `learn` and `flow`, like `reported` for findings? That decides 20.3.2. Suggested start: approve-then-apply, with D10 settled by the acceptance rate over the first 20 reviews.
6. Should a rejected verdict feed the next re-review through `plan()`? Otherwise the agent re-argues it. On 20.3.1 the suggestion is to keep verdicts out of the file.
7. For 20.3.3, what do cost and recall look like at `high` versus `xhigh` on the three S5 PRs?

---

## Simplifications

- **Replace the live broker with record-and-replay shims.** This removes the argv allow-list parser, the localhost exception, the shim token and the head-move inconsistency.
- **Ship the headless review before the JDT index.** Stage, lint, promote and cost need no index, and 7.7 already says the file alone is enough. This de-risks S4 and S5, the two riskiest spikes, first.
- **Full index per commit.** Drop blob-level incremental resolution, the index worktree LRU and Yen's algorithm. Breadth-first search with "expand" is enough at 1,848 files.
- **Defer GitNexus to Phase 5.** It adds a fourth confidence tier and a licence question for a stale, single-commit graph.
- **Defer verify and the forked Ask.** Add them after the review job is stable.
- **Start rules as signals only.** That removes rule-finding identity and one merge case from 7.7. Promote a rule once it has a track record.
- **Approve-then-apply for the overlay.** It removes the clean-tree bookkeeping, the per-job cap and the duplicate heuristics.
- **Keep the trace in `trace.jsonl` only.** Store a summary and offsets in SQLite, not the full `job_event` payloads.

---

## Positions on the section 3 decisions

| # | Position | Alternative | Evidence that would settle it |
|---|---|---|---|
| D1 | Agree | - | - |
| D2 | Agree | - | - |
| D3 | Agree, with start-up assertions (issue 8) | - | S5: `system/init` lists the personal `code-review` and the `skeptic` MCP server under the exact flag set |
| D4 | Agree on JDT. Disagree on blob-keyed references and batching (issue 13) | One `createASTs` batch per commit. Declarations by blob, references by commit | S1: time and heap for a full single-batch bind of master. Resolution rate on netspring-declared receivers |
| D5 | Agree, subject to S2 | A light stacked diff with Monaco only for the focused file | S2 as written |
| D6 | Agree | - | - |
| D7 | Agree | - | - |
| D8 | Agree on the split. It drifts without a surrogate key and a single writer (issues 9, 10) | Surrogate key, file ID assigned at promotion, one writer per PR | A round trip of: human add, re-review, export, manual `/code-review`, with no ID collision and lint clean |
| D9 | Disagree | No network for Bash. Record-and-replay shims plus typed MCP read tools. File tools confined by `blockWritesOutsideWorkingDirectories` and deny rules | Docs already say localhost is all-or-nothing. S5: inventory of `gh` and `linear` calls in three traces. S4: a canary proves the sandbox per run |
| D10 | Disagree on "automatic" | Queue during the job, approve-then-apply at the end | Acceptance rate of proposals over the first 20 reviews |

---

## Appendix A - evidence and how to re-check it

Paths used below:

```
SKILL=~/.claude-optz/skills/code-review
EXTRA=/Users/joao.rodrigues/IdeaProjects/netspring-extra
NS=$EXTRA/_repo_overlays/netspring          # netspring at 6e42f46d14, shallow clone
OV=/Users/joao.rodrigues/IdeaProjects/repo-overlays
```

### A.1 Skill and scripts

| Claim | Where |
|---|---|
| Frontmatter grants bare `Read Glob Grep Write Edit` and `Bash(python3 *)` | `$SKILL/SKILL.md:5` |
| Preamble runs `pr_context.sh`, discards stderr, prints `not-a-pr` on failure | `$SKILL/SKILL.md:20` |
| Output path is hard-coded for new reviews | `$SKILL/SKILL.md:36` |
| Diffs are read from `refs/review/<PR>` | `$SKILL/SKILL.md:24-26`, `:240`, `:245`, `:253` |
| `REVIEWS_DIR` env is honoured, also `--reviews-dir` and `--no-fetch` | `$SKILL/scripts/pr_context.sh:37`, `:44`, `:48` |
| `gh auth status` is required before anything else | `$SKILL/scripts/pr_context.sh:67`, `$SKILL/scripts/lib/common.sh:30-33` |
| PR head is fetched into `refs/review/<PR>` | `$SKILL/scripts/pr_context.sh:103` |
| Missing ref makes `Base SHA` a note | `$SKILL/scripts/pr_context.sh:116-118`, `:391` |
| Threads use `gh api graphql -f query=... -F ...`, failures are silent | `$SKILL/scripts/pr_context.sh:200-204` |
| Stack walk uses `gh pr list --head/--base` | `$SKILL/scripts/pr_context.sh:142` |
| Scratch directory is created under `TMPDIR` | `$SKILL/scripts/lib/common.sh:69-73` |
| `rebase_check.sh` also fetches and calls `gh pr view` | `$SKILL/scripts/rebase_check.sh:61`, `:74` |
| A fixture mode exists for offline payloads | `$SKILL/scripts/pr_context.sh:20`, `:49`, `:95-100`, `:135-141` |

### A.2 Linter

| Claim | Where |
|---|---|
| Log entry kinds are `initial review` or `re-review` only | `$SKILL/scripts/review_lint.py:57-61` |
| Default previous version is `git show HEAD:<path>`, `None` if untracked | `$SKILL/scripts/review_lint.py:525-536` |
| A missing `--previous` file exits 2 | `$SKILL/scripts/review_lint.py:603-609` |
| No committed previous version skips R040-R043 with a note | `$SKILL/scripts/review_lint.py:611-613` |
| R014: an ID sits under its own letter's section for life | `$SKILL/scripts/review_lint.py:366-373` |
| R022: every ID needs exactly one row in the newest entry | `$SKILL/scripts/review_lint.py:400-411` |
| R024: Findings section and Open/Regressed dispositions must agree | `$SKILL/scripts/review_lint.py:430-439` |
| R041: a letter change is an error | `$SKILL/scripts/review_lint.py:483-499` |
| R015: a `Where` with no `path:line` is only a warning | `$SKILL/scripts/review_lint.py:375-379` |

### A.3 Review file corpus

Run from `$EXTRA`, with `D=_investigations/pr-analysis`:

```
ls $D/*_pr_*_review.md | wc -l                                              # 215
git ls-files $D | wc -l                                                     # 0
git ls-files --others --exclude-standard $D | grep -cE '_pr_[0-9]+_review\.md$'   # 215
grep -lE '^\| *Review metadata' $D/*_review.md | wc -l                      # 151
grep -hE '^#{5} [0-9]{3,6}-[BWSN][0-9]+' $D/*_review.md | wc -l             # 1143 finding headings
grep -hE '^\s*- \*\*Where:?\*\*' $D/*_review.md | wc -l                     # 1152
grep -hE '^\s*- \*\*Where:?\*\*' $D/*_review.md | grep -cE '[A-Za-z0-9_./-]+\.[a-z]+:[0-9]+'                 # 1104
grep -hE '^\s*- \*\*Where:?\*\*' $D/*_review.md | grep -cE '[A-Za-z0-9_.-]+/[A-Za-z0-9_./-]+\.[a-z]+:[0-9]+'  # 854
```

Lint pass rate (read-only, one run per file with `--no-previous --json`): 140 clean, 75 with errors.

Other facts:

- No PR number has more than one review file.
- `$D/~/.aws/credentials` exists: 1,355 bytes, mode 600, dated 2026-03-25. Contents were not read.
- The repo has a GitHub remote.

### A.4 Overlay

| Claim | Where |
|---|---|
| `push` copies every owned file from the checkout, no commit | `$OV/bin/overlay:205-216` |
| `status` returns exit 1 when anything differs | `$OV/bin/overlay:141-169` |
| `learn` checks only that each file exists, then rewrites `meta.json` | `$OV/tools/find.py:883-936` |
| `flag` checks note length and a `file:line`-shaped token, then rewrites `index.json` | `$OV/tools/find.py:950-976` |
| `flow` checks file existence only. Symbol and note are free text. A repeated question is replaced | `$OV/tools/find.py:979-1012`, replacement at `:1007` |
| Only the findings log takes an exclusive lock and records session context | `$OV/tools/findings.py:143-171`, `:214-235` |
| `OVERLAY_CHECKOUT_BASE` redirects the checkout, useful for tests | `$OV/bin/overlay:76` |

State at review time: `repo-overlays` at `4045f33` and clean. The netspring checkout is at `6e42f46d14`, clean, and shallow (`git -C $NS rev-parse --is-shallow-repository` prints `true`). All 43 `meta.json` files carry `sourceHash` `6e42f46d14`.

### A.5 netspring at `6e42f46d14`

Counts, run from `$NS`. Note that `git grep -E` on macOS does not support `\b`, so word boundaries are written as character classes or `-w`.

```
git ls-files '*.java' | wc -l                                        # 1848
git ls-files '*.ts' '*.tsx' | wc -l                                  # 4204
git ls-files '*.graphql' '*.graphqls' | wc -l                        # 85
git grep -lE 'extends AbstractGraphQLHandler' -- '*.java' | wc -l    # 39
git grep -lE 'void updateWiring\(' -- '*.java' | wc -l               # 40
git grep -hE '\.dataFetcher\(' -- '*.java' | wc -l                   # 598 (24 of them in 4 test files)
git grep -lwE 'extends (Http|Generic)Servlet' -- '*.java' | wc -l    # 0
git grep -lE 'PublicApiServlet' | wc -l                              # 0
git grep -lE 'import (javax|jakarta)\.servlet' -- '*.java' | wc -l   # 31
git grep -lE '@RestController' -- '*.java' | wc -l                   # 37 outside tests
git grep -lE '@Value\.Immutable' -- '*.java' | wc -l                 # 37
git ls-files '*.java' | grep -c '/io/netspring/'                     # 0, no conventional source root
grep -m1 '^package ' polymon/handlers/graphql/ExperimentHandler.java # package io.netspring.polymon.handlers.graphql;
```

Other counts, excluding test paths: 7 servlet filter classes, 6 files with `@ExceptionHandler` or `@ControllerAdvice`, 11 Flyway Java migrations, 8 files with lifecycle callbacks, 6 with `new Thread(`, 16 using reflection. Zero for `@Controller`, `@Scheduled`, Kafka consumers, gRPC `ImplBase` and websocket handlers. Spring is in use: 159 files with stereotypes, 54 with `@Bean`.

Fetcher shapes over the 574 calls inside the 40 handler files, by the type named in the nearest preceding `newTypeWiring("<Type>")`:

| Parent type | Shape | Count |
|---|---|---|
| Query or Mutation | `sync/async(this::m)` | 292 |
| Query or Mutation | lambda | 3 |
| Query or Mutation | `X::m` | 1 |
| Query or Mutation | other | 1 |
| Type field | factory call, such as `sync(commonFetchers_.app(...))` | 191 |
| Type field | `this::m` | 74 |
| Type field | other | 8 |
| Type field | lambda | 4 |

Every `newTypeWiring` argument is a string literal, and so is every field name. Wrappers over all 598 calls: `sync` 452, `async` 116, `CommonFetchers.sync` 2, `CommonFetchers.async` 1.

The classifier that produced the table:

```python
import re, subprocess, collections
files = subprocess.run(['git', 'grep', '-lE', r'void updateWiring\(', '--', '*.java'],
                       capture_output=True, text=True).stdout.split()
tab = collections.Counter()
for f in files:
    src = open(f, encoding='utf-8', errors='replace').read()
    tw = [(m.start(), m.group(1)) for m in re.finditer(r'newTypeWiring\(\s*"([^"]+)"', src)]
    for m in re.finditer(r'\.dataFetcher\(\s*("[^"]*"|[^,]+),', src):
        prev = [t for p, t in tw if p < m.start()]
        typ = prev[-1] if prev else '?'
        root = 'Query/Mutation' if typ in ('Query', 'Mutation', 'Subscription') else 'type field'
        rest = ' '.join(src[m.end():m.end() + 160].split())
        if re.match(r'^(\w[\w.]*\()?this::', rest): s = 'this::m'
        elif re.match(r'^(\w[\w.]*\()?[A-Za-z_][\w.]*::', rest): s = 'X::m'
        elif re.match(r'^(sync|async|CommonFetchers\.\w+)\(\s*(\(?\w*\)?\s*->)', rest) \
                or re.match(r'^\(?\w*\)?\s*->', rest): s = 'lambda'
        elif re.match(r'^(sync|async)?\(?\s*\w+\.\w+\(', rest): s = 'factory call'
        else: s = 'other'
        tab[(root, s)] += 1
for k, v in sorted(tab.items(), key=lambda kv: -kv[1]):
    print(v, k)
```

Project context a manual run loads and `--bare` skips: `CLAUDE.md` (47 lines), `polymon/CLAUDE.md` (79), `firewatch/CLAUDE.md` (281). netspring also tracks `.claude/settings.json` (four `permissions.allow` entries) and about 20 skills under `.claude/skills/`.

### A.6 Classpath

- `$NS/maven_install.json` lists 428 artifacts. 426 carry a jar sha256.
- 424 of those 426 exist at `/private/var/tmp/_bazel_<user>/cache/repos/v1/content_addressable/sha256/<sha>/file`.
- `ls -d /private/var/tmp/_bazel_<user>/*/external | wc -l` gives 35 output bases.
- `.bazelrc` sets `--java_language_version=21`.

### A.7 User configuration (`~/.claude-optz`)

Only the shape was read, plus the permission rule texts:

- `settings.json` has 64 allow rules, 1 deny and 20 ask. The allow list includes `Bash(gh api:*)`, `Bash(curl:*)`, `Bash(linear:*)`, `Bash(python3:*)` and `Read(~/IdeaProjects/**)`. The ask list covers `gh pr comment`, `gh pr review`, `gh pr edit` and `git push`.
- It defines hooks for ten events and an `env` block that includes `CLAUDE_CODE_FILE_READ_MAX_OUTPUT_TOKENS`.
- `CLAUDE.md` is 59 lines with a `## Writing Style` section at line 3.
- `~/.claude-self/skills` is a symlink to `~/.claude-optz/skills`, so there is one copy of the skill.
- `~/.local/bin/g_commit` is `git commit "$@"`.

### A.8 Claude Code documentation

Each line is a claim the review relies on, with the page it came from. Pages are under `https://code.claude.com/docs/en/`. Re-check wording before quoting.

| Claim | Page |
|---|---|
| `/skill-name` in the prompt string expands in `-p` | `headless` |
| Bare mode skips auto-discovery of hooks, skills, commands, subagents, MCP servers, auto memory and CLAUDE.md | `headless` |
| Local `--help` for `--bare` says "Skills still resolve via /skill-name" | local `claude --help`, 2.1.322 |
| Bare mode still reads settings files and their permission rules | `headless` |
| With `--add-dir`, bare mode loads skills from that directory's `.claude/skills/` | `headless` |
| A bundled `/code-review` skill exists. A personal skill of the same name wins "in a local terminal session" | `skills`, `commands` |
| Skill `allowed-tools` grants permission for the turn and does not restrict | `skills` |
| Rules are evaluated deny, then ask, then allow | `permissions` |
| A bare `Read` or `Edit` allow rule pre-approves paths outside the working directories | `permissions` |
| `//path` is absolute. `/path` is relative to the settings source | `permissions` |
| `Write(path)` rules do not match. Use `Edit(path)` | `permissions` |
| `blockReadsOutsideWorkingDirectories` and `blockWritesOutsideWorkingDirectories` confine the file tools in every mode | `permissions` |
| Bash allow and deny patterns are not a security boundary | `permissions` |
| In `-p`, a call that needs approval is denied and the run continues. Denials are listed in `permission_denials` | `headless` |
| `--setting-sources` takes `user`, `project`, `local`. An empty string is not documented | `cli-reference` |
| The sandbox covers shell commands only. File tools, MCP servers and hooks run outside it | `sandboxing` |
| A `denyRead` entry does not stop the Read tool | `sandboxing` |
| The sandbox is off by default. If it cannot start, commands run unsandboxed unless `failIfUnavailable` is set | `sandboxing`, `settings-reference` |
| On macOS only the sandbox proxy is reachable. `allowLocalBinding` allows any localhost port | `sandboxing` |
| `allowUnixSockets` lists Unix socket paths sandboxed commands may use on macOS | `settings-reference` |
| An allow rule that matches a command also approves an unsandboxed retry. `allowUnsandboxedCommands: false` disables the retry | `sandboxing` |
| In a linked worktree the sandbox allows writes to the main repository's `.git`, except `hooks/` and `config` | `sandboxing` |
| Default read scope is most of the machine, including credential files | `sandboxing` |
| Sandbox filesystem keys use plain absolute and `~/` paths, unlike permission rules | `sandboxing` |
| "Settings files that fail validation are silently ignored" in `-p` | local `claude --help` |
| `--fork-session` exists, for use with `--resume` or `--continue` | `cli-reference`, local `--help` |
| A session ID is searched in the current project, its worktrees, then other projects. Transcripts are kept 30 days by default | `sessions` |
| `--max-budget-usd` can be passed by actual spend, and counts only the current call's spend | `cli-reference`, `agent-sdk/cost-tracking` |
| Cost figures are client-side estimates from a bundled price table | `agent-sdk/cost-tracking` |
| `.mcp.json` uses a top-level `mcpServers` object. `--mcp-config` entries that fail validation are skipped and the run continues | `mcp`, `headless` |
| `mcp__server` and `mcp__server__*` both match all tools of a server in allow rules | `permissions` |
| `xhigh` is a valid effort on Opus 5.5. `claude-opus-5-5` is the documented Vertex form. `CLOUD_ML_REGION=global` is supported | `model-config`, `google-vertex-ai` |

### A.9 splash

Confirmed as described in 1.3: Spring Boot 4.1.1, Java 25, GraalVM native plugin, SQLite with Flyway, `CliRunner` over `ProcessBuilder` with stdin from `/dev/null`, and a `LoopbackOnlyFilter` that checks `Host`, `Origin` and `Sec-Fetch-Site`.

---

## Appendix B - not verified

- The `claude-optz` shell function and its environment (1.7). No definition was found in `~/.zshrc`, `~/.zprofile` or `~/.zshenv`.
- Whether the sandbox is active under `-p --bare` with `--settings`. The docs are silent.
- Whether the `SKILL.md:20` preamble command runs inside the sandbox.
- Whether `/skill-name` expands when `--tools` omits `Skill`. The docs are silent.
- Whether skill-turn `allowed-tools` grants are subject to the deny-first ordering. The docs imply it and do not state it.
- Whether the macOS keychain is reachable from a sandboxed command.
- How JDT resolves types across `createASTs` batches when package and directory do not match. Issue 13 infers the problem from the layout.
- Master at `ef82fad3a0`. All netspring measurements are at `6e42f46d14`, two days older.
- Token counts and cost of a forked Ask. Issue 15 is an argument from mechanism, to be measured in S5.
