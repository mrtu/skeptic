---
id: UX-8
milestone: UX
depends: [UX-6, UX-3]
module: frontend
owns:
  - "frontend/src/features/workspace/**"
  - "frontend/src/features/diff/**"
  - "frontend/src/features/review/**"
  - "frontend/src/features/code/**"
  - "frontend/src/features/edits/**"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/routes/-prs.$number.test.tsx"
  - "frontend/src/routes/code.$sha.$.tsx"
  - "frontend/src/routes/-code.$sha.$.test.tsx"
  - "frontend/src/mocks/diff.ts"
  - "frontend/src/mocks/findings.ts"
  - "frontend/src/mocks/code.ts"
  - "frontend/src/mocks/edits.ts"
  - "frontend/src/mocks/tree.ts"
  - "frontend/e2e/diff*.spec.ts"
  - "frontend/e2e/code*.spec.ts"
  - "frontend/e2e/workspace*.spec.ts"
  - "frontend/e2e/csp.test.ts"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/code/CodeIntelController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/code/CodeIntelApiTest.java"
  - "frontend/src/styles/legacy.css"
sec: true
status: ready
---

**Goal:** the PR workspace and code screen in the new design (UX §1.1 PR workspace and Code, §1.4-1.7, P2, P5, P7, P8, P9, P10): a one-line header with badges, three resizable panes kept in sync, a lazy repository tree with the PR's files placed in it, and a findings pane that marks what the agent wrote. Review, hint and thread text is untrusted, so it is security-sensitive.

**Read:** `docs/UX.md` §1, §2 and §6, DESIGN §11.2-11.4, IMPLEMENTATION §2-5 and §8, `frontend/README.md` (with UX-6's sections), `contracts/openapi.yaml` (`PrDetail`, `ReviewStatus`, `ChangedFile`, `Finding`, `Hint`, `ReviewThread`, `/api/code/{sha}/tree`, `TreeListing`, `Meta.githubUrl`), `features/diff` (S2's stacked diff with the focused Monaco editor), `features/review`, `features/code`, `features/edits`, `e2e/csp.test.ts`, `CLAUDE.md`.

**Consumes (do not edit):** `src/ui`, `src/styles`, `src/monaco`, the contract and generated types, `features/flags`, `features/jobs` (UX-7 runs in parallel and owns it).

**Deliver:**
- **From UX-6:** build every screen from `src/ui` (`Icon`, `Tooltip`, `Button`, `IconButton`, `Badge`, `FreshnessBadge`, `VerdictBadge`, `JobStatusBadge`, `SeverityBadge`, `CountChips`, `SkepticMark`, `HumanMark`, `OriginMark`, `Sha`, `ExternalLink`, `RelativeTime`, `Dialog`, `Tabs`, `Kbd`, `EmptyState`, `useShortcut`), with no inline colours. For the PR workspace and code screen, and the shortcuts `n`, `p`, `v`, `[`, `]` on the PR page: replace the inline styles and delete the matching rules from `styles/legacy.css` (UX-7 and UX-8 each remove only their own screens' rules: whoever merges second resolves the file).
- **From FIX-23:** `CodeIntelController.entryPaths` stops repeating the coverage notes at the end of `emptyReasons` (they are in `coverageNotes`). The PR body renders through `SafeMarkdown html="drop"`, not plain text.
- **Workspace state** (`features/workspace`): `file`, `line`, `finding` and `tab` in the route's search params (TanStack Router validated search), so back, forward and links work. Pane widths per browser in `localStorage` (wrapped).
- **Layout:** the header line of UX §1.1 (title, author, base and head branches, head `Sha`, freshness and verdict badges, findings chips, cost, an actions slot that UX-9 and UX-10 fill), and three panes with drag handles in the given ranges, `[` and `]` to collapse.
- **Lazy tree** (P5): `/api/code/{sha}/tree` at the head, a folder loaded on expand and its children dropped from the cache when collapsed for a minute. Folders on the path to a changed file open by default, changed files with change dot, findings count and viewed state, deleted files shown at their old place. "Changed only" toggle. Keyboard navigation (arrows, Enter) per the WAI-ARIA tree pattern. A file the PR does not change opens read-only in the centre pane (`/api/code/{sha}/file`) with a "not changed in this PR" bar and Back to diff.
- **Pane sync** (P9), exactly the rules of UX §1.1: tree click scrolls and focuses the diff, scrolling the diff selects the topmost visible file in the tree without fighting the user, a finding or hint click scrolls to its anchor, expands context, opens the zone and flashes the lines, and focusing a zone selects the item in the right pane. A finding with no anchor in this diff says so.
- **Right pane:** `Tabs` with Findings (severity groups with counts, ID and status as separate elements, Skeptic or human mark per origin and edit state, hints and threads below) and Symbol (UI-4's panel). The finding panel and actions keep their behaviour.
- **Restyle** the diff, finding zones, the edits bar and forms, and the code screen (tree on the left, file, symbol panel, trail) with tokens and `src/ui`. No inline styles in owned files except computed geometry.
- **Shortcuts:** `j`/`k`, `n`/`p`, `v`, `t`, `[`/`]`, `1`-`4` through UX-6's registry, inactive inside editors.
- Keep `e2e/csp.test.ts` passing on the new DOM (update its selectors only).

**Acceptance:**
- Vitest with MSW: tree lazy loading, changed files and their ancestors open, deleted file placed, "Changed only", tree keyboard navigation, the unchanged-file view, each pane-sync rule (scroll selects without scrolling the tree when visible), the URL round trip for `file` and `finding`, marks per origin and edit, header badges for each freshness state.
- Hostile finding, hint, thread and path text inert (HTML, `javascript:` links, remote images, bidi characters).
- Playwright on the production build in both themes: open `/prs/18287`, expand a folder lazily, click a file, scroll the diff and see the tree follow, click a finding and land on its lines, open an unchanged file, no CSP violations.

**Checks:** `bin/check`, `cd frontend && yarn e2e`, `bin/check-ownership UX-8`.

**Report:** what was built, deviations, contract change requests, follow-ups.
