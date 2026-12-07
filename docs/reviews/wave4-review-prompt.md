# Review prompt - wave 4 (FIX-7 to FIX-10)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo. It runs the user's `/code-review` Claude Code skill headless (`claude -p`, on Vertex) in a sandboxed per-job run directory, serves the agent read and submission tools over MCP, and shows findings in a GitHub-like diff. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:** the commits from `d716fec` to `f25966f` on `master` (`git log --oneline d716fec^..f25966f`). This wave is the fix round for `docs/reviews/wave3-review-fable.md`. Each fix package has a brief (`docs/wp/FIX-7.md` to `docs/wp/FIX-10.md`) mapping that review's finding IDs to deliverables, and a tracker row in `docs/WORK.md`:

- **FIX-7** (git, cli, mcp): backslash paths, `cat-file` missing answers, typed grep failures, tree kill, diff cap and cache, mcp diff errors, budget stubs, per-job caps, unsafe path characters, `ci_log` "not recorded".
- **FIX-8** (ai runner, canary, replay shim, sync): processes outside claude's group killed after a run, a watchdog that kills claude when the JVM dies, monotonic deadline, shim under `bash -p`, secure snapshot streams, `LAUNCH_FAILED`, previous head tolerated, replay repeats logged.
- **FIX-9** (findings, jobs, review handler): live submissions never change promoted findings, per-job caps in the store, queue `Error`s, resume of interrupted AI jobs, shutdown flag, re-merge after a failed merge, strict review params, run-directory cleanup.
- **FIX-10** (app, `bin/skeptic`, `ops/`): re-reviews record `rebase_check.sh` from the app, a sync to `/mcp` seam test, contract text, shutdown order and `ExitTimeOut`, cost cap wired, interrupted resume through the API, one stoppable pre-flight, `--base`, daily run cleanup.

**Read first:**
- `CLAUDE.md`
- `docs/reviews/wave3-review-fable.md` and the earlier reviews it refers to
- the four FIX briefs
- `docs/DESIGN.md`, especially §5, §6.1, §7, §8, §13 and §14
- `docs/IMPLEMENTATION.md` §2-5 and §8
- the module READMEs
- `docs/WORK.md`, including the FIX rows, the contract change log and the open questions
- `contracts/openapi.yaml`, `contracts/mcp-tools.json` and `contracts/replay-format.md`

**Your job has three parts:**

1. **Verify the fixes.** For each finding in the wave 3 review that a FIX brief assigned, decide whether it is really fixed:
   - Does the code address the scenario the review described?
   - Does a test reproduce that scenario and fail without the fix?
   - Is a "won't fix" or "finding was wrong" claim backed by evidence?
2. **Find new defects** introduced by the fixes: regressions, new races, new trust boundaries, interactions between packages, and contract drift.
3. **Recheck the security core:**
   - Sync never runs scripts next to PR content.
   - The review run cannot reach real CLIs.
   - Only the checked snapshot bytes are promoted.
   - Tokens are scoped and revoked.
   - Processes die with the run and with the app.
   - Browsers cannot reach `/api` or `/mcp` by any path encoding.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*` credentials).
- The user's skill under `~/.claude-optz/skills/code-review/` may be read in place, never copied.
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`.
- Don't install anything into the real `~/.skeptic` or launchd.
- You may run `source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `bin/check` or `CI=true ./gradlew :<module>:check`, and `CI=true ./gradlew :workflows:skillTest`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- Throwaway experiments go under `/tmp`.

**Output:**

- Write the review in Markdown with these sections:
  - **Fix verification:** a table with one row per earlier finding ID. Columns: review, ID, verdict (fixed, partly fixed, not fixed, or not assigned), and the evidence (test name, or what is missing).
  - **New findings:** one section per package, then cross-cutting.
  - **Security core:** the rechecks above.
- **Each new finding:**
  - a severity: blocker, high, medium or low
  - `file:line`
  - a one-sentence statement of the defect
  - a concrete scenario: input or state → wrong result
  - a suggested fix
  - whether you confirmed it by running something
- **End with:**
  - the test counts you observed from the XML
  - anything you could not check, and why
  - a verdict on whether M1's code is ready for the exit check: a real install, the pre-flight canary and three real reviews, including one re-review
- Use British English, short dashes and no semicolons in prose.
