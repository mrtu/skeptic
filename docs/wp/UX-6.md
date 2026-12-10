---
id: UX-6
milestone: UX
depends: [FIX-23]
module: frontend
owns:
  - "frontend/src/styles/**"
  - "frontend/src/ui/**"
  - "frontend/src/routes/__root.tsx"
  - "frontend/src/routes/-root*.test.tsx"
  - "frontend/src/main.tsx"
  - "frontend/src/monaco/**"
  - "frontend/src/features/diff/diff.css"
  - "frontend/src/features/code/code.css"
  - "frontend/index.html"
  - "frontend/public/favicon.svg"
  - "frontend/package.json"
  - "frontend/yarn.lock"
  - "frontend/README.md"
  - "frontend/e2e/theme*.spec.ts"
sec: false
status: ready
---

**Goal:** the visual foundation every later UX package builds on (UX §1.2-1.7, §2.2-2.3, P2, P3, P6, P11): design tokens for light and dark, a theme switch, global base styles, the compact app shell, an icon set, an accessible tooltip, badges, the Skeptic mark, an external link component, and the keyboard shortcut registry. Existing screens switch to the tokens, so dark mode works everywhere from this package on.

**Read:** `docs/UX.md` (all of §1 and §2), DESIGN §11, §11.4 (the CSP), IMPLEMENTATION §2-5 and §8, `frontend/README.md`, `contracts/csp.txt`, `frontend/e2e/csp.test.ts` and `server.mjs` (how the CSP is served and checked), `features/diff/diff.css` and `features/code/code.css` (today's hard-coded colours), `monaco/setup.ts`, `CLAUDE.md`. FIX-23 owns `frontend/src/**` until it merges: start after it.

**Consumes (do not edit):** feature folders other than the two CSS files, the contract and generated types, `features/flags`.

**Coordinator grants:** add `@primer/octicons-react`, `@radix-ui/react-tooltip` and `@radix-ui/react-dropdown-menu` (exact versions at least two weeks old) to `frontend/package.json` and `yarn.lock`, nothing else there.

**Deliver:**
- **Tokens** (`src/styles/tokens.css`): every token in UX §1.3, the spacing, type, radius and row scales of §1.2, under `:root` (light), `@media (prefers-color-scheme: dark)` and `:root[data-theme=light|dark]`. `base.css`: box sizing, body font and size, links, focus ring, scrollbars, tables, `tabular-nums`, reduced motion.
- **Theme:** `src/ui/theme.ts` with System, Light and Dark, stored in `localStorage` (wrapped in try and catch, System when unavailable), applied to `<html data-theme>` by `main.tsx` before the first render. No inline script. Monaco themes `skeptic-light` and `skeptic-dark` defined from the same values in `src/monaco/theme.ts` and switched globally with the app theme.
- **Shell** (`__root.tsx`): a 44 px header with the mark, Queue and Jobs links, the PR input slot, the theme toggle and the shortcut help button. The Monaco test route leaves the nav (still reachable by URL in dev builds).
- **`src/ui` primitives**, each with an `index.ts` export and Vitest tests: `Icon` (Octicons by name, `aria-hidden` unless labelled), `Tooltip` (Radix, the rules of UX §1.6: 400 ms delay, instant on focus, Escape, text only), `IconButton` (requires a label that becomes its tooltip), `Badge` and `CountChips` (severity, freshness, verdict and job status variants per UX §1.4), `SkepticMark` and `HumanMark` (§1.5, inline SVG from React, `role="img"`, accessible names, origin to mark helper), `Sha` (7 characters, monospace, full SHA in the tooltip, linked through `ExternalLink` when a GitHub URL is known), `ExternalLink` (UX §6: `https` only, `target="_blank" rel="noopener noreferrer"`, icon, full URL in the tooltip), `RelativeTime`, `SplitButton` (Radix menu, `modal={false}`), `Dialog` (native `<dialog>`), `Tabs` (WAI-ARIA), `Kbd`, `EmptyState`.
- **Shortcuts:** `useShortcut(keys, handler, scope)` and a registry, ignored while focus is in an input, textarea, contenteditable or a Monaco or CodeMirror editor (Escape excepted), sequences such as `g q`, and `?` opening a help dialog listing every registered shortcut. The global ones from UX §1.7.
- **Favicon:** the mark as `public/favicon.svg`.
- **Migration:** `diff.css` and `code.css` use tokens only (no hex values left), the diff's added and removed colours from the diff tokens. Nothing else in feature folders changes: later packages restyle their screens.
- README: the token list, the theme rules, the `src/ui` catalogue, "no raw colours, no inline styles except computed geometry".

**Acceptance:**
- Vitest: theme choice persists and falls back when storage throws, `data-theme` set before render, every primitive renders with its accessible name, `IconButton` without a label fails type checking, tooltip opens on focus and closes on Escape, the shortcut registry rejects a duplicate key in the same scope and ignores keys typed in inputs, `ExternalLink` refuses a non-`https` URL, `SkepticMark` picks the right mark per origin and edit state.
- A contrast test parsing `tokens.css`: text tokens at least 4.5:1 on `--sk-bg` and `--sk-bg-subtle` in both themes.
- A grep test: no hex colour in `diff.css`, `code.css` or `src/ui`.
- **Playwright `e2e/theme.spec.ts` on the production build** (mock mode, CSP header from `contracts/csp.txt`): for Light and Dark, both through `emulateMedia({ colorScheme })` and through the toggle, visit `/`, `/jobs`, a job, `/prs/18287` (open a finding) and a code screen. Assert zero `securitypolicyviolation` events, `<html data-theme>` matches, the body background equals the theme's `--sk-bg`, and the Monaco editor background follows the theme.
- `bin/check` green, bundle size reported before and after.

**Checks:** `bin/check`, `cd frontend && yarn e2e`, `bin/check-ownership UX-6`.

**Report:** what was built, deviations, contract change requests, follow-ups, bundle size change.
