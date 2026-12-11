---
id: OVL-2
milestone: M4
depends: [OVL-1, GIT-2, CLI-1, OVL-3]
module: overlay
owns:
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/propose/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/internal/propose/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/apply/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/internal/apply/**"
  - "modules/overlay/src/*/java/dev/joao/skeptic/overlay/OverlayModule.java"
  - "modules/overlay/src/main/resources/db/overlay/**"
  - "modules/overlay/src/test/resources/propose/**"
  - "modules/overlay/src/test/resources/apply/**"
  - "modules/overlay/README.md"
  - "modules/overlay/build.gradle.kts"
  - "fixtures/overlay/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryProposals.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/ProposalSinkContract.java"
sec: true
status: todo
---

**Goal:** overlay write-back (DESIGN §10): validate the agent's and the user's overlay proposals against the overlay commit, store them, and apply approved ones with the overlay CLI, then push into `repo-overlays` and commit with `g_commit`, under a process-wide lock and only when both trees are clean. This writes to a git repository the user trusts and carries agent-written prose into it, so it is security-sensitive.

**Read:** DESIGN §1.5 (CLI behaviour, `OVERLAY_CHECKOUT_BASE`, the flow-replace quirk at `tools/find.py:1007`), §8.2, §10, §12 (`overlay_proposal`, `overlay_finding_out`), §14, IMPLEMENTATION §2-5 and §8, `modules/overlay/README.md` (OVL-1's reader), `core.overlay` (`ProposalSink`, `OverlayProposal`, `ProposalResult`), `core.git` (`GitObjects`, `LineMapper`, `DiffSource`), `core.process.ProcessRunner`, MCP-2's `OverlayProposalHandler` (what it already checks), `contracts/mcp-tools.json` (`overlay_*` inputs), `CLAUDE.md`. Read `~/IdeaProjects/repo-overlays/bin/overlay` and its tools read-only for the exact commands and what they write.

**Consumes (do not edit):** `core` ports, OVL-1's reader and `OverlaySurfaces`, `store`.

**Coordinator grants:** a new `ProposalSinkContract` in `core` test fixtures run against `InMemoryProposals` and your sink (IMPLEMENTATION §3.1 lists one, none exists), with `InMemoryProposals` changed only as the contract needs.

**Deliver:**
- **Validators**, one per kind, all at the overlay commit in Skeptic's main clone:
  - Finding: `introduced = pre-existing`, every evidence `file:line` exists at the overlay commit with the same text as at the PR base, summary up to 300 characters, at most 10 per job, no duplicate of an open overlay finding on the same symbol.
  - Learn: every file exists at the overlay commit, module is the longest `scopePath` prefix.
  - Flow: every step resolves to a file and a symbol at the overlay commit (index at that commit), cited lines have the same text at the PR base and the overlay commit and are rewritten in overlay-commit numbering (`LineMapper`), no step is in code the PR changes, notes up to 200 characters, and a question that already exists is rejected unless the user chose replace after seeing both. When the overlay commit is not indexed, the symbol checks are reported as not run (validation not `ok`) and run again on approve.
  - Flag: the evidence `file:line` is valid at the overlay commit, and both the contract text and the evidence are kept for the UI.
- **Proposal store** (`overlay_proposal`, `overlay_finding_out`, migrations under `db/overlay`, `OverlayModule.SCHEMA`) and a `ProposalSink`. A public `propose.Proposals` API for the app: list by status, get, edit (re-validates), approve (only when validation is `ok`), reject, mark replace, and the queued findings of a job.
- **`apply.OverlayApplier`** under a process-wide lock:
  1. `overlay status netspring` and `git -C <repo-overlays> status --porcelain` immediately before.
  2. Both clean: apply each approved proposal (`overlay learn`, `overlay flow`, `overlay flag`, and for findings one `overlay findings import <jsonl> --repo netspring --module M --pass skeptic-pr<N>-<date> --agent-id <session>` per job), then `overlay push netspring`, `git add` of exactly the paths written (from status before and after, never `-A` or `.`), and `g_commit -m "skeptic: overlay updates from PR #<N> (<k> findings, <j> flows, ...)"`.
  3. Either dirty: apply to the checkout only, defer push and commit, and say so. A later push-only call does step 2's push and commit when both are clean.
  4. Never `git push`, never any remote.
- Every command through `ProcessRunner` with an argument array, configured absolute paths for `overlay`, `g_commit` and `repo-overlays`, `OVERLAY_CHECKOUT_BASE` set explicitly. Agent text is one argument each, and a value that starts with `-` or holds a newline or NUL is rejected before any call. The applied commit is recorded on each proposal.
- **Fixtures:** a fake `overlay` script mimicking the commands' writes, a fake `g_commit` that records its arguments and commits, and a small `repo-overlays` seed.

**Acceptance:**
- One test per validation rule (pass and fail). A duplicate-question flow is rejected, and accepted only after replace.
- On a temporary checkout and `repo-overlays` through `OVERLAY_CHECKOUT_BASE`: an approved learn, flow and flag apply, push and commit with only touched paths staged. A dirty tree (an untracked file, or `overlay status` exit 1) defers push and commit, then push-only completes. No command line ever contains `push` for git.
- Injection: notes holding `--repo x`, `$(...)`, backticks, a leading dash or a newline never reach a command as anything but a rejected value or one argument.
- Two applies at once run one after the other.
- `ProposalSinkContract` passes on the fake and the real sink.

**Out of scope:** `overlay triage`, contract and logic rewrites, the job and its triggers (WF-6), endpoints (APP-7).

**Checks:** `CI=true ./gradlew :overlay:check :core:check`, `bin/check`, `bin/check-ownership OVL-2`. A second review by a fresh agent with the diff and DESIGN §14 before merge.
