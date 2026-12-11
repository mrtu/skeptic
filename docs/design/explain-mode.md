# Explain mode (L1)

Design note for the user's request: understand what a PR does by navigating a graph of the affected flows, with the changes as midpoints, and the review's features, fixes and mistakes placed on it. Status: proposal, for the user's decision. Builds on M4's Flow tab (UI-5), plan and units (ANA-2), cross-cutting paths (GRF-2) and the Plan panel (UI-8).

## 1. The problem

A diff is ordered by file path. A reviewer wants to know, in order: what user-visible behaviour changes, through which entry points, which changed code sits on each path, and what the review thinks of each step. Today that knowledge exists in pieces: entry paths per symbol (`/api/code/{sha}/entry-paths`), units with risk and bundles (ANA-2), the agent's intent, risk and question hints, and the findings with anchors. Explain mode joins them into a guided reading of the PR.

## 2. Options

**A. Graph first.** A large canvas of every entry point to every changed symbol, findings as badges on nodes. Powerful for a small PR, unreadable for a PR touching 30 symbols, and it leaves the reader to find an order. The canvas becomes the thing to understand.

**B. Tour first (stories).** The PR is cut into a few *stories*: one per entry point, or group of entry points, that reaches changed code. Each story is a path read left to right, entry point to the deepest changed symbol, with the changed symbols as the stops. The reader picks a story and steps through it. The graph is a small map of the current story only.

**C. Agent narrative.** An `ASK`-style job writes a walkthrough in prose. Readable, but costs a run per PR, can be wrong in ways that are hard to see, and its order is not checkable.

**Recommendation: B, with A as its map and C left out for now.** Stories are deterministic (computed from the index and the plan, no AI cost), so they are reproducible and cheap. The agent's contribution is the annotations it already submits (hints, findings), placed on the stops. A narrative (C) can be added later as an optional hint kind once the tour exists.

## 3. Interaction, step by step

The Explain tab replaces the right pane's tabs with a wide view (the diff stays in the centre pane).

```
┌ #18315 Save experiments per org · Explain ───────────────────────────────────────────────────┐
│ What this PR does                       │ Story 1 of 3 · Save an experiment                    │
│ ● 1 Save an experiment    ✕1 ▲1  ◆      │                                                      │
│ ○ 2 Archive experiments   ▲1     ◆      │  [GraphQL Mutation.saveExperiment]                   │
│ ○ 3 Nightly cleanup job          ◆      │        │                                             │
│ ○ Not on any path: config, docs (2)     │        ▼                                             │
│                                         │  ExperimentFetcher.save                              │
│ ◆ Intent (agent): experiments now       │        │                                             │
│   belong to an org, and saving checks   │        ▼                                             │
│   the caller's org.                     │  (ExperimentService.save) ◀ step 3  ✕B1 ▲W1          │
│                                         │        │                                             │
│                                         │        ▼                                             │
│                                         │  (ExperimentDao.save)    ▲W2                         │
├─────────────────────────────────────────┴──────────────────────────────────────────────────────┤
│ Step 3 of 4 · ExperimentService.save · changed: signature, body          ◀ Previous  Next ▶    │
│ ┌ Change at this step ──────────────────────────────┐ ┌ What the review says ──────────────────┐│
│ │ - void save(Experiment e)                         │ │ ◆ Intent: now takes the caller's org   ││
│ │ + void save(Experiment e, OrgId org)              │ │ ✕ 18315-B1 Tenant leak in fallback ◆   ││
│ │ +   require(org.equals(e.org()))                  │ │ ▲ 18315-W1 Missing org scope       ◆   ││
│ │   Open in diff ↗                                  │ │ ? Question: are batch callers updated? ││
│ └───────────────────────────────────────────────────┘ └────────────────────────────────────────┘│
└────────────────────────────────────────────────────────────────────────────────────────────────┘
```

1. **Open.** "Explain" in the PR header (shortcut `x`). The left column lists the stories, each named by its entry point's display name ("GraphQL Mutation.saveExperiment" becomes "Save an experiment" only if an intent hint names it, otherwise the entry point name stays), with severity counts and a Skeptic mark if the agent left an intent hint on it. Changed code reached from no entry point is grouped last ("Not on any path"), so nothing is hidden.
2. **Pick a story.** The map shows only this story's path, top to bottom: entry point, then each step. Changed symbols are filled nodes (colour by change kind), unchanged connecting symbols are hollow and collapsed into "3 calls" when there are more than two in a row. Findings and hints are badges on the node their anchor falls in.
3. **Step.** "Next" (`→`) moves to the next changed stop. The lower half shows the change at this step (the hunks inside the symbol, from the diff API) and, beside it, what the review says about it: intent and risk hints, findings with their severity and a link to open each in the Findings tab, questions. "Open in diff" puts the centre pane on the same lines.
4. **Branch.** A step with several changed callees shows them as siblings, and "Next" follows the highest-risk one first (ANA-2's order). A breadcrumb shows where the tour is and lets the reader jump back.
5. **Cross-cutting.** A step into a wrapper (`CommonFetchers.sync`) is a single node "affects every GraphQL field it wraps (571)" from GRF-2, never expanded into 571 paths.
6. **Finish.** The last step of the last story offers the review summary and verdict, so the tour ends with the conclusion.

Keyboard: `→`/`←` step, `↑`/`↓` story, `Enter` open in diff, `Escape` back to the workspace.

## 4. Mapping the review onto the graph

The user asked for "fixes, features and mistakes" on the graph:

| On the graph | Source |
|---|---|
| Feature (what the PR intends) | `INTENT` and `USE_CASE` hints (agent), the PR title and Linear issue as untrusted text |
| Fix (what the PR repairs) | not modelled today. Option: a new hint kind `FIX` the agent submits, or the review Summary's own words. Open question Q2 |
| Mistake | findings, by severity, with status (Open, Fixed, Regressed) |
| Risk to check | `RISK`, `QUESTION`, `TEST_GAP` hints and ANA-3 signals |

Placement: a finding or hint goes on the node whose symbol range contains its primary anchor at the head. No anchor, or an anchor outside every node, lists it under the story's "Elsewhere" line, never dropped.

## 5. How it folds into M4

- **ANA-2** (plan): add *stories* to `Plan`: for each entry point reached by a changed symbol, the ordered changed symbols on its shortest paths, plus the "not on any path" group. Computed from the impact it already builds, no new graph queries. Contract: `Plan.stories` [{`entryPoint`, `steps` [symbol ids in order], `units` [unit ids], `risk`}]. Additive to the `plan` MCP output and `/api/prs/{n}/units`.
- **GRF-2:** nothing new: cross-cutting answers and the path sample are what the map needs.
- **UI-5** (Flow): build `FlowPanel` so it can render a single path vertically with collapsed runs and badges, as well as the free graph. The Explain map is a mode of the same component.
- **UI-8** (Plan): add the story list as a second view of the Plan panel, since stories and units are two orderings of the same data.
- **New UI-9 (Explain)** after UI-5 and UI-8: the tab, the stepper, the step view, keyboard, and the hint placement model. About size M.
- **Agent:** an optional addendum line asking the agent to attach `INTENT` hints to the entry point's unit. No skill change.

## 6. Open questions for the user

- **Q1.** Name stories by entry point (deterministic, sometimes cryptic) or by the agent's intent hint when it has one (readable, agent-written, marked)? Recommendation: the entry point name, with the intent hint as a subtitle.
- **Q2.** "Fixes": add a `FIX` hint kind, or leave fixes to the Summary text?
- **Q3.** Should Explain be the PR page's default view for PRs above a size (for example more than 10 changed symbols), or always opt-in?
- **Q4.** Non-Java changes (frontend, config, migrations) have no call graph yet (DESIGN §9.7). Show them as one "Not on any path" story per layer, or wait for the TypeScript index?

## Decisions (user, 2026-12-11)

- **Q1:** stories are named by their entry point, with the agent's intent hint as a subtitle, marked as agent-written.
- **Q3:** Explain is always opt-in, one click from the PR page. The diff stays the default view.
- **Q4:** non-Java changes appear as one "Not on any path" story per layer (frontend, config, migrations and so on), marked as not traced.
- **Q2:** a new `FIX` hint kind: the agent submits it anchored to the code that repairs something, as with `INTENT`, so fixes sit on their node. An additive MCP contract change (`submit_hint` kind `fix`), no skill change.
- **Interaction:** approved as in §3 (the right pane becomes Explain, stories on the left, a stepper with the change and the review side by side). Build: ANA-2 adds `Plan.stories`, then a UI-9 Explain package on UI-5's Flow view.

## 7. Impacted flows as a call tree, with agent explanations (user, 2026-12-11)

The user's addition: the heart of Explain is knowing the impacted flows. Each story gets a **call tree view** beside the map, and the reader can jump freely between three synced places.

**Call tree.** An indented tree, like an IDE's call hierarchy: the entry point at the root, then the calls down to each changed symbol. Changed nodes are marked by change kind, with finding and hint badges. Unchanged runs are folded ("3 calls"), and cross-cutting wrappers are one node. Each node can be expanded to callees the story didn't need, read from the code API on demand.

**Three-way sync.** Selecting a tree node puts the centre pane on that symbol: the diff hunks if it changed, the head code if not. Moving the cursor or selection in the diff or code view highlights the enclosing symbol in the tree and on the map. Stepping (`→`) moves all three together. The URL holds the story and node, so a link reopens the same place.

**Where the tree comes from:**
1. **Overlay flows, when the module has them and they are fresh.** The user's curated flows are the best source: they name the flow and keep the paths that matter. Stale entries (their `sourceHash` or overlay commit is behind the head) are shown, marked stale, and checked against the index. Steps the index can't confirm are dashed.
2. **The index graph otherwise.** The shortest paths from ANA-2's stories, with by-name edges dashed as in UI-5.
3. **Both, merged, when both exist:** overlay paths first, then index paths the overlay doesn't cover, marked "not in the overlay". This marks where the overlay may need a new flow (an OVL-2 proposal).

**Agent explanation of the stages.** An optional, agent-written explanation for each story: one short paragraph for the flow, then one or two sentences per stage saying what it does in this flow and what the PR changes there. It is shown beside the tree and in the step view, marked as agent-written, with each claim linked to its node.
- **When it runs:** on demand, through "Explain this flow" on a story, or for all stories at once. Never automatically, since it costs money.
- **What it costs:** the user's model at medium effort, capped at $1 per story by default and set in settings. The cost is recorded like other jobs.
- **What the agent receives:** the agent gets the tree (symbol ids, signatures, the changed hunks inside the story's symbols), the overlay entries for those symbols, and the review's findings and hints on the story. It gets the same read-only, finding-scoped navigation tools as THR-3 (callers, definition, read a symbol), and no shell, clone or writes.
- **How it answers:** it submits structured output (`flow_summary`, then `stage_notes` keyed by symbol id) through one MCP tool. Notes for symbols outside the tree are dropped and counted.
- **Where it's kept:** stored per story and head commit. A new head marks it out of date, and it isn't regenerated without a click.
- **Untrusted input:** the explanation is untrusted text, rendered as text. It never changes findings, and the agent can't propose edits from here.

**How it folds in:**
- **ANA-2:** `Plan.stories` gains `source` (`overlay`, `index`, `both`) and the per-step tree with each edge's provenance.
- **The overlay note:** flows need to be stored as symbol-id paths from an entry point, so the tree can be built without guessing.
- **UI-5:** the Flow graph exposes selection by symbol id and a "reveal" call, so the tree and the diff can drive it.
- **UI-9 (Explain):** the call tree, the three-way sync and the explanation panel.
- **New AI-9 (explain job):** the job, the tool, storage, the cap and the API (`POST /api/prs/{n}/stories/{id}/explain`, `GET` its result). It needs THR-3's scoped tools. Size M.

### 7.1 Decisions on the explanation (user, 2026-12-11)

- **Scope and trigger:** it runs for the whole PR, only when the user asks. It is never automatic.
- **Model and cap:** medium effort by default, with a $5 default cap per run. The cap and effort are changeable in settings.
- **Out of date:** a new push marks the explanation out of date, and so does a change of the overlay commit for any module the stories touch. The page shows which of the two it was, and the user regenerates it with a click.
- **Agent tools:** like finding threads, the agent may only read. It can look up callers, definitions and symbol text in Skeptic's index for this PR. It has no shell, no clone, no file writes, no GitHub, and no way to change findings or the overlay. Its only output is the explanation.
