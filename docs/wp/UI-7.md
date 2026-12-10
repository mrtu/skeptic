---
id: UI-7
milestone: M4
depends: [FND-5, UI-2, FIX-23, UX-10]
module: frontend
owns:
  - "frontend/src/features/overlay/**"
  - "frontend/src/routes/overlay*.tsx"
  - "frontend/src/routes/-overlay*.test.tsx"
  - "frontend/src/routes/__root.tsx"
  - "frontend/src/mocks/overlay.ts"
sec: true
status: ready
---

**Goal:** the Overlay screen (DESIGN §11.1): pending overlay proposals with their validation results, and the user's decisions on them: approve, edit, reject, and replace for a flow whose question already exists.

**UX round (UX §7):** waits for UX-10, since it shares `frontend/src` and `__root.tsx`. Build on the tokens and the `src/ui` primitives.

**Read:** DESIGN §1.5, §10 (what each kind validates, approval, the dirty-tree case), §11.1, §11.4, §14, IMPLEMENTATION §2-5 and §8, `frontend/README.md`, `contracts/openapi.yaml` (`/api/overlay/*`, `Proposal`, `ProposalStatus`, `POST /api/jobs`), `contracts/mcp-tools.json` (the `overlay_*` inputs, which are `Proposal.payload`), `features/review/markdown`, `CLAUDE.md`. FIX-23 owns `frontend/src/**` until it merges: start after it.

**Consumes (do not edit):** `contracts/openapi.yaml` and the generated types, `features/flags`, `features/edits` session-token helpers, `features/jobs` labels.

**Before you start:** the coordinator registers an empty `src/mocks/overlay.ts` in `src/mocks/handlers.ts`. If it is missing, ask.

**Deliver:**
- A `/overlay` route, linked from the root nav (the only change to `__root.tsx`), behind the `overlay` feature flag.
- A list filtered by status (`proposed` first), each proposal showing kind, module, the job and PR it came from, and its payload per kind: a finding's summary and evidence, a learn's question and files, a flow's question and steps, a flag's symbol with the contract text next to the evidence (DESIGN §10).
- Validation: `ok` or the errors, as text. Approve is disabled while validation is not `ok`.
- Edit (question, note or text, within the contract's lengths), reject with an optional reason, approve. A flow that duplicates an existing question shows both and offers "replace" (`/replace`) only as an explicit choice.
- After approve: the overlay-apply job it started, with its outcome. When the job reports a dirty tree (applied to the checkout only), a "Push and commit" button that enqueues `OVERLAY_APPLY` with `{"pushOnly": true}` through `POST /api/jobs`.
- 409 and 400 answers shown with the problem's text. Every mutating call carries the session token.
- All overlay and agent text is untrusted: plain text, or sanitised Markdown with raw HTML off where it is prose. Links show their target and open on click only.

**Acceptance:**
- Vitest with MSW: each kind renders, approve disabled on failed validation, edit then approve, reject with a reason, the replace flow, a 409 on approve, the push-later button and its job.
- Hostile payloads (HTML, `javascript:` links, a remote image, very long text, control characters) render inert.

**Checks:** `bin/check`, `bin/check-ownership UI-7`.
