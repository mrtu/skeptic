---
id: FIX-36
milestone: UX
depends: [FIX-35]
module: frontend
owns:
  - "frontend/src/features/review/components/FindingPanel.tsx"
  - "frontend/src/features/review/components/FindingPanel.test.tsx"
  - "frontend/src/features/review/components/finding.css"
  - "frontend/src/features/thread/FindingDetail.tsx"
  - "frontend/src/features/thread/FindingDetail.test.tsx"
  - "frontend/e2e/finding-flow*.spec.ts"
sec: false
status: blocked
---

**Goal:** a finding's Flow steps jump to their code. The user asked on 2026-12-11, on PR 18381. Today the anchors under "Where" are buttons (`onAnchor`), but the Flow steps (`FindingPanel.tsx:94-115`) are plain text: path, line and note, with no action.

**Deliver (each with a test that fails without it):**
- **A step with a path is a button.** It behaves like an anchor:
  - When the file is in the PR's diff and the line is a head line in a hunk, it reveals those lines in the diff, using the same workspace jump and reveal as anchors and FIX-35's reveal by lines.
  - Otherwise it opens the code screen at the PR's head on that file and line, which is the existing `/code/{sha}/{path}?line=` route.
- **A step with a `symbol` but no path** opens the symbol (definition) through the code API, when the index answers. Otherwise it is plain text with a tooltip saying why.
- **Keyboard:** Tab reaches each step, and Enter activates it. The focus outline is visible in both themes.
- **Display:** the step's note stays as untrusted text (`revealBidi`). The path and line shown are unchanged. A computed step keeps its badge.
- **e2e:** on a mock PR, clicking a step in a changed file lands on its lines in the diff, and clicking a step in an unchanged file opens the code screen at its line. Both themes, zero CSP violations.

**Read:** `CLAUDE.md`, `frontend/src/features/review/components/FindingPanel.tsx` (anchors and `onAnchor`), `features/thread/FindingDetail.tsx` (how `onAnchor` is wired), `features/workspace` (`useWorkspaceJump`, the reveal), `features/code` (the code screen route), and `docs/UX.md`.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-36`.

**On hold (user, 2026-12-11):** the user asked for one code locator and typed annotations (`docs/design/code-refs-and-annotations.md`, in progress). FIX-36 becomes the first consumer of that design instead of another one-off.
