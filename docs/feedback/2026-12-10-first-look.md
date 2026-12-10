# User feedback - first look at the installed app (2026-12-10)

From the user's first session with the UI at HEAD `0896091`, on the three PRs reviewed at the M1 exit (18315, 18304, 18260). Mapped to what DESIGN already says and to the work that will carry it.

## Polish and clarity

| # | Feedback | DESIGN | Where it goes |
|---|---|---|---|
| P1 | The queue's actions don't say whether a PR was already reviewed, or whether "Start review" is a first run or a re-run. Needs stats and visual feedback | §11.1 lists review state per PR | UX package: review history per PR (runs, heads reviewed, last verdict, cost) |
| P2 | No icon that marks what the bot wrote | - | UX: a Skeptic mark on everything the agent produced (findings, hints, dispositions) versus human edits |
| P3 | No dark mode, the UI needs polish | §11 says GitHub-like | UX: theme tokens, light and dark, GitHub-like styling |
| P4 | "Running" should show live what the agent is doing (the agentic loop). WebSockets suggested | §7.6: `stream-json` to `trace.jsonl`, progress over SSE | UX: a live trace panel over the existing SSE stream (tool calls, files read, findings submitted) |
| P5 | The file tree should show the whole project, loading and unloading folders on click, with the PR's files placed in it | §11.2 tree of changed files | UX: a lazy repository tree at the head, changed files marked |
| P6 | The Jobs tab needs more information, and tooltips on the main elements | §11.1 Jobs: stage timings, cost, trace, denials, canary | UX: stages, denials, canary, model, turns; tooltips across the app |
| P7 | The Findings column has no number | - | FIX-23 (already) |
| P8 | The review conclusion (approve, request changes) as a badge on the main page | - | UX: verdict badge in the queue and on the PR page |
| P9 | Panes in sync: a click in the tree jumps the diff, scrolling the diff selects the file in the tree, a click on a finding jumps to it | - | UX |

## Re-reviews

| # | Feedback | DESIGN | Where it goes |
|---|---|---|---|
| R1 | A review is marked updated or stale when the PR's commits change | §7.8 re-review on a new head | UX: review freshness (reviewed head versus current head) |
| R2 | Detect when new commits are only a rebase (same changes) to avoid a re-review, or run one that knows what changed since the last | §7.8 step 3: on a pure rebase the UI offers to carry everything forward with no AI. `rebase_check.sh` runs at sync | Re-review package: rebase verdict from the sync recording, "carry forward" action, and a re-review that is told the range diff |
| R3 | Re-reviews contextualised with the previous review | §7.8: the skill reads `previous.md` and dispositions every ID | Re-review package: show what the previous review said next to what changed |
| R4 | Add information, a question or context to a review or re-review when starting it, as one can with a skill call | - | Re-review package: a "context for this review" field passed to the agent |

## Larger features

| # | Feedback | DESIGN | Where it goes |
|---|---|---|---|
| L1 | **Explain mode:** understand what the PR does by navigating a graph of the affected flows, with the changes as midpoints, and the review's fixes, features and mistakes placed on it. Needs planning to be intuitive | §11 Flow tab (UI-5), plan and units (ANA-2), entry paths (GRF-2) | Design first (a short spec with mock-ups), then fold into M4's Flow and plan packages |
| L2 | **Local review before GitHub:** prepare the review in Skeptic, review it, then submit to GitHub. Markdown editor and preview with shortcuts, links on paste, list continuation on Enter, from a reliable and secure component | N2: **never writes to GitHub**. The user's standing instruction: no writes to PRs for now | Needs a decision: see below |
| L3 | **Challenge a review** with another agent, then a re-review that combines the evidence of both | - | Design first |

## Later in the same session

| # | Feedback | Where it goes |
|---|---|---|
| P10 | Link commits to GitHub too: every SHA shown links to its commit on GitHub | UX (a plain link, a read, N2 holds) |
| P11 | Make the UI modern and compact, tailored for good reviews | UX: the design direction for every UX package |

## Decisions (user, 2026-12-10)

- **L2:** Skeptic prepares the review locally (summary and line comments, markdown editor with preview) and the user posts it. N2 stays: no GitHub write path, no write-capable token. "Submit" copies the review or opens GitHub's review page.
- **Order:** polish and re-review work first, then M4. ANA-1 and OVL-1 finish, other M4 packages wait. Explain mode (L1) is designed into M4's Flow and plan work.
- **L3:** challengers are Claude models only for now (another model or effort, then a merge of evidence). The design must allow other vendors later.
- **Carry forward** (UX-1): writes a `human pass` entry (every finding kept, no AI ran), and only on the user's click, never automatically after a sync.
- **File tree** (UX-8): the whole repository by default, loaded lazily, with the PR's folders open and changed files marked. A toggle shows changed files only.
- **GitHub draft** (UX-5, UX-10): blockers and warnings become line comments by default, suggestions and nits go in the summary. Any finding can be ticked to become a line comment.
- Still open: the context field on carry forward and export, the live cost (price table or tokens only), and the Explain-mode and challenge-review questions in `docs/design/`.
- **Overlays (2026-12-10):** the overlay building logic (the user's overlay workflow and its file format) may be changed where that improves it and fits Skeptic's needs. It is no longer a fixed external format. Before OVL-2, a design note `docs/design/overlay-format.md` proposes the changes, for example: entries keyed by Skeptic's symbol ids (DESIGN §9.3) rather than joined by name, so overloads are never ambiguous, one recorded overlay commit per module rather than the most common `sourceHash`, `reviewedAt` and the join kind on each entry, and the shape of flows and surfaces that the Flow view and the cross-checks need. It needs read access to the real overlay repository and its builder, which the user grants at that time.

## Finding threads and history (user, 2026-12-10)

- **Ask:** talk to the agent on each finding, store the conversation on the finding, and let the agent update the finding from the context given, or void it. Keep the full history (events) to roll back or investigate how the review evolved.
- **Decisions:** the agent's changes land as proposals the user accepts or rejects (pending edits marked as proposed by the agent, with the message that justified them), never applied directly. History is an append-only event log per finding, and rollback creates the inverse edits as new events, never rewriting history. Built right after the M2 and M3 exit checks, before M4, as a small round (THR). It extends DESIGN's Phase 5 `ask` job.
