# Review prompt - wave 2c (WF-2, APP-6)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo. It runs the user's `/code-review` Claude Code skill headless (`claude -p`, on Vertex) in a sandboxed per-job run directory, serves the agent read and submission tools over MCP, and shows findings in a GitHub-like diff. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:**
- The commits from `f66f2b6` to `4248423` on `master` (`git log --oneline f66f2b6..4248423`, `git diff f66f2b6 4248423`).
- Earlier commits were reviewed separately, in `docs/reviews/wave2a-review-fable.md` and `docs/reviews/wave2b-review-fable.md`. Don't repeat their findings unless this wave makes them worse.

The wave delivers two work packages:

- **WF-2** (`modules/workflows`, `review` packages, `app/wiring/ReviewWiring.java`, security-sensitive): the `review` job handler. Steps:
  1. Checks pre-conditions: a snapshot, facts, a sync recording, and a passing pre-flight gate.
  2. Takes the per-PR lock.
  3. Builds the run directory.
  4. Issues the job's MCP token, and revokes it at the end.
  5. Launches `claude` through AI-4's runner.
  6. Reconciles per DESIGN §7.7: head check, lint, one repair by resume, parse, merge with MCP submissions, and promote with a byte check.

  It also adds review storage (`V003`).
- **APP-6** (`bin/skeptic`, `ops/`): a Python 3 command line for the running app, and a launchd install and uninstall with `--dry-run`. The command line covers:
  - review, sync, jobs, cancel and status
  - SSE with reconnect

**Read first:**
- `CLAUDE.md`
- `docs/DESIGN.md`, especially §4, §5, §7, §10, §13 and §14
- `docs/IMPLEMENTATION.md` §2-5 and §8
- the briefs `docs/wp/WF-2.md` and `docs/wp/APP-6.md`
- the module READMEs of `ai`, `findings`, `reviewfile`, `workflows`, `jobs` and `app`
- `docs/WORK.md` (tracker rows and contract change log)
- `contracts/openapi.yaml`
- `fixtures/fake-claude/README.md`
- `ops/README.md`

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`.
- Don't install anything into the real `~/.skeptic` or launchd.
- You may run `source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `CI=true ./gradlew :workflows:check :app:check`, or `bin/check`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- Throwaway experiments go under `/tmp`.

**What to look for:**

1. **Correctness against the brief and DESIGN §7.7.**
   - Does every fake-claude scenario reach the outcome the brief lists?
   - Are the acceptance tests able to fail?
   - Look for expectations copied from output, timing-dependent tests, and missing deliverables.
2. **Security:**
   - Can a hostile agent or PR content get a file promoted that wasn't checked? Consider the snapshot versus `work/review`, symlinks, `previous.md`, and the head and base check.
   - Can a file be written outside `pr-analysis`, overwrite another PR's file, or slip past the byte check?
   - Can the job token outlive the job, or be shared across a resume?
   - Can lint or repair run untrusted text as a command?
   - What happens to the lock and the token on cancel, and on a failure in each stage?
   - Does the CLI ever talk to a non-loopback host, follow redirects or proxies, or print raw control characters from the API?
   - Are paths quoted in the install scripts? Does uninstall leave anything behind? Does anything run as root?
3. **Concurrency and robustness:**
   - per-PR lock ordering and release on every path
   - resume after budget-exceeded
   - promotion races with a manual `/code-review` run
   - disk use per run
   - what happens when the app stops during a review
4. **Conventions:**
   - public API at `dev.joao.skeptic.<module>`, with internals under `.internal` never used across modules
   - `@NullMarked`, and no nulls across modules
   - processes only through `ProcessRunner` with argument arrays
   - time only through `Clock`
   - Spring only in `app`, and Jackson 3
5. **Design drift:** behaviour that contradicts `docs/DESIGN.md`, the contracts or the module READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with one section per work package and one for cross-cutting issues.
- **Each finding:**
  - a severity: blocker, high, medium or low
  - `file:line`
  - a one-sentence statement of the defect
  - a concrete scenario: input or state → wrong result
  - a suggested fix
  - whether you confirmed it by running something
- **End with:**
  - the test counts you observed from the XML
  - anything you could not check, and why
  - a short verdict per work package: sound, sound with fixes, or needs rework
- Use British English, short dashes and no semicolons in prose.
