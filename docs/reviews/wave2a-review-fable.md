# Wave 2a review - GIT-2, AI-3, MCP-1, WF-1

Reviewed `47c0ea3^..a78fd2a` by reading the code paths end to end and running the build, tests and throwaway experiments. Builds and experiments ran in a worktree at `c73d4cd`, which differs from `master` (`f66f2b6`) only in docs. "Confirmed" means I ran something that showed the defect. "Confirmed by reading" means I traced the code but did not execute the scenario.

The three findings that matter most:

- **WF-1 blocker:** sync runs the user's `pr_context.sh` unsandboxed with its working directory in a checkout of the PR head, and the script's `python3 -` heredoc imports `json` from that directory. A PR can execute code with the user's credentials.
- **GIT-2 high:** the diff parser does not decode git's C-quoted paths. One non-ASCII file name in a PR makes `DiffSource.diff` throw and makes every line mapping between the two commits come back empty.
- **WF-1 high:** `rebase_check.sh` is recorded with arguments the agent never uses, so the `gh` call the skill's own invocation makes is missing from the replay on every re-review.

## GIT-2 - diff and line mapping

### G1. High - C-quoted paths in the `diff --git` header are never decoded
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/diff/UnifiedDiffParser.java:23-24`, `:67-68`, `:271-273`
- **Defect:** the header regex captures the text inside the quotes, then `unquotePath` only decodes strings that still start and end with a quote, so the escapes stay raw and `RepoPath.of` rejects the backslash.
- **Scenario:** a PR modifies `café.txt`. Git prints `diff --git "a/caf\303\251.txt" "b/caf\303\251.txt"`. `DiffSource.diff` throws `IllegalArgumentException: backslash in path: caf\303\251.txt`. The sync `diff` and `facts` stages fail, so any PR author can make a PR unsyncable with one file name.
- **Fix:** run `git diff -z --raw` or `--name-status -z` for paths, or pass `-c core.quotePath=false` and still decode `\t`, `\n`, `\"` and `\\`. Decode from the full quoted token.
- **Confirmed:** yes, with a temp repo through `GitModule.diffs(...)`.

### G2. High - `LineMapper` swallows the parser failure and reports "unmappable" for every file
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/mapping/RealLineMapper.java:86-89`
- **Defect:** `catch (IllegalArgumentException)` is meant for "commits share no history", but it also catches the `RepoPath` failure from G1 and a `git diff` timeout.
- **Scenario:** in the G1 repo, mapping line 1 of the untouched `plain.txt` returns `Optional.empty`. After a push that touches any non-ASCII path, every anchor in the PR is reported as changed.
- **Fix:** have `RealDiffSource` throw a specific exception for unknown commits and catch only that. Let parse errors and timeouts propagate.
- **Confirmed:** yes.

### G3. High - octal escapes are decoded one byte per char, so renames get mojibake paths
- **Where:** `UnifiedDiffParser.java:299-300`
- **Defect:** `(char) code` treats each UTF-8 byte as a Latin-1 character.
- **Scenario:** `git mv café.txt naïve.txt` yields `basePath=cafÃ©.txt`, `headPath=naÃ¯ve.txt`. The mapper finds no entry for `café.txt`, treats it as unchanged, and returns an identity mapping at the old path, which no longer exists at the target commit.
- **Fix:** collect the bytes and decode them as UTF-8.
- **Confirmed:** yes.

### G4. Medium - unquoted paths containing ` b/` are split in the wrong place
- **Where:** `UnifiedDiffParser.java:23-24`. The `---` and `+++` lines are skipped at `:149`.
- **Defect:** the greedy regex splits at the last ` b/`, and the unambiguous `---`/`+++` lines are ignored.
- **Scenario:** a PR edits `x b/c.txt`. The parser returns `basePath=x b/c.txt b/x`, `headPath=c.txt`. The diff is attributed to a file that may not exist, and `LineMapper` returns an identity mapping for the changed line 1. The path is PR-controlled.
- **Fix:** take paths from `---`/`+++` or `rename from/to` when present. For header-only entries, use the fact that both halves are equal for non-renames, or use `-z --raw`.
- **Confirmed:** yes.

### G5. Medium - the "C-quoted path" golden test does not test a quoted path
- **Where:** `modules/git/src/test/java/dev/joao/skeptic/git/internal/diff/DiffGoldenTest.java:117` and `:136`
- **Defect:** `pathWithNonAsciiQuoting` uses `path-with-dashes.txt` and `pathWithSpecialChars` uses `file+special=chars.txt`. Git quotes neither.
- **Scenario:** the acceptance item passes trivially, which is how G1, G3 and G4 shipped. The tests are also not goldens: `modules/git/src/test/resources/diff/` does not exist and the assertions are loose (`hunks().isNotEmpty()`).
- **Fix:** add cases for non-ASCII, tab, quote, a ` b/` directory and a renamed non-ASCII file, each asserting the whole `FileDiff`.
- **Confirmed:** by reading.

### G6. Low - the mapping property tests can pass with a mapper that maps nothing
- **Where:** `modules/git/src/test/java/dev/joao/skeptic/git/internal/mapping/LineMappingPropertyTest.java:54`, `:90`, `:106`
- **Defect:** the text assertion sits inside `if (mapped.isPresent())`.
- **Scenario:** a mapper that always returns empty passes `unchangedLinesMapsToSameText`. The edits never insert lines, the seed is `System.nanoTime()` and is not printed, and `mappingRangePreservesConsecutiveness` repeats one fixed case five times.
- **Fix:** compute the expected unchanged set with `LineDiff`, assert those lines are present, add insertions, and log the seed.
- **Confirmed:** by reading.

### G7. Low - binary files map as unchanged, and every `map` call diffs the whole repository
- **Where:** `RealLineMapper.java:36`, `:59`
- **Defect:** a changed binary file has no hunks, so its "lines" map as identity. Each call runs an unscoped `git diff from to` with a 30 s timeout and unbounded output.
- **Scenario:** remapping 50 anchors across a force-push onto a new master runs 50 full-tree diffs. A timeout becomes "unmappable" through G2.
- **Fix:** return empty for binary files and cache the `PrDiff` per `(from, to)`.
- **Confirmed:** by reading.

**What holds up:** SHAs are typed, revisions come before `--`, and `--no-ext-diff --no-textconv` with `GitEnv.secure()` is used everywhere. `RealGitObjectsTest` ran the whole `GitContract` with nothing skipped. No-newline, mode change, plain renames and force-push mapping behaved correctly in my runs.

## AI-3 - stream parser, assertions, trace writer

### A1. Medium - a run of blank lines overflows the stack
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/stream/StreamParserImpl.java:149-152`
- **Defect:** an empty line is skipped by recursing into `readNext()`.
- **Scenario:** 20,000 consecutive `\n` bytes (20 KB) throw `StackOverflowError` on the default stack. 5,000 pass. This breaks the "never thrown" acceptance item.
- **Fix:** loop instead of recursing.
- **Confirmed:** yes.

### A2. Medium - lines are buffered without a size limit
- **Where:** `StreamParserImpl.java:103-127`
- **Defect:** a line is read into a `ByteArrayOutputStream` until `\n`, then copied to a `String`, then held again in `ParseProblemEvent.line`.
- **Scenario:** an agent tool result of hundreds of MB, or a stream with no newline, is held three times and can exhaust the heap of the JVM that also serves the UI.
- **Fix:** cap the line length (for example 32 MiB), skip to the next newline, and emit a `ParseProblemEvent` with a bounded excerpt.
- **Confirmed:** by reading.

### A3. Medium - "no unexpected tools" only checks MCP tools from other servers
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/stream/StartupAssertions.java:56-64`
- **Defect:** there is no parameter for the expected built-in tools, no check for extra `mcp__skeptic__*` tools, and no check on other entries in `mcp_servers`.
- **Scenario:** `system/init` lists `WebFetch`, `WebSearch` or `Task` because `--tools` was dropped or changed by a CLI update. `check` returns no failure and the job runs with a wider tool surface than DESIGN §7.3 allows.
- **Fix:** take the expected built-in set and the exact MCP tool set, and fail on any difference and on any other server.
- **Confirmed:** by reading.

### A4. Medium - no real trace covers the passing start-up path
- **Where:** `fixtures/stream-json/manifest.json`, `modules/ai/src/test/java/dev/joao/skeptic/ai/stream/StreamParserTest.java:73`
- **Defect:** the brief's "`skeptic` connected with one MCP tool call" trace and the cheap error result are missing. All six traces expect the same single code, `MCP_NOT_CONNECTED`.
- **Scenario:** the `connected` status string, the `mcp__skeptic__*` naming and array-shaped MCP tool results are unverified against real output. If the CLI reports a different status string, every real job aborts at start-up and no test notices. The manifest records what the implementation returned, so it is a golden echo. The README does list the gap under "Still unseen".
- **Fix:** capture the connected trace now that `/mcp` exists, and add a scenario whose expected outcome is no failures.
- **Confirmed:** by reading the fixtures.

### A5. Low - array-shaped `tool_result` content and non-text assistant blocks are dropped from the typed view
- **Where:** `StreamParserImpl.java:239-251`, `:266`
- **Defect:** `content` given as an array of blocks becomes `""`. `thinking` and any future block type are omitted from `AssistantMessageEvent.content()`.
- **Scenario:** `{"type":"tool_result","content":[{"type":"text","text":"hi"}]}` parses to `content=""`. A UI built on the typed blocks shows empty tool results.
- **Fix:** join text blocks for the typed value and add a raw or unknown block variant.
- **Confirmed:** yes for `tool_result`.

### A6. Low - valid JSON with an odd shape is reported as "Invalid JSON"
- **Where:** `StreamParserImpl.java:155-160`, `:215`
- **Defect:** `asString()` on a non-scalar element throws a `JacksonException` inside the same `try` as `readTree`.
- **Scenario:** a `system/init` line with `"skills":[{"a":1}]` becomes `ParseProblemEvent("Invalid JSON at line 1")` and the init event is lost. This fails closed, but the diagnosis is wrong.
- **Fix:** use `asString("")` or skip non-string elements, and keep the event.
- **Confirmed:** yes.

### A7. Low - the trace writer indexes a line before writing it, and the index lives only in memory
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/stream/TraceWriterImpl.java:46-56`
- **Defect:** the index entry is added before `writer.write`, so a failed write leaves an entry for bytes that are not in the file.
- **Scenario:** a write fails (disk full, or a lone surrogate, which I confirmed throws `MalformedInputException`). The next entry reuses the same offset. The index is also lost on a crash, and `append` takes a decoded `String`, so the file is not the raw bytes if the stream held invalid UTF-8.
- **Fix:** write first, then index. Accept `byte[]`. Document that the caller persists the index.
- **Confirmed:** the throw yes, the rest by reading.

### A8. Low - README drift
- **Where:** `fixtures/stream-json/README.md`
- **Defect:** "Model outputs kept as-is" contradicts the coordinator note that they are replaced. `system/hook_started` is listed as observed but no fixture has it, while `system/thinking_tokens` and `system/permission_denied` are present and unlisted.
- **Confirmed:** yes, by listing the event types in the fixtures.

**What holds up:** byte offsets are right with multi-byte UTF-8 and agree between writer and parser (ran it with `é`, an emoji and CJK). Truncated last line, non-JSON, non-object lines, 5,000-deep nesting and trailing garbage all become `ParseProblemEvent`. My grep of the fixtures for user names, `/Users/` paths, emails and project IDs was clean.

## MCP-1 - read tools, tokens, registry

### M1. High - `grep` buffers unbounded output, and `source`/`history` read a whole blob before the size check
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/read/handlers/GrepHandler.java:60`, `SourceHandler.java:56-65`, `HistoryHandler.java:60`, `:83`
- **Defect:** the handler's limit of 201 is applied by `RealGitObjects.grep` only after `JdkProcessRunner` has read all of stdout into memory. `git.blob` returns the full `byte[]` before the 2 MiB check.
- **Scenario:** the agent calls `grep(pattern=".")` on the monorepo. Git prints every line of every file, and the JVM buffers it as bytes and again as a `String`, which can be several GB. Likewise `source` on a 100 MB file committed by the PR allocates 100 MB per call, and `history` does it twice. This is the memory exhaustion the prompt asks about.
- **Fix:** add `--max-count`, stream stdout and stop after N lines or bytes, cap line length, and check blob size with `cat-file --batch-check` first. This needs a `core`/`git` port change, so it is a coordinator request.
- **Confirmed:** by reading (no cap in `JdkProcessRunner.readAllBytes`). Not run against a large repository.

### M2. Medium - handler exceptions escape the registry, and PR file names trigger them
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/read/ToolRegistryImpl.java:56`
- **Defect:** `entry.handler.execute` is not wrapped, so the README's "never exceptions" holds only for schema errors.
- **Scenario:** `grep` for a pattern matching inside a file named `a:b.txt` throws `NumberFormatException: "b.txt"`. A match inside `café.txt` throws `IllegalArgumentException: backslash in path`. One PR file name breaks every `grep` whose results include that file. The root cause is in GIT-1's `RealGitObjects.grep`, which should use `-z` or `--null`. APP-5's `ToolCallRunner` later catches `RuntimeException`, which limits the damage to a failed call.
- **Fix:** catch in `ToolRegistryImpl.call` and return `ToolError("internal_error", …)` without the exception text. Fix the grep output parsing.
- **Confirmed:** yes at the `GitObjects` level, by reading for the registry.

### M3. Medium - trimming is only implemented for `ci_log`
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/read/OutputTrimmer.java:26` (`trimArray` has no caller), `SourceHandler.java:97`, `GrepHandler.java:70-75`, `FactsHandler.java`, `GithubThreadsHandler.java`, `GithubPrHandler.java:39`
- **Defect:** there is no configurable budget. `source` caps at 1,000 lines whatever their length, `grep` at 200 matches of any length, and `facts`, `github_threads` and the PR body are not capped at all.
- **Scenario:** `source` on a 1.9 MiB single-line minified file returns about 2 MiB in one result. `grep` hitting such lines returns up to 200 of them. The README's "all tools trim to a size budget" is not true.
- **Fix:** apply one byte budget in the registry or per handler, cut long lines, and make the budget a constructor argument.
- **Confirmed:** by reading.

### M4. Medium - the schema conformance test passes when a tool returns an error, and `github_threads` can break its schema
- **Where:** `modules/mcp/src/test/java/dev/joao/skeptic/mcp/read/integration/SchemaConformanceTest.java:166`, `GithubThreadsHandler.java:44-45`, `FactsHandler.java:65`
- **Defect:** validation runs only `if (result.isSuccess() …)`, and the fixture has no threads, no stack and a `null` payload.
- **Scenario:** a thread with no `path` or `line` (which `SnapshotParser` produces for an empty path) is emitted without those keys, though the output schema requires both. A fact whose payload is not valid JSON is emitted as a string where the schema says `object`. The test stays green for both, and for any tool that starts returning errors.
- **Fix:** assert success for every tool except the documented stub, and use fixtures with threads (with and without a path), a stack, CI checks and payloads. Either relax the schema (coordinator) or always emit the keys.
- **Confirmed:** by reading.

### M5. Medium - the CI summary in `github_pr` is always zero for real snapshots
- **Where:** `GithubPrHandler.java:52-60`
- **Defect:** it compares statuses with lower-case `success`, `failure` and `pending`.
- **Scenario:** `pr_context.sh` upper-cases the conclusion (`ascii_upcase`, and `fixtures/gh/pr101` has `"SUCCESS"`). WF-1 stores that string, so a PR with failing checks reports `ci: {passing: 0, failing: 0, pending: 0}` to the agent.
- **Fix:** normalise at sync or compare case-insensitively, and add a cross-module fixture test.
- **Confirmed:** by reading both sides.

### M6. Low - snapshot and facts tools fall back to the latest head when the pinned one is missing
- **Where:** `GithubPrHandler.java:27-29`, and the same pattern in `GithubThreadsHandler`, `GithubChecksHandler`, `CiLogHandler` and `FactsHandler`
- **Defect:** `at(pr, head).orElseGet(latest(pr))` serves data for another head of the same PR.
- **Scenario:** a job pinned to head A, whose snapshot or facts are missing, receives head B's threads, CI and facts. `github_pr` labels them with A's SHA. This stays inside the PR but outside the pinned commits.
- **Fix:** return `not_found` when the pinned head has no snapshot.
- **Confirmed:** by reading.

### M7. Low - smaller correctness issues
- **`ci_log` truncation flag:** `CiLogHandler.java:51` computes `truncated` before trimming and from the substring `[truncated]`, so a trimmed excerpt reports `false` and PR-controlled log text can set it to `true`.
- **Phantom last line:** `SourceHandler.java:69-82` returns an empty line `n = lines + 1` for a file ending in a newline. An out-of-range `from` is clamped to it instead of being refused.
- **Invalid regex:** `GrepHandler.java:60` gets `List.of()` when git exits 2, so the agent reads a bad pattern as "no matches".
- **Stub tools:** `github_checks` sets `conclusion` and `status` to the same value. `linear_issue` is a stub, which the brief allows and the README states.
- **Confirmed:** by reading.

**What holds up on security:**
- No tool takes a PR or commit argument, and `additionalProperties: false` is enforced before the handler runs.
- Paths go through `RepoPath` and are read from git objects by SHA, so `..`, absolute paths and symlinks cannot leave the repository.
- The grep pattern is passed after `-e` and the glob after `--`.
- Tokens are 256-bit `SecureRandom` values, stored as SHA-256 hashes, with a redacted `toString` and expiry through `Clock`.
- Open point: the injection tests run against `InMemoryGit` only, so the option-injection defence over real git rests on GIT-1's tests.

## WF-1 - sync handler, recorder launcher, snapshots

### W1. Blocker - sync runs the skill script unsandboxed in a checkout of the PR head, and the script imports Python modules from that directory
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/sync/SkillScriptRunner.java:117-129`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/sync/SyncHandler.java:122-123`, `:144-148`
- **Defect:** the recording stage starts `pr_context.sh` with cwd `<run>/repo`, a full `git checkout` of the PR head, with Skeptic's whole environment, real network and the real `gh` behind the recorder.
- **Scenario:** `pr_context.sh` does `cd "$ROOT"` (the checkout root) and renders markdown with `python3 - "$SCRATCH/out.json" <<'PYEOF'` followed by `import json, sys`. With a program read from stdin, Python puts the working directory first on `sys.path`. A PR that adds `json.py` at the repository root gets its code run during sync, outside the sandbox, with the user's GitHub credentials and home directory. This is the "PR code execution" threat in DESIGN §14.1, and no sandbox applies at sync.
- **Fix:** do not run the recording in a tree holding PR content. Record in a clone with no checkout, or a checkout of the pinned base, since the scripts only need refs and the origin URL. Check out the head only for the sandboxed review. As defence in depth, set `PYTHONSAFEPATH=1`, pass a minimal environment instead of inheriting, and add a regression test with a planted `json.py`.
- **Confirmed:** the mechanism yes (Python 3.11.14 imported a planted `json.py` from the working directory for `python3 - x <<EOF`). The path from `SyncHandler` to that line by reading. I did not run a full sync with a planted file.

### W2. High - `rebase_check.sh` is recorded with arguments the agent never uses
- **Where:** `SkillScriptRunner.java:95-106`, `SyncHandler.java:151-156`
- **Defect:** sync passes `--new-base`, `--new-head` and `--no-fetch`. `SKILL.md` tells the agent to pass only `--old-base` and `--old-head`.
- **Scenario:** with the agent's arguments the script runs `gh pr view <PR> --repo <REPO> --json baseRefName -q .baseRefName`. Sync's invocation skips that branch, so the call is never recorded. On every re-review the shim misses and the script dies with "Could not read the base branch". DESIGN §6.1 asks for "the expected arguments", meaning the agent's.
- **Related:** `--old-base`/`--old-head` come from the latest synced snapshot, not the last reviewed head. A new sync job at an already synced head records no `rebase_check` at all, because `latest.head == head`. No test covers the re-review path (there is no `rebase_check` in `modules/workflows/src/test`).
- **Fix:** run the script exactly as `SKILL.md` does, with old SHAs from the review file's `Base SHA` and `Reviewed at head`, or passed in the job params. Add a re-review integration test that replays through the shim.
- **Confirmed:** by reading both scripts and `SKILL.md`.

### W3. Medium - with no `linearPath`, the script reaches the real `linear` unrecorded and unfiltered
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/sync/RecorderGenerator.java:38-43`, `SkillScriptRunner.java:121-122`
- **Defect:** no `linear` wrapper is generated when `linearPath` is empty, but the user's full `PATH` is appended after the recorder directory.
- **Scenario:** `pr_context.sh --json --linear` does `command -v linear` and finds the user's installed CLI. It runs directly, past the allow list and without a replay record. `SyncIntegrationTest` uses exactly this configuration, so on a machine with `linear` installed a `skill`-tagged test could call the real CLI if the fixture PR names Linear IDs. I did not check that.
- **Fix:** always generate both wrappers, with a refusing stub when a CLI is not configured, and build `PATH` from a fixed list.
- **Confirmed:** by reading.

### W4. Medium - the base tip is always master's, whatever the PR's base branch
- **Where:** `SyncHandler.java:90-95`, `:122-123`
- **Defect:** `MainClone.fetch` returns master's tip as `baseTip`. WF-1 writes it to `refs/remotes/origin/<baseRef>` and computes the merge-base from it.
- **Scenario:** a stacked PR with base `feature-parent` gets `origin/feature-parent` pointing at master's tip. The merge-base, the diff, the facts and the `Base SHA` printed by `pr_context.sh` then cover the whole stack, not GitHub's three-dot diff for that PR. `SnapshotParser` reads `base_ref` from the script but nothing compares it with the params.
- **Fix:** fetch and pin the actual base branch (a GIT-1 or coordinator change), and fail if `base_ref` differs from the params.
- **Confirmed:** by reading. This is a suspicion as far as netspring's stack workflow goes, since I don't know whether its stacks use non-master bases.

### W5. Medium - snapshot content that the design promises is missing or unchecked
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/sync/SnapshotParser.java:47`, `:62`, `:78`, `:89`
- **Defects:**
  - The PR number is taken from the script's JSON and never compared with the job's PR. A mismatch saves a snapshot under another PR, then fails later at `SyncHandler.java:206` with a bare `NoSuchElementException`.
  - CI checks are stored with no failing jobs and no log excerpts, so `ci_log` always returns an empty excerpt and tier 1 "log excerpts recorded at sync" (DESIGN §6.7) is absent.
  - The body is empty and threads hold only the first comment's snippet. The README states both.
- **Fix:** assert the PR number, and record check logs through `GitHubCli` or mark `ci_log` as not available.
- **Confirmed:** by reading.

### W6. Low - weak acceptance tests
- **Facts pack:** `modules/workflows/src/test/java/dev/joao/skeptic/workflows/sync/SyncIntegrationTest.java:110`, `:174` builds `FactsBuilder(List.of(), …)` and asserts `facts()).isNotNull()`. The "facts pack exists" item is satisfied by an empty pack.
- **Cancellation:** `SyncCancellationTest.java:68` checks only the `sh` pid, not the `sleep` child or a recorder JVM with a running `gh`. The implementation does signal descendants, but nothing proves it.
- **Refusal:** the write-refusal tests call `RecorderLauncher.run` in-process. No test sends a write through the generated wrapper during a sync.
- **Confirmed:** by reading.

### W7. Low - robustness details
- **Non-atomic save:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/snapshot/SqlitePrSnapshots.java:38-66` runs two statements with no transaction, so a crash between them updates `pr` without `pr_head`.
- **Ordering:** `SqlitePrSnapshots.java:77` orders by `Instant.toString()` text, whose fraction length varies. Two syncs in the same second can order wrongly (`…:00.5Z` sorts before `…:00Z`).
- **Generated wrapper:** `RecorderGenerator.java:62-64` writes the CLI path and replay dir unquoted into `#` comment lines. A newline in a configured path would inject a shell line. The values are trusted configuration today.
- **Environment:** `SkillScriptRunner.java:121` builds `PATH` from `System.getenv` (a null gives the literal `null`) and inherits `GIT_*` variables, unlike `GitEnv.secure()`.
- **Hang:** `SkillScriptRunner.java:138` joins the drain threads with no cancel check, so a script that leaves a background child holding stdout hangs the stage after exit.
- **Disk:** each sync leaves a full checkout in `runs/<sync job>/repo`, and nothing maps (PR, head) to the sync job whose `control/replay` the review must copy.
- **Confirmed:** by reading.

**What holds up:**
- The recorders live in `<run>/sync/bin` and are deleted in a `finally`.
- The job clone has hooks disabled, a clean git environment and no global config, so no repository filter or hook runs at checkout.
- The PR number and SHAs are typed, the base branch name is validated, and all SQL is parameterised.
- Cancellation is polled every 100 ms and signals the process tree.
- Stage payloads make retries restart cleanly: the clone and replay directory are deleted first.
- `SqlitePrSnapshotsTest` and the `skill` test pass.

## Cross-cutting

### X1. The module tests cannot see failures at the seams
- **Defect:** MCP tests use `InMemoryGit` and hand-built snapshots. WF-1 tests use an empty `FactsBuilder`. GIT-2 tests use ASCII paths.
- **Scenario:** M2, M5, W5 and the G1 failure of sync's `diff` stage all sit at module boundaries.
- **Fix:** one integration test in `workflows` or `app` that syncs a fixture PR containing a non-ASCII path, a path with a colon, a failing CI check and a thread with no path, then calls every read tool over real git and validates against the output schemas.

### X2. Process output is unbounded everywhere except WF-1's script runner
- **Defect:** `JdkProcessRunner.run` reads all of stdout and stderr into memory. `git diff`, `git grep`, `git log` and the recorder's `gh` calls rely on it.
- **Fix:** an output cap in `ProcessSpec`. Coordinator request.
- **Confirmed:** by reading.

### X3. Deleted files carry no hunks, by `core` contract
- **Defect:** `InMemoryGit` and `UnifiedDiffParser.java:178` both drop hunks for deleted files.
- **Scenario:** deleting a 3-line file reports `+0 -0` (I ran this), so the sync diff summary and tier 1 size facts under-count removed lines.
- **Fix:** a coordinator decision on whether deleted files should carry their removed lines.

### X4. Suspicion - each `gh` call can be replayed at most twice
- **Defect:** sync runs `pr_context.sh` twice, so each `gh` call is recorded with `dupIndex` 0 and 1. The shim replays index N for the Nth identical call.
- **Scenario:** a third `pr_context.sh` run in one review misses.
- **Fix:** replay the last record when the counter runs past the end.
- **Confirmed:** by reading `shim.sh`. I did not run it.

### X5. Conventions
- Public and internal packages, `@NullMarked` and Jackson 3 (`tools.jackson`) are respected in what I read, and processes go through `ProcessRunner` with argument arrays.
- `System.nanoTime()` is used for the timeout deadline in `SkillScriptRunner`. That is elapsed time, not wall time, and seems acceptable.
- `SchemaConformanceTest` passes `null` as a `Fact` payload and `FactsHandler.java:61` checks for it, so a null crosses a module boundary there.

## Test counts observed

After `cleanTest` and `CI=true ./gradlew :git:check :ai:check :mcp:check :workflows:check` (build successful), then `:workflows:skillTest --rerun`:

| Module | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| git | 86 | 0 | 0 | 0 |
| ai | 186 | 0 | 0 | 0 |
| mcp | 215 | 0 | 0 | 0 |
| workflows (`test`) | 41 | 0 | 0 | 0 |
| workflows (`skillTest`) | 1 | 0 | 0 | 0 |

The counts include tests from later packages (MCP-2, AI-4), because the tree is past `a78fd2a`.

## Not checked

- **W1 end to end:** no real sync with a planted `json.py`. Only the Python mechanism and the code path were verified.
- **M1 at scale:** no netspring clone, so the memory effect is from reading.
- **Live behaviour:** no `claude`, `gh` or network calls, so the `connected` status string, real `gh` output and the replay of a re-review are unverified.
- **Other checks:** `bin/check`, `bin/check-ownership`, `fixtures/verify.sh` and the frontend were not run.
- **Out-of-scope code:** `jobs`, `MainClone`, the recorder allow list, `shim.sh` and APP-5's transport were read only where the four packages depend on them.
- **Token handling in transport:** whether APP-5 logs or mishandles the bearer header was not reviewed.
- **Fixture commits:** the `fixtures/fake-claude` changes were not compared line by line with the README's change list.

## Verdict

| Work package | Verdict | Reason |
|---|---|---|
| GIT-2 | Needs rework | Path handling in the diff parser needs redoing (G1-G4), with real quoted-path goldens. The mapping arithmetic and git invocation are sound |
| AI-3 | Sound with fixes | A1-A3 are small code changes. A4 needs the connected trace captured |
| MCP-1 | Sound with fixes | Scoping, path and token design are sound. Output and memory bounds, exception containment and the conformance test need work (M1-M5) |
| WF-1 | Needs rework | W1 is a blocker and W2 breaks every re-review. Then W3-W5. The recorder isolation, cancellation and stage structure can stay |
