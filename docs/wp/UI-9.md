---
id: UI-9
milestone: M4
depends: [UI-5, UI-8, ANA-2, AI-9, REF-3, REF-4]
module: frontend
owns:
  - "frontend/src/features/explain/**"
  - "frontend/src/mocks/explain.ts"
  - "frontend/src/mocks/handlers.ts"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/routes/-prs.$number.test.tsx"
  - "frontend/src/features/workspace/search.ts"
  - "frontend/src/features/workspace/search.test.ts"
  - "frontend/e2e/explain*.spec.ts"
sec: false
status: ready
---

**Goal:** the Explain screen. It is built from all of these:
- `docs/design/explain-mode.md`, §3 to §7 and both Decisions sections
- `docs/design/code-refs-and-annotations.md`, §6 (Explain) and its Decisions
- the user's direction: understand a PR through its impacted flows, as a call tree synced with the code and the diff. The explanation, on demand, is read in place as notes on methods and calls, with inline code references.

**The user's decisions in short:**
- Explain is opt-in, one click from the PR page.
- Stories are named by entry point, with the agent's intent as a subtitle marked as the agent's.
- Non-Java changes form one "not on any path" story per layer.
- Fixes, features and mistakes are placed on the nodes.
- The explanation runs only on the user's click, with a $5 default cap, and goes out of date on a push or an overlay change, saying which.

**Read:**
- both design notes in full
- ANA-2's `Plan.stories` (`StoryNode`, edge provenance)
- UI-8's `features/plan` (`CallTree`, `StoryList`, `PlanFocus`)
- UI-5's `FlowPanel` (controlled selection, `reveal`, `storyGraph`)
- AI-9's explain API and mock
- REF-2's `<CodeRefLink>` and resolver
- REF-3's annotation registry: `stage-note` and `graph-note` kinds, the surfaces
- REF-4 and FIX-38's `refs`, `refsDropped` and `edge` on the explanation
- `docs/UX.md`

**Deliver (each with a failing test first):**
- **Explain tab and shortcut:** the right pane becomes Explain as in §3. Stories come from `Plan.stories` on the left, with severity counts and the agent-intent subtitle.
- **Map and call tree:** the call tree (reuse UI-8's `CallTree`) and the story's map (UI-5's `storyGraph`, top to bottom), with folded runs and cross-cutting wrappers as one node.
- **Three-way sync:** selecting a tree node moves the diff (through `<CodeRefLink>` and the resolver) and the map. Moving in the diff highlights the enclosing symbol in the tree and on the map. The URL keeps the story and the node.
- **Stepper:** `→` and `←` step, `↑` and `↓` change story, `Enter` opens the step in the diff, `Escape` goes back. Branches follow the highest risk first, with a breadcrumb.
- **Step view:** the change at the step (its hunks) beside what the review says: findings, hints including `FIX` hints, questions, and graph notes from REF-3's registry for that symbol and its calls.
- **Explanation panel:**
  - "Explain this PR" posts `POST /api/prs/{n}/explain` and confirms the cap first. The state is shown while it runs.
  - The flow summary and stage notes are placed on their nodes, and on call edges when the note has an `edge`.
  - Citations render as `<CodeRefLink>`s, with dropped refs counted.
  - Out of date shows `HEAD_CHANGED` or `OVERLAY_CHANGED` with Regenerate.
  - All agent text is marked as the agent's and rendered as untrusted text.
- **Finish:** the last step offers the review summary and verdict.

**Acceptance:**
- Vitest for the stepper, the sync, placement and the panel states.
- Playwright on the 40-file mock in both themes: open Explain, step through a story, click a node and land in the diff, run an explanation and read a stage note on a call, see an out-of-date explanation, zero CSP violations. The workspace budget is unchanged, with Explain in a lazy chunk.
- Screenshots in light and dark.

**Parallel:** REF-5 runs in parallel on `features/flow`, `features/code`, `features/history` and the timeline. Never edit those. Build on them as they are, and report any hook you need.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership UI-9`.
