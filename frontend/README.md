# Skeptic Frontend

React SPA for the Skeptic PR review tool. Built with Vite, React 19, TypeScript and TanStack Router.

## Commands

```bash
yarn install          # Install dependencies
yarn dev              # Start dev server with backend proxy
yarn dev:mock         # Start dev server with MSW mocks (no backend needed)
yarn build            # Build for production
yarn lint             # Run oxlint
yarn prettier         # Check formatting
yarn format           # Fix formatting
yarn ts-lint          # TypeScript type checking
yarn test             # Run tests
yarn test:watch       # Run tests in watch mode
yarn generate:api     # Generate API types from OpenAPI spec
yarn lint:openapi     # Lint the OpenAPI spec
```

## Project Structure

```
src/
  api/            API client and generated types
    client.ts     Configured openapi-fetch client with the session token header
    schema.d.ts   Generated from ../contracts/openapi.yaml (gitignored)
  features/       Feature modules, each with an index.ts of what it offers
    code/         The code screen: Monaco with code navigation, the symbol panel, the trail
    diff/         The stacked light diffs, the focused Monaco diff, finding zones, lazy mounting
    draft/        The Review tab (UX §5): the GitHub review draft, the CodeMirror Markdown editor, the pre-post check
    edits/        Human edits of findings, the pending-edits bar and its export (`e`)
    findings/     `FindingsList`, the findings grouped by severity: a row slot (`renderRowEnd`), Enter to open
    flags/        Feature flag hook and component
    history/      A finding's timeline and the PR's Activity tab (THR §5-7): events by actor with field diffs,
                  paging, filters, and rollback through inverse pending edits with a preview
    jobs/         The queue, the jobs list and page, the live trace, the review and carry-forward dialogs
    rereview/     The PR page with re-reviews (UX §3, §4): the freshness bar, "Since review" and Agent tabs
    review/       Shared review pieces: `markdown/` holds SafeMarkdown and the parser the pre-post check reads
    thread/       A finding's conversation with the agent (THR §1-3, §9): the opened finding, its thread, the
                  composer with Send and Note, proposal cards to accept or reject, the rows' thread marks
    workspace/    The PR workspace (UX §1.1): header, three synced panes, the lazy repository tree, URL state
  mocks/          MSW mock handlers: what the app sends, no more
    handlers.ts   Collects all handlers
    meta.ts       /api/meta, with the review settings the app serves
    browser.ts    Browser worker setup
  monaco/         Monaco editor setup
    setup.ts      Configures loader and workers
    theme.ts      skeptic-light and skeptic-dark, switched with the app
  routes/         File-based routes (TanStack Router)
    __root.tsx    The app shell: header, navigation, global shortcuts
    index.tsx     The queue
    jobs.tsx      The jobs list, `jobs.$id.tsx` one job
    prs.$number.tsx  The PR page: the workspace with re-reviews and the draft, keyed by PR
    code.$sha.$.tsx  The code screen
    dev/monaco.tsx   Monaco test route
  styles/         tokens.css, base.css, shell.css, legacy.css (see Styling)
  ui/             Shared primitives (see Styling)
```

**The pre-post check** (`features/draft/check.ts`) reads the mdast that `parseMarkdown` builds, the same CommonMark and
GFM tree the preview renders: code, raw HTML, links, images and definitions are its nodes, mentions, bare URLs and a
stray `<` are found in text nodes after character references are decoded, and invisible characters
(`review/markdown/text.ts`, `INVISIBLE_SOURCE`) are flagged everywhere and shown as markers in the editor and every
SafeMarkdown preview. "Copy all as one comment" also checks the headings it adds.

## Styling

Plain CSS on custom properties (UX §1-2). No CSS-in-JS, no framework. `main.tsx` imports `styles/tokens.css`,
`styles/base.css`, `styles/shell.css`, `styles/legacy.css` and `ui/ui.css`, and each feature imports its own CSS file.

**Rules**

- **No raw colours.** Components use the semantic tokens below, never hex, `rgb()` or named colours.
  `styles/no-raw-colours.test.ts` checks `src/ui`, `src/styles` and the diff and code CSS.
- **No inline styles except computed geometry** (pane widths, virtual-list offsets), set as CSS variables or style
  properties from script. Everything else is a class.
- Spacing, type sizes, rows and radii come from the scales, nothing off-scale.
- Colour carries meaning only: severity, freshness, verdict, additions and deletions, agent versus human.

**Tokens** (`styles/tokens.css`, the colours also in `styles/tokens.ts` for Monaco, kept equal by a test)

| Group                        | Tokens                                                                                                                                                                   |
| ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Surfaces                     | `--sk-bg`, `--sk-bg-subtle`, `--sk-bg-inset`, `--sk-bg-hover`, `--sk-overlay-bg`, `--sk-backdrop`, `--sk-shadow`                                                         |
| Text                         | `--sk-fg`, `--sk-fg-muted`, `--sk-fg-on-emphasis` (on `--sk-accent-emphasis`)                                                                                            |
| Borders                      | `--sk-border`, `--sk-border-muted`, `--sk-focus`                                                                                                                         |
| Meaning, each with `-subtle` | `--sk-accent`, `--sk-success`, `--sk-attention`, `--sk-severe`, `--sk-danger`, `--sk-done` (the agent), plus `--sk-accent-emphasis`                                      |
| Diff                         | `--sk-diff-add-bg`, `--sk-diff-add-num`, `--sk-diff-del-bg`, `--sk-diff-del-num`                                                                                         |
| Tooltip                      | `--sk-tooltip-bg`, `--sk-tooltip-fg`                                                                                                                                     |
| Fonts                        | `--sk-font-ui`, `--sk-font-mono` (system stacks, nothing downloaded)                                                                                                     |
| Type                         | `--sk-text-meta` 12, `--sk-text-code` 12, `--sk-text-ui` 13, `--sk-text-prose` 14, `--sk-text-title` 16, `--sk-text-page` 20, `--sk-leading` 20, `--sk-leading-prose` 22 |
| Spacing                      | `--sk-space-0` to `--sk-space-6`: 2, 4, 8, 12, 16, 24, 32                                                                                                                |
| Rows                         | `--sk-row-tree` 24, `--sk-row` 32, `--sk-row-toolbar` 36, `--sk-row-header` 44, `--sk-control` 28, `--sk-control-sm` 24                                                  |
| Radius                       | `--sk-radius` 6, `--sk-radius-chip` 4, `--sk-radius-pill` 999                                                                                                            |

Severity: Blocker `danger`, Warning `attention`, Suggestion `accent`, Nit `fg-muted`. Text tokens meet WCAG AA on
`--sk-bg` and `--sk-bg-subtle` in both themes (`styles/tokens.test.ts`).

**Theme** (`ui/theme.ts`)

- System (the default), Light or Dark, stored in `localStorage` under `skeptic.theme`. A storage that throws means
  System on read and a choice kept for the page on write.
- `public/theme-boot.js`, a classic external script in `index.html`'s head before the stylesheet, sets
  `<html data-theme="light|dark">` from the stored choice or `prefers-color-scheme` before the first paint (UX6-8). It
  blocks rendering and the CSP allows it, where Vite's module entry is deferred. Keep its key and values equal to
  `ui/theme.ts`, and keep it tiny. `e2e/theme.spec.ts` checks the first frame with the entry held back.
- `renderApp` (`ui/bootstrap.tsx`) then sets the same `data-theme` and `data-theme-choice` before the first render.
  Under System the attribute follows system changes.
- The header's menu and `⇧D` switch it. `onThemeChange` and `useTheme` let code follow it: Monaco does
  (`monaco/theme.ts`, one global `setTheme`), and React Flow's `colorMode` should.
- `styles/legacy.css` maps the light-only inline colours of screens not yet restyled to tokens. UX-7 and UX-8 delete
  its rules as they restyle.

**`src/ui` catalogue** (import from `src/ui`, never from Radix or Octicons directly)

| Component                                                                    | Use                                                                                                                         |
| ---------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| `Icon`                                                                       | Octicons by name (`IconName`), `aria-hidden` unless `label` is given. Add new names in `Icon.tsx`                           |
| `Tooltip`, `TooltipProvider`                                                 | Radix, text only, 400 ms on hover, at once on focus, Escape closes. The shell provides the provider                         |
| `Button`, `IconButton`                                                       | `default`, `primary`, `danger`, `invisible`, sizes `md` 28 and `sm` 24. `IconButton` requires `label`, its name and tooltip |
| `SplitButton`                                                                | A primary action and a Radix menu (`modal={false}`) of the others                                                           |
| `Badge`, `FreshnessBadge`, `VerdictBadge`, `JobStatusBadge`, `SeverityBadge` | States of UX §1.4. A `tooltip` makes a badge focusable                                                                      |
| `CountChips`                                                                 | `B1 W3 S2` chips, zero counts hidden, `total` for tight cells                                                               |
| `SkepticMark`, `HumanMark`, `EditedMark`, `OriginMark`, `authorshipOf`       | Who wrote an item (UX §1.5)                                                                                                 |
| `Sha`                                                                        | 7 characters, full SHA in the tooltip, linked when `githubUrl` is given                                                     |
| `ExternalLink`, `commitUrl`, `pullUrl`, `useGithubUrl`                       | `https` only, new tab, `noopener noreferrer`, URL in the tooltip                                                            |
| `RelativeTime`                                                               | "2h ago" with the absolute time in its tooltip                                                                              |
| `Dialog`                                                                     | The native `<dialog>` with `showModal()`                                                                                    |
| `Tabs`                                                                       | WAI-ARIA tabs, controlled or not                                                                                            |
| `Kbd`                                                                        | Keys as pressed, `g q` or `shift+d`                                                                                         |
| `EmptyState`                                                                 | Says why it is empty and what to do                                                                                         |
| `PrJump`, `ThemeMenu`, `ShortcutHelp`                                        | The header's PR input, theme menu and `?` dialog                                                                            |

**Shortcuts** (`ui/shortcuts.ts`)

`useShortcut(keys, handler, { scope, description })` registers while mounted. Keys are steps separated by spaces
(`g q`), each a key with modifiers (`shift+d`, `meta+enter`, `?`, `/`, `escape`). A key may be taken once per scope
and never over a global one, so a conflict throws and the screen's test catches it. Keys typed in inputs, text
areas, editable content, Monaco, CodeMirror and open menus are ignored, Escape excepted, and none run while a modal
dialog is open. `?` lists every registered shortcut. Global: `?`, `g q`, `g j`, `/`, `⇧D`. PR page: `j`, `k`, `n`,
`p` (they replace the URL, so Back leaves the page), `v`, `t`, `[`, `]`, `1` to `6` for the right-pane tabs, `r`, `e`.

## Adding Features

Each feature lives under `src/features/<name>/`. Use file-based routing - add route files under `src/routes/` and TanStack Router will pick them up automatically.

## Adding Mocks

1. Create a new file under `src/mocks/<feature>.ts` with your MSW handlers
2. Import and add the handlers to `src/mocks/handlers.ts`

The mocks are used in tests automatically and in `yarn dev:mock` for development without a backend.

## API Types

API types are generated from `../contracts/openapi.yaml` by `openapi-typescript`. The generated file `src/api/schema.d.ts` is gitignored and regenerated as part of `build`, `ts-lint` and `test` scripts.

The API client in `src/api/client.ts` automatically adds the `X-Skeptic: 1` header to all non-GET requests as required by the backend.

## CSP Compliance

The build produces no inline scripts or styles. The app works under the policy in `../contracts/csp.txt`.
Every spec that asserts CSP collects violations in Node through `e2e/violations.ts`, so a navigation never resets
them, and runs with no retries. `e2e/theme.spec.ts` (every screen in both themes) and `e2e/rereview.spec.ts` hold the
negative controls.
