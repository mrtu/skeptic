# Review prompt - wave 3 (FIX-1 to FIX-6)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo. It runs the user's `/code-review` Claude Code skill headless (`claude -p`, on Vertex) in a sandboxed per-job run directory, serves the agent read and submission tools over MCP, and shows findings in a GitHub-like diff. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:**
- The commits from `545a864` to `d82f74b` on `master` (`git log --oneline 545a864^..d82f74b`, `git diff 545a864^ d82f74b`).
- This wave is the fix round for three earlier reviews:
  - `docs/reviews/wave2a-review-fable.md`
  - `docs/reviews/wave2b-review-fable.md`
  - `docs/reviews/wave2c-review-fable.md`
- Each fix package has a brief (`docs/wp/FIX-1.md` to `docs/wp/FIX-6.md`) mapping finding IDs to deliverables, and a tracker row in `docs/WORK.md`.

The packages:

- **FIX-1 (git, core.process, cli):** diff path decoding, line mapping errors, real goldens, a process output cap, bounded grep, blob size, and deleted-file hunks.
- **FIX-2 (workflows sync, replay shim):** a blocker where sync ran the skill script in a checkout of the PR head, so a planted `json.py` executed. Also the `rebase_check.sh` arguments, base branch pinning and replay duplicates.
- **FIX-3 (mcp):** output budget, blob size checks, exception containment, pinned-head data only, schema-true outputs, and hardened submission inputs with contract length limits.
- **FIX-4 (ai):** stream parser bounds, exact start-up assertions, abort without `system/init`, process groups for `claude`, a canary positive control, a wider pre-flight key, `ClaudeRunner.close` and the `not-a-pr: <reason>` shape.
- **FIX-5 (jobs, app, findings):** job outcomes and ledger for every ending, queue races and shutdown, SSE termination, `POST /api/session`, the peer-address check, per-token MCP slots, findings merge and query fixes, and settings in `SkepticProperties`.
- **FIX-6 (workflows review, app wiring, `bin/skeptic`, `ops/`):** review params, promote before merge, interrupt and resume, a fresh repair token, lint on a Skeptic-owned copy, job outcomes, the bundled settings schema, the pre-flight canary at start-up and on demand, and CLI and install fixes.
- **Also in range:**
  - the SKL-1 docs: the user's skill was edited outside the repo, and DESIGN §7.6 and §7.9 describe it
  - coordinator commits: the contract change log and `POST /api/preflight`

**Read first:**
- `CLAUDE.md`
- the three earlier reviews above
- the six FIX briefs
- `docs/DESIGN.md`, especially §5, §6.1, §7, §8, §13 and §14
- `docs/IMPLEMENTATION.md` §2-5 and §8
- the module READMEs
- `docs/WORK.md`, including the FIX rows, the contract change log and the open questions
- `contracts/openapi.yaml`, `contracts/mcp-tools.json` and `contracts/replay-format.md`

**Your job has three parts:**

1. **Verify the fixes.** For each finding in the three earlier reviews that a FIX brief assigned, decide whether it is really fixed:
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
  - a verdict on whether M1's code is ready for the exit check: a real install and three real reviews
- Use British English, short dashes and no semicolons in prose.
