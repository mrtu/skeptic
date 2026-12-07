# Wave 2c review

Scope: `f66f2b6..4248423` on `master` (WF-2 `f236af9`, APP-6 `b07bbd2`, tracker `4248423`).

I read the handler, its storage, `ReviewWiring`, `bin/skeptic`, `ops/` and their tests end to end. I also read the earlier-wave code they meet: `JobQueueImpl`, `JobContextImpl`, `CostLedgerImpl`, `RunExecution`, `PromoterImpl`, `ReviewLint`, `TokenIssuerImpl`.

"Confirmed by running" means a Gradle run or a throwaway experiment. "Confirmed by reading" means I traced the path but ran nothing.

The security core of WF-2 held up:

- **Promotion:** only the hash-checked snapshot bytes are head-checked, parsed and promoted.
- **Target name:** it is matched against a strict pattern tied to the PR number, so I found no way to write outside `pr-analysis` or over another PR's file.
- **Token:** it is revoked in a `finally` on every path.
- **Lint and repair:** both go through argument arrays.

The problems are at the edges: the queue contract, the installed app, and what happens when the app stops mid-review.

## WF-2 - review handler

### W1 - high - `--effort` and every other job parameter is ignored

- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewHandler.java:131-136` (also `:287`, `:307`, `:319`)
- **Defect:** `handle(job, params, context)` never reads `params`, so model and effort always come from `ReviewSettings`.
- **Scenario:** `bin/skeptic review 18287 --effort low` posts `params: {"effort": "low"}`. The API stores it and the handler runs `claude --effort high`. The job row also records `high`, so nothing shows the request was dropped. The contract (`contracts/openapi.yaml:1260`) documents `REVIEW: {effort, model}`.
- **Fix:** parse `params` in the handler, validate effort against the four allowed values and model against an allow-list, and fall back to settings. Add a test that asserts the `--effort` argv of the fake call.
- **Confirmed:** by reading. No test covers params (`handle(job, "{}", ...)` everywhere).

### W2 - high - findings are merged and persisted before the checks that can still stop the job

- **Where:** `ReviewHandler.java:499-525`
- **Defect:** `mergeAndPersist` runs at `:500`, before the cancel check (`:504`), the renamed-file check (`:507`) and the promotion byte check (`:516`).
- **Scenario:** a manual `/code-review` rewrites the review file during the job. Promotion ends `PROMOTION_CONFLICT` and the file on disk is untouched, but the findings store now holds the staged file's findings. The UI then shows findings for a file that was never promoted. A cancel that lands between merge and promote does the same, although DESIGN §5.5 says nothing is promoted on cancel.
- **Fix:** move the rename check before lint. Then either promote first and merge after a successful promotion, or run the byte check before the merge and again inside `promote`. Add `findingRows()` assertions to the conflict test.
- **Confirmed:** by reading. `aReviewFileChangedDuringTheJobIsAPromotionConflictAndIsLeftAlone` does not assert on the findings store.

### W3 - medium - an app stop mid-review leaves `review_run` at `RUNNING` forever and loses the spend

- **Where:** `ReviewHandler.java:153-155`, `:600-623`, with `JobQueueImpl.java:333`
- **Defect:** the handler's interrupt path is dead code in the app, because `JobQueueImpl.close()` calls `shutdown()` and never interrupts the worker.
- **Scenario:** `ops/install.sh` reinstalls, or the Mac sleeps and launchd restarts the app, two hours into a review. Then:
  - The JVM exits with the handler still inside `awaitOrCancel`.
  - `recordCall` never runs, so the cost, the session id and the denials are lost.
  - `review_run.status` stays `RUNNING`. After the restart the job row is `INTERRUPTED`.
  - Handling the job again answers `ALREADY_RAN ... ended RUNNING`, and no session id was stored to resume from. DESIGN §5.5 promises a resume option for interrupted AI jobs.
- **Fix:**
  - Store the session id when `system/init` arrives, through the listener, not at call end.
  - At start-up, mark stale `RUNNING` review runs `INTERRUPTED`.
  - Let `resume()` accept `INTERRUPTED` runs that have a session.
  - Make the queue interrupt or cancel running AI handlers on close (wave 2b raised the queue half of this).
- **Confirmed:** by reading. No test interrupts a review.

### W4 - medium - the cancel acceptance test is timing-dependent

- **Where:** `modules/workflows/src/test/java/dev/joao/skeptic/workflows/review/ReviewHandlerTest.java:395-404`
- **Defect:** the test lists claude's descendants as soon as the `tool-use` event arrives, which can be before the fake has forked its `sleep`.
- **Scenario:** on my first `:workflows:check`, with other Gradle builds running, it failed at line 404 with `[the fake's sleep is a child] Expecting actual not to be empty`. The second run passed.
- **Fix:** wait with `ReviewHarness.await` until `descendants()` is non-empty before cancelling.
- **Confirmed:** by running. One failure in two runs.

### W5 - medium - the job token can expire during a repair

- **Where:** `ReviewHandler.java:275`, with `ReviewWiring.java:173`, `:197`, `:225`
- **Defect:** the token is valid for `maxDuration` from issue, but the job can make two calls that are each allowed `maxDuration`.
- **Scenario:** the review call takes 2 h 50 min and lint fails. The repair resume starts with 10 minutes of token left. If it runs longer, `/mcp` answers 401 mid-repair, or the start-up assertion aborts with `MCP_NOT_CONNECTED`. A three-hour review is lost to a lint nit.
- **Fix:** issue a fresh token for the repair call, as the budget resume already does with `writeMcpConfig`. Or make the validity cover both calls plus a margin.
- **Confirmed:** by reading. The success test pins the validity at exactly 3 hours.

### W6 - low - lint reads the snapshot by path after the hash check, and the prompt and reason sizes are unbounded

- **Where:** `ReviewHandler.java:435-440`, `:448`, `:452`, `:699-703`
- **Defect, part 1:** `pick()` verifies the snapshot's SHA, but lint then reopens `control/review-snapshot/<name>` by path. The lint result is therefore not bound to the bytes that get promoted. Today only the sandbox's write denial on `control/` and the descendant kill protect that window.
- **Defect, part 2:** the full lint output goes into the repair prompt as one argv element, and `lint.violations()` goes into the outcome reason. That reason reaches the job's error column and SSE.
- **Scenario:** a 4 MB review file with thousands of violations gives a lint output over macOS's argv limit. The repair launch fails with `LAUNCH_FAILED`, so the job ends `failed` and not `needs-attention`.
- **Fix:** write `staged.bytes()` to a fresh file that Skeptic owns and lint that, or re-hash the copy after lint. Cap the lint text in the prompt and in the reason, at about 64 KB and 2 KB.
- **Confirmed:** by reading. This is a suspicion for the tamper window. The size path is certain, but I did not trigger it.

### W7 - low - the budget-resume path has rough edges

- **Where:** `ReviewHandler.java:314-317`, `:327-331`, `:412`
- **Defects:**
  - The budget is checked after the whole prepare stage. With nothing left under the cap, the job builds a clone and a run directory, then ends `BUDGET_EXCEEDED` with no session. A later resume fails `NO_SESSION` and can never succeed.
  - A resumed job starts reconcile with `repaired = false`. A job that hit its budget during the repair can therefore repair a second time, where DESIGN §7.7 says once.
- **Fix:** check the budget before `runs.start`. Persist a repair count on `review_run`, or derive it from `review_call.kind`.
- **Confirmed:** by reading. `nothingLeftUnderTheCapIsBudgetExceededWithoutACall` shows the first one's status but not the dead-end resume.

### W8 - low - test and documentation gaps

- **Untested branches:** none of these reason codes appears in a test: `NO_REVIEW_FILE`, `REVIEW_FILE_RENAMED`, `AMBIGUOUS_REVIEW_FILE`, `LINT_ERROR`, `PARSE_FAILED`, `PREVIOUS_CHANGED`, `NO_SESSION`, `RUN_DIRECTORY_EXISTS`. Several are security-relevant: a symlink or a second file in `work/review`, and a file named for another PR.
- **Tamper test:** `theSnapshotIsPromotedNotWhatIsInWorkReviewAfterTheRun` (`ReviewHandlerTest.java:536`) tampers from inside the lint stub. It can only catch a handler that reads `work/review` after lint. A handler that read `work/review` for the head check would still pass.
- **READMEs:** `modules/workflows/README.md` and `modules/app/README.md` say nothing about the review handler, `V003`, `ReviewWiring` or the `skeptic.review.*` properties.
- **Run directories:** each run keeps a full checkout plus a trace, and nothing in this wave removes them. DESIGN §5.5 expects a 30-day expiry.
- **Fix:** add one test per branch, and tamper from the fake `claude` wrapper with a background process that outlives the call. Document the properties.
- **Confirmed:** by a grep of the tests and READMEs.

### Checked and found sound

- **Token:** it is issued immediately before a `try` whose `finally` revokes it, on both the first run and the resume (`:275-324`, `:357-386`). A budget resume gets a fresh token. The issuer is in memory, so no token survives a restart.
- **Lock:** it is released in a `finally` on both paths. The queue's own PR lock is always taken first, so the two cannot deadlock.
- **Promotion target:** the name must match `[A-Za-z0-9][A-Za-z0-9._-]*_pr_<N>_review\.md` exactly, and `PromoterImpl` refuses a symlink target. A first review cannot overwrite an existing file, because an existing target with no `previous` is a conflict.
- **Lint history:** lint reads `control/previous.md`, not `work/previous.md` as DESIGN §7.7 step 2 says. This is the safer choice. Update the design text.
- **Scenarios:** every fake-claude scenario in the brief reaches the listed outcome in `ReviewHandlerTest`. Expected values come from the scenario files, not from handler output.
- **Conventions:** `@NullMarked` packages, Jackson 3, `Clock`, `ProcessRunner` with argument arrays, and no cross-module `.internal` imports. `JdbcClient` in `workflows` matches the existing use in `jobs` and `findings`.

## APP-6 - `bin/skeptic` and `ops/`

### A1 - medium - `skeptic review` cannot print the review file path

- **Where:** `bin/skeptic:588-593`
- **Defect:** the CLI reads `reviewFilePath` from `GET /api/prs/{n}`, but nothing in `modules/app/src/main` serves that field.
- **Scenario:** a review succeeds and the CLI prints "the review succeeded but the app reports no review file for PR N". The path is in `review_run.promoted_path`, but no endpoint exposes it. The brief and DESIGN §5.4 make the path the point of `--wait`.
- **Fix:** have `PrsController` fill `reviewFilePath` from `ReviewRuns`, or from `ReviewFiles.existing`. This is a coordinator change. Until then the CLI could say which endpoint lacks the field.
- **Confirmed:** by reading. `grep reviewFilePath modules/app/src/main` finds nothing. The CLI tests pass because `StubSkeptic` serves it.

### A2 - low - `install.sh` can fail to reload after a slow shutdown

- **Where:** `ops/install.sh:172-182`, `:278`
- **Defect:** `stop_agent` waits at most 20 seconds for the old agent to go, which is the same as launchd's default exit timeout and as the up-to-20-second executor wait in `JobQueueImpl.close()`.
- **Scenario:** a reinstall while a job runs. The loop gives up at 20 s with the agent still loaded. `launchctl bootstrap` then fails and `set -e` stops the script. The new jar is in place but no agent is loaded, so Skeptic stays down until the next run.
- **Fix:** wait 40 seconds or so, and retry `bootstrap` a few times before dying with a message that names the fix.
- **Confirmed:** no. This is a suspicion from reading. The tests use a fake `launchctl`.

### A3 - low - small CLI defects

- **`bin/skeptic:50`:** `SKEPTIC_STREAM_IDLE=abc` crashes at import with a `ValueError` traceback, not a clean error. Confirmed by running.
- **`bin/skeptic:564-582`:** `review` without `--wait` still blocks until the sync finishes. The brief says it enqueues both and prints the ids. The reason is sound, since the review needs the synced head, and the CLI says so. Record it as a deviation.
- **`bin/skeptic:380-385`:** a non-200 answer on the event stream is fatal. A 503 during an app restart is not retried, while a dropped connection is.
- **`bin/skeptic:69-84`:** `clean()` keeps zero-width and tag characters (U+200B, U+FEFF, U+E0041). They cannot move the cursor, but they can make two strings look alike. Confirmed by running.

### A4 - low - uninstall and install leftovers

- **`ops/uninstall.sh:46-50`:** `bootout || true` hides a failed unload. The script then deletes the plist and the jar under a running agent.
- **`ops/uninstall.sh`:** `~/.skeptic/config.new` is not removed. A crashed install can leave it behind.
- **`ops/install.sh:272`:** `~/.skeptic` is created with the default umask, so the database, logs and run directories are world-readable on a shared Mac. `mcp.json` itself is 0600.

### Checked and found sound

- **Loopback only:** `SKEPTIC_HOST` and `host=` in the config are refused unless exactly `127.0.0.1`. I ran `localhost`, `127.0.0.1.evil.example` and `10.0.0.1`, and all three were refused with exit 1.
- **No proxies or redirects:** the CLI uses `http.client` directly, so proxy variables are ignored. Any 3xx is an error and is not followed.
- **Control characters:** ESC, C1 controls, bidi overrides and line separators are removed. I ran `clean()` on a string with all of them.
- **Tokens and ids:** the session token and job ids are matched against strict patterns before they reach a header or a path.
- **Install scripts:** every expansion is quoted, plist values are XML-escaped, both scripts refuse root and nothing uses `sudo`. `--dry-run` runs only read-only checks.

## Cross-cutting

### C1 - high - the installed app refuses every REVIEW job

- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java:161-171`, with `ops/dev.joao.skeptic.plist:21-22`
- **Defect:** the settings schema defaults to `contracts/claude-settings.schema.json` relative to the working directory. The agent's working directory is `~/.skeptic`, and the install neither copies the schema nor passes `--skeptic.review.settings-schema`.
- **Scenario:** after `ops/install.sh` the app logs "Claude settings schema not found ... REVIEW jobs are refused". `skeptic review N` then stops with "this app can't run reviews yet". Reviews work only from `bootRun` at the repository root.
- **Fix:** load the schema from the classpath, which is the request WF-2 already filed. Or have `install.sh` copy it into `~/.skeptic/app` and pass the property. Add an `InstallScriptTest` assertion.
- **Confirmed:** by reading both sides. I did not install.
- **Related:** `JobsApiTest.java:262` asserts "No handler for REVIEW". It passes only because that same relative path does not resolve from `modules/app`. Once the schema is on the classpath, the test will depend on whether `claude` is on the developer's `PATH`.

### C2 - high - the queue records every non-success as `FAILED`, so three brief outcomes do not exist outside `review_run`

- **Where:** `ReviewHandler.java:133-135`, with `JobQueueImpl.java:509`, `:281`, `:525-551` and `bin/skeptic:458-463`
- **Defect:** `needs-attention`, `aborted` and `budget-exceeded` reach the job row as `FAILED`. The tracker lists this as a known deviation. The consequences below are what this wave adds.
- **Consequences:**
  - **Resume is unreachable.** `JobQueue.resume` requires the job status `BUDGET_EXCEEDED`, so `POST /api/jobs/{id}/resume` answers 409 for a review that hit its budget. The acceptance test passes only because it calls `handler.review` twice directly.
  - **Exit code 2 is unreachable.** `bin/skeptic review --wait` can never see `NEEDS_ATTENTION` from the real app. A lint failure or head mismatch exits 1, the same as a crash.
  - **The PR cap does not count these runs.** Cost reaches `cost_ledger` only in `succeed()`. A review that spends 20 USD and ends `needs-attention` or `budget-exceeded` leaves the full 30 USD for the next one. Wave 2b raised the ledger point. It now applies to most real review endings.
- **Fix:** let a handler return a terminal status, for example a `JobOutcome` return value or a typed exception the queue maps. Write the ledger row on every ending that has a cost. Then add a queue-level test for resume and a `CliAgainstAppTest` for exit code 2.
- **Confirmed:** by reading. `ReviewQueueTest.aReviewThatNeedsAttentionCarriesItsStateInTheJobError` asserts the `FAILED` status.

### C3 - medium - nothing in the app runs the pre-flight canary

- **Where:** `ReviewWiring.java:180-186`
- **Defect:** the gate reads `~/.skeptic/preflight.jsonl`, but I found no caller of `PreflightCanary` in `modules/app/src/main`, `bin/` or `ops/`, and no documented step that writes the ledger.
- **Scenario:** with C1 fixed, the first real review ends `aborted: PREFLIGHT_NOT_PASSED` and the user has no command to make it pass. DESIGN §7.4 says Skeptic runs the canary when the CLI version or the settings template changes.
- **Fix:** add a start-up or on-demand pre-flight job, or a `skeptic preflight` command, before the M1 exit check. If another work package owns this, say so in the tracker.
- **Confirmed:** by a grep only. It may be planned elsewhere.

### C4 - low - `POST /api/session` is still not served

The tracker already lists this as the blocker for real use of `bin/skeptic`. `SKEPTIC_SESSION_TOKEN` is the only way to enqueue or cancel today. I mention it because, with C1 and C3, no real review can be started from the installed app by any route this wave ships.

## Test counts observed

From `modules/<m>/build/test-results/test/*.xml` after `CI=true ./gradlew :workflows:check :app:check --continue`:

| Module | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `workflows` | 72 | 0 | 0 | 0 |
| `app` | 270 | 0 | 0 | 0 |

- **WF-2 tests:** `ReviewHandlerTest` 28 and `ReviewQueueTest` 3 make the 31 the tracker claims, plus `ReviewWiringTest` 2 in `app`.
- **APP-6 tests:** `CliCommandsTest` 41, `CliWaitTest` 24, `CliSafetyTest` 17, `InstallScriptTest` 14, `CliAgainstAppTest` 7 and `RecorderClasspathTest` 2 make the 105 the tracker claims.
- **First run:** an earlier run without `--continue` had one failure in `workflows` (W4), which stopped the build before `:app:check`.

## Not checked

- **`bin/check`:** not run, so I have no result for the frontend lint, prettier or OpenAPI lint.
- **`bin/check-ownership`:** not run for either work package.
- **A real install:** nothing was installed into `~/.skeptic` or launchd, as instructed. A2, the first A4 item and whether launchd kills `claude` with the app's process group are unverified.
- **A real `claude` run:** none, as instructed. I could not check whether the real skill's review file passes the head check, which needs a 40-character SHA in backticks, or how the real `review_lint.py` behaves on a file under `control/review-snapshot/`.
- **Earlier-wave modules:** I read the merger, run directory builder, sandbox settings and start-up assertions only where the handler touches them. The merger bugs WF-2 reported were not re-verified.
- **Mutation claims:** the tracker's mutation counts were not reproduced.

## Verdict

- **WF-2: sound with fixes.** The promotion path, token handling and locking are right and well tested. Fix W1 and W2 before a real review is trusted, deflake W4, and settle W3 together with the queue contract in C2.
- **APP-6: sound with fixes.** The CLI's safety properties hold under test and by experiment, and the install scripts are careful. A1 needs an API change. The rest is small.
- **M1 exit:** C1, C2, C3 and C4 together mean the installed app cannot yet run, resume or correctly report a review. All four sit in coordinator-owned code or contracts.
