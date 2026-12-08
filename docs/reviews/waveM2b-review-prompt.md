# Review prompt - wave M2b (FIN-3, APP-3, WF-3, IDX-1, GRF-1, FIX-12)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo with the user's `/code-review` Claude Code skill run headless in a sandbox, and shows the findings in a GitHub-like diff where the user can edit and export them. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:**
- The commits from `2d72dc6` to `40d4514` on `master` (`git log --oneline 2d72dc6^..40d4514`).
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`, latest `waveM2a-review-fable.md`). Don't repeat their findings unless this wave makes them worse.

The wave finishes M2's planned code and starts M3:

- **FIN-3** (`modules/findings`, `edits`, `export`, merger):
  - pending human edits
  - export as a `human pass` under a PR lock, with lint and a byte check
  - anchors in the merger
- **APP-3** (`modules/app` API, `contracts/openapi.yaml`, the PR page, security-sensitive):
  - files, diff, findings, threads, review file and viewed marks
  - code reads at pinned commits
  - edits, undo and export endpoints
- **WF-3** (`modules/workflows`, `export`, `ReviewWiring`):
  - the export job
  - export before a re-review, inside the review job
- **IDX-1** (`modules/index`): the Java index:
  - classpath from the Bazel cache
  - Immutables generation and a JDT bind
  - `index.db` and `SqliteCodeFacts`
- **GRF-1** (`modules/graph`): `CodeIntel` queries, including callers with dispatch expansion.
- **FIX-12** (several modules): the backend findings of the M2a review.
- **Coordinator commits:** a `CodeIntelContract` fix and the tracker.

**Read first:**
- `CLAUDE.md`.
- The briefs `docs/wp/FIN-3.md`, `docs/wp/APP-3.md`, `docs/wp/WF-3.md`, `docs/wp/IDX-1.md`, `docs/wp/GRF-1.md` and `docs/wp/FIX-12.md`.
- `docs/reviews/waveM2a-review-fable.md`, for FIX-12 and the items passed to FIN-3 and APP-3.
- `spikes/s1/REPORT.md`, for IDX-1.
- `docs/DESIGN.md`, especially §4, §5, §7.7-7.9, §9, §11, §13 and §14.
- `docs/IMPLEMENTATION.md` §2-5 and §8.
- The READMEs of `findings`, `workflows`, `index`, `graph` and `app`, and `core.code`.
- `docs/WORK.md`: the tracker rows and the contract change log.
- `contracts/openapi.yaml`.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`, `skill`, `corpus` or `netspring`.
- Skeptic is installed and running under launchd. Never touch `~/.skeptic`, launchd or the installed app, including `~/.skeptic/repo`.
- You may run `source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `bin/check` or `CI=true ./gradlew :<module>:check`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- The machine may be heavily loaded. A test that times out once and passes on a rerun is load, not a finding.
- Throwaway experiments go under `/tmp`.

**What to look for:**

1. **Correctness against the briefs and DESIGN.**
   - Are the acceptance tests able to fail?
   - FIN-3 and WF-3:
     - Is an export all or nothing (lint, byte check, edits marked)?
     - Are ids unique under concurrency?
     - Does a re-review always see the exported file?
   - IDX-1: are symbol ids stable and per §9.3, and is the index right on `fixtures/minispring`?
   - GRF-1: dispatch, lambdas and depth limits.
   - FIX-12: is each finding really fixed?
2. **Security:**
   - Can the API read a file at a commit or path it shouldn't?
   - Can untrusted text from edits reach the review file in a way that breaks it or the lint?
   - Is every mutating endpoint behind the session token?
   - Can the index read or write outside the repository? Can it run code from the repository being indexed, through the Immutables processor, `maven_install.json` or the Bazel cache?
3. **Robustness:**
   - export under concurrent edits and reviews
   - index memory, time and pruning
   - the lock between export and review
   - large diffs in the API
4. **Conventions:**
   - public API at `dev.joao.skeptic.<module>`, internals under `.internal`, with no `.internal` access across modules
   - `@NullMarked`, and no nulls across modules
   - processes only through `ProcessRunner`, time only through `Clock`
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
