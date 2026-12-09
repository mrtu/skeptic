# Review prompt - wave M3 (WF-4, APP-4, UI-4, FIX-16, FIX-17, FIX-18)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo with the user's `/code-review` Claude Code skill run headless in a sandbox, and shows the findings in a GitHub-like diff where the user can edit and export them. It now also indexes Java code for navigation by the agent and the user. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:**
- The commits from `6e468cc` to `64d5767` on `master` (`git log --oneline 6e468cc^..64d5767`).
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`, latest `waveM2c-review-fable.md`). Don't repeat their findings unless this wave leaves them unfixed or makes them worse.

The wave finishes M3's code and fixes the M2c review:

- **WF-4** (`modules/workflows` `index`, `app/wiring/IndexWiring`):
  - the `index` job, run in a child JVM from a temporary export
  - head and merge-base indexed after each sync, and master nightly
  - pruning to a keep-set
- **APP-4** (`modules/app` `api/code`, `CodeWiring`, `McpWiring`, `contracts/openapi.yaml`, security-sensitive):
  - code intelligence endpoints at pinned commits
  - code beans on the index read pool
  - MCP-3's navigation tools registered for reviews
- **UI-4** (`frontend/src/features/code`, the code route, security-sensitive):
  - Monaco providers over the code API
  - the context menu and shortcuts, the trail, the symbol panel and the code screen
- **FIX-16** (`findings`, `reviewfile`, `jobs`, `workflows` review and export): the backend findings of the M2c review.
  - lapses only after lint
  - closed edits
  - crash recovery
  - the linter probe off the lock
  - resume refusing a changed file
  - export after the review's checks
  - dismissing and settling ended jobs
  - narrower guards
- **FIX-17** (`app` API and wiring, `frontend`, `contracts/openapi.yaml`, security-sensitive):
  - the app and UI side of the M2c review: closed edits shown, a dismiss endpoint and button, a non-blocking linter gate, one-field edits
  - UI-4 wired into the PR diff and sidebar
  - smoke tests failing on any 5xx
- **FIX-18** (`index`, `graph`, `mcp` navigation, `core.code`, `app/api/code`): the index, graph and navigation findings of the M2c review.
  - `tests_for` without test entry points
  - truncation flags on every list
  - one snapshot per query
  - a cheaper whole-commit diff
  - skipped units in the status
  - compile errors by path
- **Coordinator commits:** briefs, the tracker, the contract change log, and README sections.

**Read first:**
- `CLAUDE.md`.
- The briefs `docs/wp/WF-4.md`, `APP-4.md`, `UI-4.md`, `FIX-16.md`, `FIX-17.md` and `FIX-18.md`. The FIX briefs map each M2c finding ID to a deliverable.
- `docs/reviews/waveM2c-review-fable.md`.
- `docs/DESIGN.md`, especially §5, §7.7-7.9, §8, §9, §11, §12, §13 and §14.
- `docs/IMPLEMENTATION.md` §2-5 and §8.
- `spikes/s1/REPORT.md` (index memory and time) and `spikes/s2/REPORT.md` (Monaco).
- The READMEs of `findings`, `jobs`, `workflows`, `index`, `graph`, `mcp`, `app` and `frontend`, and `core.code`.
- `docs/WORK.md`: the tracker rows and the contract change log.
- `contracts/openapi.yaml` and `contracts/mcp-tools.json`.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`, `skill`, `corpus` or `netspring`.
- Skeptic is installed and running under launchd. Never touch `~/.skeptic`, launchd or the installed app, including `~/.skeptic/repo`.
- Other builds may run on this machine. Run one build at a time, targeted at a module (`source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `CI=true ./gradlew :<module>:check` or `:<module>:test --tests ...`, or the frontend's `yarn` scripts), not `bin/check`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- The machine may be heavily loaded. A test that times out once and passes on a rerun is load, not a finding.
- Throwaway experiments go under `/tmp`.

**Your job has two parts:**

1. **Verify the fixes.** For each M2c finding that a FIX brief assigned, decide whether it is really fixed:
   - Does the code address the scenario the review described?
   - Does a test reproduce that scenario and fail without the fix?
2. **Find new defects** in WF-4, APP-4, UI-4 and the fixes:
   - **Correctness:** are the acceptance tests able to fail? Look for expectations copied from output, timing-dependent tests and missing deliverables.
   - **Index job:**
     - Can a child JVM outlive its job or the app?
     - Can pruning remove a commit something still reads?
     - Is the temporary export always deleted?
     - Can the export or the index read or write outside their directories, or run code from the indexed repository?
   - **Code API and UI:**
     - Can any endpoint read a commit or path no synced PR pinned?
     - Can untrusted text (Javadoc, names, reasons, outcomes) reach the DOM or a Monaco hover as HTML or a trusted link?
     - Is Monaco still out of the entry bundle?
     - Are not-indexed and truncated results always said plainly?
   - **Export and jobs:**
     - Is an export still all or nothing?
     - Can a lapse, a dismiss or a settle lose user work or leave a job in a wrong state?
     - Is every mutating endpoint behind the session token?
   - **Graph:**
     - Does one snapshot per query hold under concurrent re-index and prune?
     - Can the diff cache serve a stale diff?
     - Is output bounded everywhere?
   - **Conventions:**
     - public API at `dev.joao.skeptic.<module>`, internals under `.internal`, never used across modules
     - `@NullMarked`, and no nulls across modules
     - processes only through `ProcessRunner`, time only through `Clock`
     - Spring only in `app`, and Jackson 3
   - **Design drift:** behaviour that contradicts `docs/DESIGN.md`, the contracts or the module READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with these sections:
  - **Fix verification:** a table with one row per assigned M2c finding ID. Columns: ID, verdict (fixed, partly fixed, not fixed), and the evidence (test name, or what is missing).
  - **New findings:** one section per package, then cross-cutting.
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
  - a short verdict per work package: sound, sound with fixes, or needs rework
  - whether M3's code is ready for its exit check on the installed app
- Use British English, short dashes and no semicolons in prose.
