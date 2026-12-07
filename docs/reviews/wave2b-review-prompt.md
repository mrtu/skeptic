# Review prompt - wave 2b (AI-4, MCP-2, APP-2, APP-5)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo. It runs the user's `/code-review` Claude Code skill headless (`claude -p`, on Vertex) in a sandboxed per-job run directory, serves the agent read and submission tools over MCP, and shows findings in a GitHub-like diff. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:** the commits from `21f3a24` to `c73d4cd` on `master` (`git log --oneline 21f3a24^..c73d4cd`, `git diff 21f3a24^ c73d4cd`). Earlier commits were reviewed separately. The wave delivers four work packages plus coordinator changes:

- **AI-4** (`modules/ai`, `runner` and `canary` packages, `fixtures/fake-claude`, security-sensitive). It covers:
  - `ClaudeRunner`: the exact argv and env of DESIGN §7.3, replay shims installed into `control/bin`, `trace.jsonl` with an index, and start-up assertions, including the skill expansion read from the session transcript
  - budget, cancel and resume
  - a per-run canary TCP listener, a review-file snapshot into `control/`, and a pre-flight canary job with a gate
- **MCP-2** (`modules/mcp`, `submit` packages): `submit_finding`, `submit_disposition`, `submit_hint`, and `overlay_*` behind a flag. Each validates anchors against git and stores only through `SubmissionSink` and `ProposalSink`.
- **APP-2** (`modules/app`, `api/jobs`, `api/prs`, `wiring`, plus the SQLite `FactsStore` in `modules/workflows`): the jobs and PR REST API, SSE progress with `Last-Event-ID`, and the Spring wiring that runs the job queue with the sync handler.
- **APP-5** (`modules/app`, `mcp` package, security-sensitive): a hand-written MCP Streamable HTTP transport at `/mcp` (stateless, protocol 2026-07-28), with per-job bearer tokens, loopback-only access, size limit, timeout and concurrency cap.
- **Coordinator commits:**
  - public factories in `jobs`, `workflows`, `findings` and `analyse`
  - job queue fixes: cancellation status, two deterministic workers, deduplication of jobs without a PR
  - app security filter fix: percent-encoded paths
  - DESIGN §7.3, §7.4 and §7.6 amendments

**Read first:**
- `CLAUDE.md` and `docs/DESIGN.md` (§5, §7, §8, §13 and §14 especially)
- `docs/IMPLEMENTATION.md` §2-5 and §8
- the briefs `docs/wp/AI-4.md`, `docs/wp/MCP-2.md`, `docs/wp/APP-2.md` and `docs/wp/APP-5.md`
- the module READMEs and `docs/WORK.md` (tracker rows and contract change log)
- `contracts/openapi.yaml` and `contracts/mcp-tools.json`
- `spikes/s3/REPORT.md` and `spikes/s4/REPORT.md`

The briefs say what each package was meant to deliver and how it should be accepted.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`.
- You may run `source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `CI=true ./gradlew :ai:check :mcp:check :app:check :jobs:check :workflows:check`, or `bin/check`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- Throwaway experiments go under `/tmp`.

**What to look for:**

1. **Correctness against the briefs and DESIGN.** Is every acceptance item covered by a test that can fail? Look for:
   - goldens copied from the implementation's output
   - tests that pass trivially or depend on timing
   - deliverables that are missing or stubbed
   - responses that don't validate against `contracts/openapi.yaml` or `contracts/mcp-tools.json`
2. **Security:**
   - **Runner:** can the agent widen its permissions through argv or env? Can it fool the start-up assertions or the expansion check, avoid or abuse the canary, bypass the pre-flight gate, outlive the run, or change the review file after the snapshot?
   - **MCP:** can a token be bypassed, leaked or reused? Can one job read another job's PR or commits? Can a web page reach `/mcp` or `/api` (CSRF, DNS rebinding, encoded paths)? Is there unbounded input or output?
   - **Submissions:** can hostile anchors, paths or text escape the repository, inject git options, or be stored and later rendered unsafely?
3. **Concurrency and robustness:**
   - job queue workers, deduplication, cancel versus completion races
   - SSE replay and ordering, subscriptions leaking on disconnect
   - process trees on cancel, executors and threads left running when the Spring context stops
4. **Conventions:**
   - public API at `dev.joao.skeptic.<module>`, internals under `.internal`, never used across modules
   - `@NullMarked`, no nulls across modules
   - processes only through `ProcessRunner` with argument arrays, time only through `Clock`
   - Spring only in `app`, Jackson 3
5. **Design drift:** behaviour that contradicts `docs/DESIGN.md`, the contracts, or the module READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with one section per work package, one for the coordinator commits, and one for cross-cutting issues.
- **Each finding:** a severity (blocker, high, medium, low), `file:line`, a one-sentence statement of the defect, and a concrete scenario (input or state → wrong result). Add a suggested fix and say whether you confirmed it by running something.
- **End with:**
  - the test counts you observed from the XML
  - anything you could not check and why
  - a short verdict per work package: sound, sound with fixes, or needs rework
- Use British English, short dashes and no semicolons in prose.
