# Review prompt - wave UXa (FIX-22, FIX-23, ANA-1, OVL-1, UX contract, UX-1 to UX-6)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo with the user's `/code-review` Claude Code skill run headless in a sandbox, and shows the findings in a GitHub-like diff where the user can edit and export them. It never writes to GitHub (DESIGN N2). Treat PR content, the AI agent, overlay files and anything in the user's browser as untrusted.

**Scope:**
- The commits from `05c2153` to `db67298` on `master` (`git log --oneline 05c2153..db67298`).
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`, latest `waveM3b-review-fable.md`). Don't repeat their findings unless this wave leaves them unfixed or makes them worse.

The wave holds:

- **FIX-22** (backend) and **FIX-23** (frontend): the fixes for the M3b review, plus the issues from the user's first look at the installed app (`docs/feedback/2026-12-10-first-look.md`).
- **ANA-1** (`modules/analyse` `changes`): hunks to enclosing symbols, change kinds, layer rules.
- **OVL-1** (`modules/overlay` `read`, `fixtures/overlay`): the overlay reader. Overlay files are untrusted.
- **The UX round,** planned in `docs/UX.md` after the user's feedback:
  - the coordinator's contract commit (UX §8)
  - **UX-1:** rebase verdicts from sync, and the `CARRY_FORWARD` job, which writes a `human pass` with no AI
  - **UX-2:** "since the last review" and the user's review context, quoted in the agent's addendum, plus `GET /api/prs/{n}/since`
  - **UX-3:** review status and freshness, review history, the lazy repository tree, `Meta.githubUrl`
  - **UX-4:** structured trace steps on job events over SSE
  - **UX-5:** the local GitHub review draft, never posted by Skeptic
  - **UX-6:** the theme, tokens, app shell and shared UI components
- **Coordinator commits:**
  - `bin/build-slot`, a machine-wide build semaphore
  - e2e on a per-checkout port with no server reuse
  - the gate's e2e with CI settings
  - briefs, the tracker and the change log

**Read first:**
- `CLAUDE.md`.
- `docs/UX.md`, `docs/feedback/2026-12-10-first-look.md` and `docs/design/*.md`.
- The briefs `docs/wp/FIX-22.md`, `FIX-23.md`, `ANA-1.md`, `OVL-1.md` and `UX-1.md` to `UX-6.md`.
- `docs/reviews/waveM3b-review-fable.md`.
- `docs/DESIGN.md`, especially §5, §6, §7.6-7.9, §9, §10, §11, §13 and §14.
- `docs/IMPLEMENTATION.md` §2-5 and §8.
- The module READMEs and `frontend/README.md`.
- `docs/WORK.md`: the tracker, the change log and the open questions.
- `contracts/openapi.yaml` and `contracts/mcp-tools.json`.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't read the user's overlay repository.
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`, `skill`, `corpus` or `netspring`.
- Skeptic is installed and running under launchd. Never touch `~/.skeptic`, launchd or the installed app.
- **Builds:** wrap every Gradle, yarn test, yarn e2e and yarn build run in `bin/build-slot` (for example `bin/build-slot ./gradlew :workflows:check`). At most two builds run machine-wide and others wait.
- Run targeted module checks, not `bin/check`. Results are in `modules/<m>/build/test-results/*/*.xml`.
- The machine is heavily loaded. A test that times out once and passes on a rerun is load.
- Throwaway experiments and mutations only in a copy of the tree under `/tmp`.

**Your job has two parts:**

1. **Verify the fixes.** For each M3b finding that FIX-22 or FIX-23 was assigned, decide whether it is really fixed and whether a test proves it. Do the same for the first-look issues FIX-23 took.
2. **Find defects in the new work**, especially:
   - **Carry forward and re-reviews (UX-1, UX-2):**
     - Can a carry forward write a file that wasn't a pure rebase?
     - Can it lose or overwrite user edits?
     - Can it race a review or an export?
     - Can the user's context or the "since" data inject instructions into the agent, break the addendum's quoting, or exceed its bounds?
   - **Review status and history (UX-3):** are freshness and verdict right in every state, and is the history pairing sound?
   - **The tree endpoint (UX-3):** does it read only pinned commits and stay bounded?
   - **The trace (UX-4):** is untrusted agent output bounded and cleaned, are paths outside the run hidden, and are SSE order and replay right?
   - **The draft (UX-5):** is there any path to a GitHub write, are versions safe under concurrent edits, do limits hold, and does regenerate keep human edits?
   - **The overlay reader (OVL-1):** links, sizes, parse bombs, a reload race, and the join's correctness.
   - **Change analysis (ANA-1):** pairing rules, determinism, and a not-indexed side.
   - **Theme and UI (UX-6, FIX-23):**
     - The strict CSP holds in both themes.
     - No raw HTML from untrusted text.
     - Monaco stays out of the entry bundle.
     - Accessibility: contrast, focus and keyboard reach for tooltips.
   - **`bin/build-slot`:** can two processes take one slot, can a slot leak, and is a stale-slot takeover safe?
   - **Conventions:**
     - public API at `dev.joao.skeptic.<module>`, internals under `.internal`, never used across modules
     - `@NullMarked`, and no nulls across modules
     - processes only through `ProcessRunner`, time only through `Clock`
     - Spring only in `app`, and Jackson 3
   - **Design drift:** against `docs/UX.md`, DESIGN, the contracts and the READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with these sections:
  - **Fix verification:** a table with one row per assigned finding ID. Columns: ID, verdict (fixed, partly fixed, not fixed), and the evidence.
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
  - a short verdict per package
- Use British English, short dashes and no semicolons in prose.
