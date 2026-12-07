---
id: FIX-2
milestone: M1
depends: [WF-1]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/snapshot/**"
  - "modules/workflows/src/main/resources/db/workflows/V004__*.sql"
  - "modules/workflows/src/test/resources/sync/**"
  - "modules/workflows/README.md"
  - "modules/ai/src/main/resources/ai/replay/shim.sh"
  - "modules/ai/src/test/java/dev/joao/skeptic/ai/internal/replay/**"
  - "fixtures/gh/**"
sec: true
status: ready
---

**Goal:** fix the confirmed findings of the Fable review of wave 2a in WF-1's sync, starting with the blocker.

**Read:** `docs/reviews/wave2a-review-fable.md` (section WF-1, and X1, X4), `docs/wp/WF-1.md`, `modules/workflows/README.md`, `contracts/replay-format.md`, DESIGN §6.1, §7.2, §7.4, §14. Read `~/.claude-optz/skills/code-review/SKILL.md`, `scripts/pr_context.sh` and `scripts/rebase_check.sh` in place, never copy them. `CLAUDE.md`.

**Deliver (each with a test that fails before the fix):**

- **W1 (blocker):** the recording must never run in a tree holding PR content. Record in a clone with no checkout of the PR head (for example a shared clone checked out at the pinned base, or no checkout if the scripts allow it: find out by running them in a test). Also set `PYTHONSAFEPATH=1` and build the environment from an explicit allow list (no inherited `GIT_*`, PATH from fixed entries), and run the review's job clone checkout only after recording. Regression test: a fixture PR that adds `json.py` (and `sitecustomize.py`) at the repository root writing a marker file: the marker never appears after sync. Tag the end-to-end part `skill` if it needs the real scripts.
- **W2:** record `rebase_check.sh` with exactly the arguments `SKILL.md` gives the agent, with the old SHAs taken from the last review (review file `Base SHA` and `Reviewed at head`, or job params). A re-review integration test replays the agent's call through the shim with no misses.
- **W3:** always generate both `gh` and `linear` wrappers (a refusing stub when the CLI isn't configured).
- **W4:** fetch and pin the PR's real base branch, not master, and fail if the script's `base_ref` differs from the params. If this needs a `MainClone` change in `git`, ask in your report and keep a local workaround.
- **W5:** compare the script's PR number with the job's. Record failing CI jobs and log excerpts through the recorded `gh` calls if the skill script exposes them, otherwise make `ci_log` say "not recorded" explicitly (coordinate through the report).
- **W6:** the integration test uses `FactsBuilder.tier1` and asserts facts exist. The cancellation test asserts the `sleep` child and the recorder JVM are gone. A write sent through the generated wrapper during sync is refused.
- **W7:** snapshot save in one transaction, order by a sortable timestamp, quote values in wrapper comments, no literal `null` in PATH, drain threads honour cancel.
- **X4:** the shim replays the last record when the duplicate counter runs past the recorded ones (update `contracts/replay-format.md` through your report, the coordinator owns it).

**Out of scope:** the review handler (FIX-5), git diff parsing (FIX-1).

**Checks:** `CI=true ./gradlew :workflows:check :ai:check`, `CI=true ./gradlew :workflows:skillTest`, `bin/check`, `bin/check-ownership FIX-2`.
