# Review prompt - wave M2c (FIX-13, FIX-14, FIX-15, MCP-3)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo with the user's `/code-review` Claude Code skill run headless in a sandbox, and shows the findings in a GitHub-like diff where the user can edit and export them. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:**
- The commits from `a741982` to `880c60a` on `master` (`git log --oneline a741982^..880c60a`).
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`, latest `waveM2b-review-fable.md`). Don't repeat their findings unless this wave leaves them unfixed or makes them worse.

The wave is the fix round for the M2b review, plus the first M3 package:

- **FIX-13** (`modules/findings`, `modules/workflows`): the backend findings of the M2b review, including:
  - a linter probe, so edits and exports are refused while the skill's linter rejects a `human pass`
  - a merge that takes each finding's status from the review file
  - stale edits that lapse
  - no export over a review that can still be resumed
  - fenced blocks kept, and backups of the file before an export
  - human anchors kept, and an export that is idempotent after a crash
  - abandoned drafts and a leftover sweep
- **FIX-14** (`modules/app`, `frontend`, `contracts/openapi.yaml`): the app side of the M2b review and the frontend side of the M2a review, including:
  - forms built on the skill's fields
  - the linter gate on edits and export
  - the API's refusal for a resumable review
  - the cleanup sink and large diffs
  - Monaco out of the entry bundle
  - one session-token path in the client
  - lapsed edits shown in the export result
- **FIX-15** (`modules/index`, `modules/graph`, `core.code`): the index and graph findings of the M2b review, including:
  - per-unit index failures
  - overrides inherited through interfaces
  - safe pruning and re-indexing
  - super calls that are not expanded
  - bounded, truncation-aware graph queries
  - a lambda-stable graph diff
- **MCP-3** (`modules/mcp` `nav`, `contracts/mcp-tools.json`, security-sensitive): the agent's code navigation tools over `CodeIntel` and `CodeFacts`, scoped to the review's pinned commits. They are not yet registered in the app (APP-4 does that).
- **Coordinator commits:** the M3 briefs and a hardened ai canary test.

**Read first:**
- `CLAUDE.md`.
- The briefs `docs/wp/FIX-13.md`, `docs/wp/FIX-14.md`, `docs/wp/FIX-15.md` and `docs/wp/MCP-3.md`. The FIX briefs map each M2b finding ID to a deliverable.
- `docs/reviews/waveM2b-review-fable.md` and `docs/reviews/waveM2a-review-fable.md`.
- `docs/DESIGN.md`, especially §4, §7.7-7.9, §8, §9, §11, §13 and §14.
- `docs/IMPLEMENTATION.md` §2-5 and §8.
- The READMEs of `findings`, `workflows`, `index`, `graph`, `mcp` and `app`, and `core.code`.
- `docs/WORK.md`: the tracker rows and the contract change log.
- `contracts/openapi.yaml` and `contracts/mcp-tools.json`.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`, `skill`, `corpus` or `netspring`.
- Skeptic is installed and running under launchd. Never touch `~/.skeptic`, launchd or the installed app, including `~/.skeptic/repo`.
- Other builds run on this machine. Run one Gradle build at a time, targeted at a module (`source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `CI=true ./gradlew :<module>:check` or `:<module>:test --tests ...`), not `bin/check`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- The machine may be heavily loaded. A test that times out once and passes on a rerun is load, not a finding.
- Throwaway experiments go under `/tmp`.

**Your job has two parts:**

1. **Verify the fixes.** For each M2b finding (and each M2a frontend finding) that a FIX brief assigned, decide whether it is really fixed:
   - Does the code address the scenario the review described?
   - Does a test reproduce that scenario and fail without the fix?
   - Is a "won't fix" or "finding was wrong" claim backed by evidence?
2. **Find new defects** in the fixes and in MCP-3:
   - **Correctness:** are the acceptance tests able to fail? Look for expectations copied from output, timing-dependent tests and missing deliverables.
   - **Export and edits:**
     - Is an export still all or nothing, under concurrent edits, reviews and crashes?
     - Can the linter probe be fooled or left stale?
     - Can a lapsed edit be lost silently?
     - Can backups or the leftover sweep delete or overwrite the wrong file?
   - **Index and graph:** are pruning and re-indexing safe while queries run? Are truncation flags always set when results are cut?
   - **MCP-3:**
     - Can a tool reach a commit other than the review's base and head?
     - Can a missing or failed index ever read as an empty result?
     - Is output bounded?
     - Do outputs validate against `contracts/mcp-tools.json`?
   - **App and frontend:**
     - Is every mutating endpoint still behind the session token?
     - Does the client recover from a rotated token without loops?
     - Is untrusted text (outcomes, lapsed-edit messages) rendered safely?
   - **Conventions:**
     - public API at `dev.joao.skeptic.<module>`, internals under `.internal`, never used across modules
     - `@NullMarked`, and no nulls across modules
     - processes only through `ProcessRunner`, time only through `Clock`
     - Spring only in `app`, and Jackson 3
   - **Design drift:** behaviour that contradicts `docs/DESIGN.md`, the contracts or the module READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with these sections:
  - **Fix verification:** a table with one row per assigned finding ID. Columns: review, ID, verdict (fixed, partly fixed, not fixed), and the evidence (test name, or what is missing).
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
- Use British English, short dashes and no semicolons in prose.
