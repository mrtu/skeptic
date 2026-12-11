# Review prompt - wave THR (THR-1 to THR-7, FIX-31, FIX-32)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo with the user's `/code-review` Claude Code skill run headless in a sandbox, and shows the findings in a GitHub-like diff. The user can edit them, export them, and prepare a GitHub review to post themselves. Skeptic never writes to GitHub (DESIGN N2). Treat PR content, the AI agent, overlay files and anything in the user's browser as untrusted.

**Scope:**
- The THR round's commits on `master`: `git log --oneline --grep='^THR-\|^FIX-3[12]' c236c31c..ce0dd182`, and the coordinator commits between them (`git log --oneline c236c31c..ce0dd182`).
- Other packages merged in the same window (IDX-2, GRF-2, GRF-3, ANA-2, ANA-3, OVL-3, UX-12, UX-13, UI-5, UI-8, WF-5, APP-8) are out of scope, except where a THR package touches them.
- Earlier waves were reviewed separately (`docs/reviews/wave*-review-fable.md`, latest `waveUXb-review-fable.md`). Don't repeat their findings unless this wave leaves them unfixed or makes them worse.

The THR round builds **finding threads**, which the user asked for:
- a stored conversation with the agent on each finding
- the agent's changes arrive only as proposals that the user accepts or rejects, never applied directly
- an append-only, attributed event history per finding, with rollback through inverse pending edits that never rewrite history

Design: `docs/design/finding-threads.md`, with the user's decisions at its end:
- replies run in their own lane
- the user's review model at medium effort, capped at $2 per reply and never past the PR's remaining cap
- re-reviews don't read threads
- THR-8 is deferred

The packages:
- **THR contract** (coordinator): `core.finding` `AskScope`, `AskSink` and its contract, `ProposalKind`, `ProposalSubmission`, and the OpenAPI and MCP additions.
- **THR-1** (findings): the per-finding event log.
  - triggers capture every change to the finding tables
  - `EventScopes.within` attributes each change to an actor in its own transaction
  - `finding_event` is append-only, with before and after snapshots, a backfill, and `NoUnattributedEvents`
- **THR-2** (findings): threads and proposals in the store.
  - thread messages are append-only
  - proposals are PROPOSED, then accepted or rejected, with stale and lapsed states
  - the ANCHOR and REOPEN edit kinds, the ask sink, `ReopenProbe`, and the rollback planner
- **THR-3** (mcp, ai): the agent's finding-scoped ask.
  - tokens resolve to one finding's registry
  - read-only navigation tools: no shell, clone or writes
  - the injection scenario
- **THR-4** (workflows, jobs): the ASK job.
  - prepare, run and seal
  - the budget is the lesser of the reply cap and the PR's remainder
  - timeouts that sleep doesn't count against
  - system messages in fixed words
  - an ask lane in the queue, and actors passed to the event log
- **THR-5** (app, findings): the thread, proposal, activity and rollback API.
  - replies start only from the user's POST, after the gate, budget and queue checks
  - ask tokens are routed to their own registry
  - proposals attach to an ask's system message
  - `NoUnattributedEvents` runs in the app
- **THR-6** (frontend): the finding detail with its thread, the composer, and the proposal cards.
- **THR-7** (frontend): a finding's timeline, the PR's Activity tab, and rollback through a previewed plan.
- **FIX-31:** the PR body stored from the skill's `pr_context.sh --json`, bounded, and finding reveals that wait for the editor.
- **FIX-32:** a job's run time counted once when it is read just as its ending commits.

**Read first:**
- `CLAUDE.md`.
- `docs/design/finding-threads.md`.
- The briefs `docs/wp/THR-1.md` to `THR-7.md`, `FIX-31.md` and `FIX-32.md`.
- `docs/DESIGN.md` §5, §7, §11, §12, §13 and §14.
- `docs/IMPLEMENTATION.md` §2-5 and §8.
- The `findings`, `workflows`, `jobs`, `mcp`, `ai` and `app` READMEs, and `frontend/README.md`.
- `docs/WORK.md`: the tracker and the notes.
- `contracts/openapi.yaml` and `contracts/mcp-tools.json`.

**Constraints:**
- Do not edit, commit or push anything.
- Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`).
- Don't read the user's overlay repositories.
- Don't call `claude`, `gh` or the network, and don't run tests tagged `live`, `corpus` or `netspring`.
- Skeptic is installed and running under launchd. Never touch `~/.skeptic`, launchd or the installed app.
- **Builds:** wrap every Gradle, yarn test, yarn e2e and yarn build run in `bin/build-slot`. At most two builds run machine-wide and others wait.
- Run module checks in a clean clone under `/tmp`, not in the repository.
- The Mac may sleep. A run that spans a sleep (`pmset -g log`) tells you nothing about timing.

**Find defects, especially:**
- **Proposals only:**
  - Can any path apply an agent change without the user's accept: the ask sink, seal, export, rollback, a reopen, or a stale or lapsed proposal?
  - Can a proposal reach another finding or another PR?
  - Are the 5 proposals per job and one per kind enforced in the store, not only in the tools?
- **History:**
  - Is every write to the finding tables attributed, including migrations, backfills, export, merge, carry, rollback and the app's paths?
  - Can a row in `finding_event` be updated or deleted by any path?
  - Do snapshots capture every column after V14?
  - Does a rollback of a rollback restore the right state?
  - Does a rollback ever rewrite history, or apply without the plan hash the user saw?
- **The agent's sandbox:**
  - Can an ask token be replayed, used after its job, or used for another finding?
  - Does the tool list ever include Bash, Edit or Write?
  - Is untrusted text from the thread, the finding or the PR bounded and kept as data?
  - Can a system message ever carry model text?
- **Money:**
  - Can a reply start without the user's POST, exceed $2, or exceed the PR's remainder?
  - Is the cost recorded on every ending?
  - Can the queue run two asks of one finding at once?
  - Do the jobs lane rules hold across a restart, and are ask runs left RUNNING after a crash swept?
- **Sleep and timing (THR-4, FIX-32):**
  - Does a sleep ever count against the ask timeout?
  - Is the FIX-32 lock free of deadlock with `queueLock` and listeners?
- **The UI (THR-6, THR-7):**
  - Is every message, rationale, payload and reason rendered as text?
  - Can a proposal be accepted while stale without the confirmation?
  - Does the rollback dialog send the plan hash it showed?
  - Are keyboard, focus and contrast right in both themes?
- **FIX-31:**
  - Is the PR body bounded and kept as text end to end: sync, store, API, UI and the review's context?
  - Does the reveal wait hold, and is the 60-second safety limit sane?
- **Conventions:**
  - public API at `dev.joao.skeptic.<module>`, internals under `.internal`
  - `@NullMarked`, and no nulls across modules
  - processes only through `ProcessRunner`, time through `Clock`
  - Spring only in `app`, and the strict CSP
- **Design drift:** against `finding-threads.md`, DESIGN, the contracts and the READMEs.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Skip style nits unless they hide a bug.

**Output:**
- **Findings:** one section per package, then cross-cutting. For each finding give:
  - a severity: blocker, high, medium or low
  - `file:line`
  - a one-sentence statement of the defect
  - a concrete scenario: input or state → wrong result
  - a suggested fix
  - whether you confirmed it by running something
- **End with:**
  - the test counts you observed
  - anything you could not check, and why
  - a short verdict per package
  - whether finding threads are ready for the user to use daily
- Keep the review under 40 KB, and use British English, short dashes and no semicolons in prose.
