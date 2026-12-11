---
id: THR-6
milestone: THR
depends: [THR-5]
module: frontend
owns:
  - "frontend/src/features/thread/**"
  - "frontend/src/features/workspace/components/FindingsPane.tsx"
  - "frontend/src/features/edits/**"
  - "frontend/src/mocks/threads.ts"
  - "frontend/src/mocks/findings.ts"
  - "frontend/e2e/thread*.spec.ts"
sec: true
status: ready
---

**Goal:** talk to the agent on a finding and decide its proposals (`docs/design/finding-threads.md` §1, §2.1, §3, §9): a finding detail view in the Findings tab with the thread, a composer, the running reply live, and proposal cards with accept and reject. Agent text that came from a run over untrusted PR content is rendered and decided on here, so it is security-sensitive. Starts on the contract commit's mocks and merges after THR-5.

**Read:** `docs/design/finding-threads.md` (§1-3, §7, §9), `docs/UX.md` §1 (density, tokens, badges, the Skeptic mark, tooltips, keyboard), DESIGN §11.4, §14, IMPLEMENTATION §2-5 and §8, `frontend/README.md`, `contracts/openapi.yaml` (`Thread`, `ThreadMessage`, `Finding.proposals`, `PendingEdit` origins and states, the problem codes), `features/draft` (`MarkdownEditor`, `check.ts`, `PrePostCheck`), `features/review/markdown` (`SafeMarkdown`, `text.ts`), `features/edits` (`FindingActions`, `PendingEditsBar`, session helpers), `features/jobs` (`LiveTrace`, `useJobEvents`), `CLAUDE.md`.

**Consumes (do not edit):** `src/ui`, `features/review/markdown`, `features/draft` (`MarkdownEditor` and the check rules as exported), `features/jobs` (`useJobEvents`, `LiveTrace`), the contract and generated types.

**Deliver:**

- **`FindingDetail`** (exported from `features/thread`): opened from a finding in `FindingsPane` (click, `Enter`, `o`), back with `Escape` or "All findings". Header: id, title, severity, status, primary anchor as a link into the diff, "at <sha>" when the finding is at an older head, authorship marks. Tabs `Thread`, `Proposals`, `Timeline` with counts. The `Timeline` tab renders a slot that THR-7 fills.
- **Thread:** messages oldest first with `SkepticMark` or `HumanMark`, time, head (`Sha`, dimmed "at <sha>" when not the current head), cost in the tooltip of an agent message, `SYSTEM` messages in muted text. Text through `SafeMarkdown`, invisible and bidi markers shown, attached `context` collapsed as "Attached context (N lines, data)" and rendered as a code block. A full thread says it is read-only.
- **Composer:** `MarkdownEditor` (from UX-10), "+ context" opens a second plain editor for pasted material, `⌘Enter` Send (asks the agent), `⌥⌘Enter` Note (no agent), remaining budget and effort shown, disabled with the reason while a reply runs or on `BUDGET_EXHAUSTED`, `PREFLIGHT_NOT_PASSED`, `THREAD_FULL`. Limits from the contract checked before sending.
- **Running reply:** a placeholder message with turns, elapsed and cost from the job's SSE, a link to the live trace, Cancel. The thread is fetched again when the job ends.
- **Proposals:** a card per proposal under the message that made it and in the Proposals tab: kind, before and after as a field diff (severity chips, text diff, anchors as links), the rationale, evidence anchors, "the finding changed since" when stale with the difference, the pre-post check's flags (HTML, mentions, links with targets, invisible characters) over the proposed text. Accept (a confirmation when stale or when it replaces the user's own pending edit of that kind, naming it), Reject with an optional reason. `REOPEN_NEEDS_NEW_ID` offers "Re-add as a new finding".
- **Edits:** `PendingEditsBar` and `FindingActions` show the origin of each pending edit (yours, accepted from the agent, rollback) and never count proposals. The Findings list shows a thread count and a proposals dot per finding.
- Mocks in `mocks/threads.ts` and `mocks/findings.ts` that send only what the app sends: a thread with every author, a running reply, a stale proposal, each refusal code.

**Acceptance:**

- Vitest: posting with and without asking, every refusal message, a running reply that ends, accept, accept stale with its confirmation, accept that replaces a pending edit, reject with reason, re-add after `REOPEN_NEEDS_NEW_ID`, keyboard paths, the counts on the list.
- Hostile agent text in a reply and in a proposal (HTML, `<!-- -->`, `<img src=https://…>`, `javascript:` link, an `@org/team` mention, a bidi override, a zero-width joiner) is inert, flagged on the proposal card, and loads nothing.
- Playwright on the production build in both themes: open a finding, send a message, see the mocked reply and proposal, accept it, see it in the pending bar. Zero CSP violations collected in Node with a negative control, no request to any origin other than the app.
- Tooltips on every icon-only control, the composer and cards reachable by keyboard.

**Out of scope:** the timeline, the activity tab and rollback (THR-7).

**Checks:** `bin/build-slot bin/check`, `bin/build-slot yarn --cwd frontend e2e`, `bin/check-ownership THR-6`.

**Report:** what was built, deviations, contract change requests, follow-ups, bundle size change.
