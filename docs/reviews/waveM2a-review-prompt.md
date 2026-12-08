# Review prompt - wave M2a (RVF-3, FIN-2, UI-3, UI-6, FIX-11)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo. It runs the user's `/code-review` Claude Code skill headless (`claude -p`, on Vertex) in a sandboxed per-job run directory, serves the agent read and submission tools over MCP, and shows findings in a GitHub-like diff. Treat PR content, the AI agent and anything in the user's browser as untrusted.

**Scope:**
- The commits from `ee8731d` to `ecd3408` on `master` (`git log --oneline ee8731d^..ecd3408`).
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`). Don't repeat their findings unless this wave makes them worse.

The wave starts milestone M2 (the PR workspace) and closes the M1 fix round:

- **RVF-3** (`modules/reviewfile`, `edit`): pure operations on a parsed review file, checked against the user's real `review_lint.py`:
  - log entries (`initial review`, `re-review`, `human pass`)
  - remove and insert findings
  - severity change
  - status and metadata
- **FIN-2** (`modules/findings`, `anchors`):
  - `Where` parsing
  - basename resolution within changed files
  - carry-forward anchoring by log entry
  - remapping anchors across heads
- **UI-3** (`frontend/src/features/diff`, the PR route, security-sensitive):
  - a GitHub-like stacked diff with lazy mounting
  - Monaco for the focused file
  - finding, hint and thread zones
  - viewed state
- **UI-6** (`frontend/src/features/edits`):
  - finding actions
  - add finding
  - a pending edits bar with export
- **FIX-11** (several modules): the findings of `docs/reviews/wave4-review-fable.md`.
- **A coordinator commit:** the shared API client sends the session token.

**Read first:**
- `CLAUDE.md`
- `docs/DESIGN.md`, especially §4, §7.7-7.9, §11 and §14
- `docs/IMPLEMENTATION.md` §2-5 and §8
- the briefs `docs/wp/RVF-3.md`, `docs/wp/FIN-2.md`, `docs/wp/UI-3.md`, `docs/wp/UI-6.md`, `docs/wp/FIX-11.md`
- `docs/reviews/wave4-review-fable.md` (for FIX-11), `spikes/s2/REPORT.md` (for UI-3), `contracts/csp.txt`
- the READMEs of `reviewfile`, `findings`, `mcp`, `jobs`, `workflows` and the frontend code under `frontend/src`
- `docs/WORK.md` (tracker rows and contract change log)
- `contracts/openapi.yaml`

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`.
- Don't install anything into the real `~/.skeptic` or launchd.
- You may run `source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `bin/check` (it runs the Gradle checks, the frontend lint, Vitest and Playwright), or `CI=true ./gradlew :<module>:check`, or `yarn vitest run` in `frontend/`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- Throwaway experiments go under `/tmp`.

**What to look for:**

1. **Correctness against the briefs and DESIGN.**
   - Are the acceptance tests able to fail?
   - Look for expectations copied from output, timing-dependent tests, and missing deliverables.
   - For RVF-3: does every operation keep untouched blocks byte-identical and lint clean?
   - For FIN-2: are ambiguous names ever guessed, and is remapping right for renames, deletions and shifts?
   - For FIX-11: is each finding really fixed?
2. **Security:**
   - Can untrusted text (finding bodies, thread comments, file names, review file content) reach the DOM as HTML, or break out of the CSP?
   - Does every mutating call carry the session token, and only to the app?
   - Can a hostile `Where` or review file make anchoring read outside the repository or loop?
   - Can a draft or disposition from a run that promoted nothing reach the store the UI reads?
3. **Robustness:**
   - large PRs in the diff view (memory, many files, long lines)
   - Monaco lifecycle
   - viewed state when the blob changes
   - MSW mocks drifting from `contracts/openapi.yaml`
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
