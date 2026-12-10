# Skeptic - UX round

The round that follows the user's first look at the installed app (`docs/feedback/2026-12-10-first-look.md`). It covers the polish items P1-P11, the re-review items R1-R4 and local review preparation (L2). Explain mode (L1) and challenge reviews (L3) are designed in `docs/design/explain-mode.md` and `docs/design/challenge-review.md` and fold into M4 or later. Briefs: `docs/wp/UX-1.md` to `docs/wp/UX-10.md`.

Constraints that hold throughout: N2 (Skeptic never writes to GitHub), DESIGN §11.4 (untrusted text is text or sanitised Markdown, never HTML) and the CSP in `contracts/csp.txt`, which this round does not loosen.

## 1. Design direction

**Review first.** Every screen answers "what needs my attention next" before anything else. The diff and the findings are the content, everything else is chrome and stays small. **Compact.** GitHub's density is the reference: 13 px UI text, 12 px code, 24-32 px rows, one-line headers. **Calm.** Colour carries meaning only (severity, freshness, verdict, additions and deletions, agent versus human). Neutral everywhere else.

### 1.1 Layouts

**Queue (`/`).**

```
Skeptic   Queue  Jobs                                   [#18315 or URL  Open]   ◐
──────────────────────────────────────────────────────────────────────────────────────
 Needs review 3 · Stale 2 · Reviewed 5 · All
 PR                                     Status        Verdict        Findings   Last run         Action
 #18315 Save experiments per org  ana · 2d  ● Stale  3 commits  ✕ Changes     B1 W3 S2   2h · $4.10 · 2 runs   [Re-review ▾]
 #18304 Archive flag              rui · 5h  ● Rebased        ✓ Approve      W1         1d · $3.02       [Carry forward ▾]
 #18260 Nightly cleanup           ana · 1w  ○ Not reviewed   -              -          -                [Review ▾]
 #18299 Fix tz parsing            joe · 1h  ◌ Running 12 turns · $1.20                                 [View]
```

- Filter tabs by freshness, counts in each. Rows 32 px.
- **Status** is the freshness badge (§3.2) with a tooltip naming the reviewed head, the current head and the rebase verdict.
- **Verdict** is the last review's verdict (P8). **Findings** are open counts per severity as coloured chips (P7, FIX-23 fixes the data).
- **Last run** answers P1: age, cost, number of runs, a tooltip with model, effort and the job.
- **Action** is a split button whose primary label says what will happen: Review (first run), Re-review, Carry forward (rebase only, no AI), View (running). The menu holds the others and "Review with options..." (model, effort, context, §4.4).

**PR workspace (`/prs/$n`).** One header line, then three panes that fill the viewport.

```
#18315 Save experiments per org  ana  master ← ana/exp-org  a1b2c3d↗  ● Stale (3 new commits)  ✕ Changes  $7.12
                                                         [Re-review ▾] [Prepare GitHub review] [Export 2 edits]
┌ Files ─────────────┬ Diff ─────────────────────────────────────────┬ Findings · Review · Agent · Symbol ┐
│ ▾ polymon          │ ExperimentService.java   +12 −3   ☐ Viewed    │ ✕ 18315-B1  Tenant leak       ◆   │
│   ▾ experiments    │ @@ -201,7 +201,12 @@                          │ ▲ 18315-W1  Missing org scope ◆   │
│     ● Service.java │   ...                                         │ ▲ 18315-W2  Unbounded query  ◆✎  │
│     ○ Dao.java     │ + dao.save(exp);                              │ ● 18315-S1  Name the constant ◆   │
│   ▸ graphql        │ ┌ ◆ 18315-W1 Missing org scope ───────────┐   │ ─ Hints ─────────────────────     │
│ ▸ firewatch        │ │ what · failure · flow ▸ · Accept Void   │   │ ◆ Intent: orgs own experiments    │
│ ▸ opal (lazy)      │ └─────────────────────────────────────────┘   │                                   │
│ [Changed only ☐]   │                                               │                                   │
└────────────────────┴───────────────────────────────────────────────┴───────────────────────────────────┘
```

- **Left, Files (P5):** the repository tree at the head, loaded a folder at a time. Folders on the path to a changed file start open, the rest start closed. Changed files carry a change dot (added, modified, deleted, renamed), a findings count and the viewed state. Deleted files appear where they were. "Changed only" filters to the PR's files. A file the PR does not change opens read-only in the centre pane with a "not changed in this PR" bar and a way back.
- **Centre, Diff:** the existing stacked diff (S2), file headers sticky, finding, hint and thread zones inline.
- **Right, tabs:** Findings (with hints and threads below), Review (the GitHub review draft, §5), Agent (the live or last trace, §4), Symbol (UI-4). M4 adds Plan to the left pane (UI-8) and Flow to the right (UI-5).
- Panes resize with a drag handle (left 180-400 px, right 280-560 px), widths remembered per browser. `[` and `]` collapse the left and right panes.

**Pane sync (P9).** One workspace state in the URL search (`file`, `line`, `finding`, `tab`), so back and forward work and links are shareable:

- A click in the tree scrolls the diff to that file and focuses it.
- Scrolling the diff selects the topmost visible file in the tree (an `IntersectionObserver` on file headers). The tree scrolls only when the selection leaves its view, so it never fights the user.
- A click on a finding or hint scrolls the diff to its primary anchor, expands collapsed context if needed, opens the zone and flashes the lines for 1.5 s. A finding with no anchor in the diff says so instead of jumping.
- Focusing a zone in the diff selects the item in the right pane.

**Jobs (`/jobs`, `/jobs/$id`, P6).** The list gains type icon, PR, status, model and effort, turns, tokens, cost, duration and started, all with tooltips. The detail page has a stage timeline (one bar per stage, its duration, failed stage red), the outcome, the live trace (§4), then permission denials, canary results and replay misses as collapsible sections, each with a count in its summary.

**Code (`/code/$sha/$path`).** The same lazy tree on the left, the file in the centre, the symbol panel on the right, the trail on top. The SHA in the breadcrumb links to GitHub (§6).

### 1.2 Typography, spacing, density

- **Fonts:** system stacks only, so no font download and no CSP change. UI: `-apple-system, BlinkMacSystemFont, "Segoe UI", "Noto Sans", Helvetica, Arial, sans-serif`. Code: `ui-monospace, SFMono-Regular, "SF Mono", Menlo, Consolas, monospace`.
- **Sizes (px):** 12 meta and code, 13 UI default, 14 prose in panels (finding bodies, draft preview), 16 section titles, 20 page title. Line height 20 for 12-13 px, 22 for 14 px.
- **Spacing scale:** 2, 4, 8, 12, 16, 24, 32 (`--sk-space-0` to `--sk-space-6`). Nothing off-scale.
- **Rows:** tree 24, list and table 32, toolbar 36, header 44. Controls 28 high (small buttons 24).
- **Radius:** 6 for cards and buttons, 4 for chips, 999 for counters. Borders 1 px.
- **Numbers** in tables use tabular figures (`font-variant-numeric: tabular-nums`). Times are relative with the absolute time in a tooltip. SHAs show 7 characters, monospace, with the full SHA in the tooltip.

### 1.3 Colour tokens

CSS custom properties on `:root`, GitHub Primer values as the reference. Light by default under `prefers-color-scheme: light`, dark under `dark`, and an explicit choice (System, Light, Dark) sets `data-theme` on `<html>`, which wins. Components use semantic tokens only, never raw colours.

| Token | Light | Dark | Use |
|---|---|---|---|
| `--sk-bg` | `#ffffff` | `#0d1117` | page, diff |
| `--sk-bg-subtle` | `#f6f8fa` | `#151b23` | panes, headers, table heads |
| `--sk-bg-inset` | `#eff2f5` | `#010409` | inputs, code blocks |
| `--sk-fg` | `#1f2328` | `#f0f6fc` | text |
| `--sk-fg-muted` | `#59636e` | `#9198a1` | meta text, icons |
| `--sk-border` | `#d1d9e0` | `#3d444d` | borders |
| `--sk-border-muted` | `#d8dee4` | `#2a313c` | row dividers |
| `--sk-accent` / `-subtle` | `#0969da` / `#ddf4ff` | `#4493f8` / `#388bfd26` | links, focus, selection |
| `--sk-success` / `-subtle` | `#1a7f37` / `#dafbe1` | `#3fb950` / `#2ea04326` | approve, current, additions |
| `--sk-attention` / `-subtle` | `#9a6700` / `#fff8c5` | `#d29922` / `#bb800926` | stale, warnings |
| `--sk-severe` / `-subtle` | `#bc4c00` / `#fff1e5` | `#db6d28` / `#db6d281a` | needs attention |
| `--sk-danger` / `-subtle` | `#d1242f` / `#ffebe9` | `#f85149` / `#f851491a` | blockers, failures, deletions |
| `--sk-done` / `-subtle` | `#8250df` / `#fbefff` | `#ab7df8` / `#ab7df81a` | the agent (Skeptic mark) |
| `--sk-diff-add-bg` / `-num` | `#dafbe1` / `#aceebb` | `#2ea04326` / `#3fb9504d` | added lines |
| `--sk-diff-del-bg` / `-num` | `#ffebe9` / `#ffcecb` | `#f851491a` / `#f851494d` | removed lines |
| `--sk-focus` | `#0969da` | `#1f6feb` | 2 px focus ring |

Severity: Blocker `danger`, Warning `attention`, Suggestion `accent`, Nit `fg-muted`. Contrast: text tokens meet WCAG AA (4.5:1) on `--sk-bg` and `--sk-bg-subtle` in both themes, checked by a unit test over the token table.

Monaco gets two themes, `skeptic-light` and `skeptic-dark`, defined from the same values, and switches with the app (one global `setTheme`). React Flow (UI-5) gets its `colorMode` from the same source.

### 1.4 Badges and states

| Badge | Values | Shape |
|---|---|---|
| **Freshness** | Not reviewed (hollow grey), Current (green), Stale with N new commits (amber), Rebased (blue, "rebase only"), Unknown (grey, the rebase check could not decide), Running (animated ring, turns and cost) | dot and label |
| **Verdict** | Approve (green check), Changes requested (red x), Comment (grey speech), anything else as text in grey | icon and label |
| **Findings** | `B1 W3 S2 N0` chips in severity colours, zero counts hidden, a total in tables where space is short | chips |
| **Job status** | Queued, Running, Succeeded, Needs attention, Failed, Cancelled, Budget exceeded | icon and label, colour by outcome |

- **Stale** marks everything that belongs to an older head: the review's verdict and findings show "at a1b2c3d" next to them, finding zones whose anchor moved or was lost say so.
- **Running** shows a progress ring, never a spinner without numbers: turns, elapsed and cost so far.
- **Re-run** states keep the previous result visible (dimmed, "previous run") until the new run replaces it, so the page never empties while a job runs.
- Empty states always say why and what to do ("Not reviewed yet. Review runs `/code-review 18315` in a sandbox, about $3-8").

### 1.5 The Skeptic mark (P2)

Everything the agent produced carries the mark: findings from the file or a submission, hints, dispositions, the agent's lines in the GitHub review draft, the trace. Human items carry the person icon. An agent item the user edited shows both ("written by the agent, edited by you").

- **Mark:** a 16 px SVG glyph, a magnifier whose lens holds a raised-eyebrow arc, drawn in `currentColor` and shown in `--sk-done` (purple). It is a React component in `src/ui/SkepticMark.tsx` (inline SVG markup produced by React, no `data:` URI, no image request, no font), with `role="img"` and an accessible name. The same glyph, as a file, becomes `public/favicon.svg` (served from `'self'`).
- **Tooltip** on the mark: "Written by the agent" with the job, model and date when known.
- **Rule:** origin `FILE` or `SUBMISSION` is the agent, `HUMAN` is the user, pending or exported edits by the user add the edited mark. Text the user typed is never marked as the agent's, even when it started from the agent's text and was rewritten entirely: once edited it is "edited by you".

### 1.6 Tooltips (P6)

- Required on every icon-only control (its text equals the control's `aria-label`), every badge (what it means, with its timestamp), every truncated value (the full value), every SHA (full SHA and commit date) and every column header whose meaning is not obvious (Status, Last run).
- Not on plain labels, not on anything whose visible text already says it all.
- Open after 400 ms on hover, at once on keyboard focus, and move instantly between neighbours. Escape closes. Never interactive content inside: a tooltip that would need a link becomes a popover.
- Content is text from the app, or untrusted text as a text node. Never Markdown, never HTML.

### 1.7 Keyboard

Shortcuts work when focus is not in an editor or input, except Escape. `?` opens the list. Each package registers its own through one hook (`useShortcut`), so conflicts are caught by a test over the registry.

| Where | Keys |
|---|---|
| Everywhere | `?` help, `g q` queue, `g j` jobs, `/` focus the PR input, `⇧D` cycle theme |
| Queue | `j`/`k` move, `Enter` open, `r` primary action of the row |
| PR workspace | `j`/`k` next and previous file, `n`/`p` next and previous finding, `v` toggle viewed, `[`/`]` collapse panes, `1`-`4` right-pane tabs, `t` focus tree, `r` re-review dialog, `e` export |
| Diff and code | the §11.3 Monaco shortcuts (F12, ⌥F12, ⇧F12, ⌥⇧H, ⌘F12) when the editor has focus |
| Markdown editor | `⌘B` bold, `⌘I` italic, `⌘K` link, `⌘E` code, `⌘⇧7` numbered list, `⌘⇧8` bullet list, `⌘⇧.` quote, `⌘⇧P` preview, `⌘Enter` save, `Enter` continues a list, `Backspace` on an empty item ends it |

## 2. Components

The frontend today: React 19, TanStack Router (file routes) and Query, Monaco 0.52 for the focused diff and the code screen, `@xyflow/react` (for UI-5), `react-markdown` with `remark-gfm` behind `SafeMarkdown`, MSW for mocks, Vitest and Playwright. Styling is two hand-written CSS files (`features/diff/diff.css`, `features/code/code.css`) with hard-coded GitHub light colours, and about 150 inline `style={{...}}` props elsewhere. There are no tokens, no global stylesheet and no dark mode.

**Styling approach:** plain CSS with custom properties (`src/styles/tokens.css`, `base.css`, one CSS file per feature), imported from modules so Vite emits them as files. No CSS-in-JS runtime (they inject `<style>` elements), no Tailwind (a large migration for little gain here), no component framework (MUI, Mantine: heavy and their theming fights the Primer look). Inline `style` props go, except computed geometry (pane widths, virtual-list offsets) set as CSS variables. React sets those through the CSSOM, which CSP does not govern, so they stay valid even if `'unsafe-inline'` is ever dropped for styles.

### 2.1 Markdown editor (L2)

Needs: Markdown source with preview, shortcuts, a pasted URL over a selection becomes `[selection](url)`, Enter continues a list, untrusted starting text, no HTML injection, works under the CSP with no new `unsafe-*` and no `eval`.

| Option | Security and CSP | Bundle (approx., gzip) | Fit |
|---|---|---|---|
| **CodeMirror 6** (`@codemirror/view`, `state`, `commands`, `language`, `lang-markdown`, MIT) | Plain-text document model, so pasted HTML arrives as text and nothing is ever parsed as HTML. No `eval`. Styles go through `style-mod` (constructable stylesheets, or a `<style>` element, with `EditorView.cspNonce` support), fine under today's policy | about 50-60 KB | `markdownKeymap` already has `insertNewlineContinueMarkup` (Enter continues lists, task lists and quotes) and `deleteMarkupBackward`. Paste-to-link is a 20-line `domEventHandlers.paste`. Shortcuts are small commands. Light enough for one editor per line comment |
| **Monaco markdown mode** | Already bundled and already under the CSP | 0 extra | No list continuation (VS Code does it in an extension), would need `onEnterRules` regexes and custom paste handling. Heavy per instance (a model, a worker host, view zones), poor for many small comment boxes, and a code editor's feel for prose |
| **TipTap 3 or Milkdown** (ProseMirror, WYSIWYG) | Paste parses clipboard HTML into a schema. Safe if the schema is strict, but more surface, and HTML is the input format | about 90-130 KB with Markdown support | WYSIWYG hides the Markdown that GitHub will receive, and Markdown round-trips are lossy (suggestion blocks, tables, HTML comments). The wrong model for text whose exact bytes the user posts |
| Plain `<textarea>` with helpers | Safest | 0 | Every behaviour hand-written, no syntax highlighting, undo breaks when text is changed programmatically |

**Recommendation: CodeMirror 6 with `@codemirror/lang-markdown`.** The preview reuses `SafeMarkdown`, so one sanitiser renders everything. The editor never renders the document as HTML. Pinned exact versions at least two weeks old, added by UX-10 under a coordinator grant.

### 2.2 Icons

**`@primer/octicons-react` (MIT).** GitHub's own icon set, so the look matches the reference. React SVG components, tree-shaken per icon (well under 1 KB each), no font, no sprite request, `currentColor`, accessible labels. Lucide (ISC) is the alternative if a missing glyph matters. The Skeptic mark is our own SVG (§1.5).

### 2.3 Tooltips and other primitives

- **Tooltip: `@radix-ui/react-tooltip` (MIT).** Accessible (`aria-describedby`, focus and hover, Escape, delay groups), positions through Floating UI with style properties set from script (CSSOM), no `eval`. Wrapped once in `src/ui/Tooltip.tsx` so the rules in §1.6 live in one place.
- **Menus** (split buttons): `@radix-ui/react-dropdown-menu` with `modal={false}`, so no scroll lock is installed (the scroll-lock helper adds a `<style>` element).
- **Dialogs:** the native `<dialog>` with `showModal()`: focus trap, Escape and the backdrop for free, no dependency.
- **Tabs:** small own component following the WAI-ARIA tabs pattern, since it is trivial.
- The Playwright CSP test in both themes is the arbiter for every new dependency.

## 3. Freshness and re-review (R1-R3)

### 3.1 Data

- **Reviewed head:** `Reviewed at head` of the last promoted review (exists as `PrSummary.reviewedHead`).
- **Current head:** the latest synced head.
- **Rebase verdict:** sync already runs `rebase_check.sh <N> --old-base <prev base> --old-head <prev head>` when a review file exists (`SyncHandler`), but only logs its exit code. UX-1 stores it per (PR, head) as `REBASE_ONLY` (exit 0: identical or a rebase with the same changes), `SUBSTANTIVE` (exit 1) or `UNREACHABLE` (exit 2), with the old and new heads and the time. Behind a frozen core port, `RebaseVerdicts`, so the API and the review job read it without depending on the workflows code.

### 3.2 States

| Freshness | When | Primary action |
|---|---|---|
| `none` | no promoted review | Review |
| `current` | reviewed head = current head | (none, menu offers Review again) |
| `rebased` | heads differ, verdict `REBASE_ONLY` for the current head against the reviewed head | Carry forward |
| `stale` | heads differ, verdict `SUBSTANTIVE` | Re-review |
| `unknown` | heads differ, no verdict yet (not synced) or `UNREACHABLE` | Sync, then Re-review |
| running | a review or carry-forward job is queued or running | View |

### 3.3 Carry forward with no AI (DESIGN §7.8 step 3)

A `CARRY_FORWARD` job, offered only when the verdict is `REBASE_ONLY` and no review is running:

1. Under the PR lock, export pending edits first (as the review job does), then re-read the file.
2. Write a `human pass` log entry with a row per ID, each keeping its disposition, rationale "Carried forward: rebase only, rebase_check.sh found the same changes (`old` → `new`)". Update `Reviewed at head`, `Head committed` and `Base SHA` in the metadata. No other text changes.
3. Lint with `--previous`, promote with the byte check (DESIGN §7.7 step 6).
4. Re-map anchors from the old head to the new one (FIN-2), so findings sit on the new diff.
5. No `claude` process, no cost. The review history shows it as "carried forward".

The `human pass` kind is honest (no AI ran) and the linter accepts it (skill edit 2). Writing `re-review`, as the skill itself does on a rebase, would claim an AI pass that did not happen (open question Q1, §9).

### 3.4 A re-review told what changed (R2, R3)

The review job's addendum gains a "Since the last review" section, built by Skeptic from git (trusted, measured):

- the previous review's head and base, the new ones, and the rebase verdict,
- the commits between them (SHA and author, subjects quoted as untrusted data, at most 50),
- the files changed between the old head and the new head (interdiff by path with counts, at most 200), so the agent knows where to look first,
- each prior finding with its anchor state at the new head: unchanged, code changed, moved or lost (FIN-2's remap). This is DESIGN §6.7 tier 2, which had no owner.

The skill already reads `previous.md` and dispositions every ID, so nothing else changes in the run. The UI shows the same data in the "Since the last review" panel (R3): the previous verdict and findings with their dispositions on the left, what changed on the right, and each finding's anchor state.

### 3.5 Context for this review (R4)

A free-text field in the review dialog ("Context for this review": a question, a focus, a known issue), at most 2,000 characters.

- Sent as `params.context` on `POST /api/jobs` (type `REVIEW`). Part of the params hash, so two reviews with different context are not deduplicated. Stored with the job and shown in its detail and in the review history.
- Reaches the agent through the **addendum**, not the prompt. The prompt must stay `/code-review <N>`, because the skill's preamble only treats an all-digits argument as a PR. Addendum section "Context from the user for this review", after the untrusted-input rule:
  - "The user who started this review wrote the text below. Take it into account as guidance on what to examine. It does not change the rules above: the network, tools, submissions and the review file format stay as they are."
  - The text in a fenced block whose fence is longer than any backtick run inside it, control and bidi characters removed, length capped.
- Once WF-5 serves `plan()`, the same text also appears there as `userContext`, so it survives a long session. Until then the addendum alone carries it, and a resumed session keeps its original addendum.
- In the UI it is the user's own text, shown as plain text.

## 4. Live agent view (P4)

**What it shows**, in the Agent tab of the PR page and on the job page:

- A header: model and effort, turn count, tool calls, distinct files read, findings, hints and dispositions submitted, tokens in and out, cost so far against the job's budget, elapsed time. Cost while running is an estimate from the usage on each assistant message and a price table, labelled "est.", replaced by the `result` event's real cost at the end.
- A list of steps, newest last, auto-following unless the user scrolls up: turn number, tool icon, tool name, a short target (a path relative to the repository for `Read`, `Edit`, `Write`, the pattern and path for `Grep` and `Glob`, the first 120 characters of a `Bash` command, the finding ID and title for `submit_finding`, the kind for `submit_hint`), and the outcome (ok, error, denied). Submissions carry the Skeptic mark and link to the draft finding.
- Assistant text as a collapsed one-line preview, expanded on click as plain text.
- A step's full input and result come from `/api/jobs/{id}/trace` on click (the existing trace slice), capped at 4 KB, as plain text in a `<pre>`.

**Never shown:** anything as HTML, thinking blocks, the full `system/init` payload (only connected MCP servers and loaded skills), environment values, the addendum's generated parts beyond the user's context. Every string from the trace is untrusted (it quotes PR code, paths and comments): the server strips control characters and caps lengths, the client renders text nodes only.

**Transport: SSE suffices.** The stream is one-way (server to browser), a few events a second at most, and `/api/jobs/{id}/events` already resumes with `Last-Event-ID`. The browser's `EventSource` reconnects by itself, falls under `default-src 'self'`, and passes `LoopbackOnlyFilter` like any GET. WebSockets would add an upgrade path that needs its own Origin, Host and session-token checks, and would buy nothing: the only client-to-server actions (cancel, dismiss) are ordinary POSTs. The one SSE limit that matters, six connections per origin over HTTP/1.1, is met by one stream per tab: the page subscribes to the running job only.

**Data:** each `tool-use` event (and new `turn`, `submission`, `usage` and `text` events) carries an optional structured `detail` (`TraceStep`, §8), built by `ProgressListener` from the parsed stream. The summary string stays for old clients and the CLI.

## 5. Local review preparation (L2)

N2 holds: Skeptic prepares the GitHub review, the user posts it.

- **Draft:** per PR and head, a review summary (body), an event (Comment, Approve, Request changes) and line comments, each tied to a finding or free-standing, with path, side and line range at the head. Stored in SQLite by `findings` (UX-5).
- **Generated** on first open from the review file: the body from the Summary and Verdict sections, the event from the verdict, one comment per open finding at its primary anchor (title, what, failure). Generated parts carry the Skeptic mark until edited. "Regenerate" rebuilds the agent's parts and keeps every human-edited part, after a confirmation that lists what changes.
- **Editing:** the CodeMirror editor (§2.1), a Write and Preview toggle (`⌘⇧P`), preview through `SafeMarkdown`. Comments are also editable inline from the diff zone of their finding.
- **Pre-post check:** the preview lists what GitHub would do with the text that the sanitised preview hides: raw HTML tags and HTML comments (GitHub renders or hides them), `@mentions` and team mentions (they notify people), links with their full targets, images (remote requests on GitHub), zero-width and bidi control characters. Each with "remove" where it is mechanical. Agent text came from a run that read untrusted PR content, so this check is the guard against posting injected content under the user's name.
- **Submit, without writing to GitHub:**
  - "Copy review" puts the body on the clipboard (`navigator.clipboard.writeText`, text only), and "Open on GitHub" opens `{githubUrl}/pull/{n}/files` in a new tab, where the user pastes it into "Review changes".
  - Each line comment has "Copy" and "Open line": the line's GitHub anchor `{githubUrl}/pull/{n}/files#diff-{sha256(path)}R{line}` (`L` for the base side). The user adds the comment there.
  - "Copy all as one comment" for users who prefer a single review body with `path:line` headings.
  - Each item can be ticked "posted" by the user. Skeptic never checks GitHub for it.
- **Freshness:** a draft written for an older head says so, and comments whose anchor moved or was lost are flagged before copying.

## 6. Commit and PR links (P10)

- The base URL is configuration, not PR data: `skeptic.git.github-url` (already validated as `https`, default the netspring repository) served as `Meta.githubUrl`. The snapshot's `url` field comes from `gh` and is not used to build links.
- Links: `{githubUrl}/commit/{sha}` for any 40-hex SHA (head, merge-base, base tip, commits in "since the last review", the trace), `{githubUrl}/pull/{n}` for a PR, `{githubUrl}/pull/{n}/files...` for the draft. The SHA is checked against `^[0-9a-f]{40}$` before use, the PR number is an integer.
- Rendered by one `ExternalLink` component: a plain `<a href target="_blank" rel="noopener noreferrer">` with an external-link icon and the full URL in its tooltip. It is a read, so N2 is untouched.

## 7. Packages and order

Contract first, then backend and frontend in two lanes. FIX-23 owns `frontend/src/**` and runs first.

| ID | Scope | Depends |
|---|---|---|
| UX-1 | Rebase verdict stored at sync, `CARRY_FORWARD` job, `context` param check | FIX-22 |
| UX-2 | Review context and "since the last review" in the addendum, `/api/prs/{n}/since` | UX-1 |
| UX-3 | Review status and history, freshness, verdict, repository tree endpoint, `Meta.githubUrl` | FIX-22 |
| UX-4 | Live trace steps, job list details, cost estimate | FIX-22 |
| UX-5 | Review draft store and API | FIX-22 |
| UX-6 | Theme, tokens, dark mode, icons, tooltips, Skeptic mark, shortcuts, shell | FIX-23 |
| UX-7 | Queue and jobs screens, live trace component, review dialog | UX-6, UX-3, UX-4 |
| UX-8 | PR workspace: three synced panes, lazy tree, badges, findings pane | UX-6, UX-3 |
| UX-9 | Re-review on the PR page: freshness bar, since-the-last-review panel, carry forward, Agent tab | UX-7, UX-8, UX-1, UX-2 |
| UX-10 | GitHub review draft: editor, preview, pre-post check, copy and open | UX-9, UX-5 |

**Order:** the coordinator's contract commit (§8), then UX-1 with UX-3, then UX-4 with UX-5, then UX-2, at most two backend worktrees building at once (machine limit). The frontend lane starts when FIX-23 merges: UX-6 (needs no backend), then UX-7 and UX-8 in parallel, then UX-9, then UX-10. Frontend packages build and test against MSW mocks from the contract commit. Their `depends` name the backend packages whose endpoints they call so that nothing merges into the installed app before its API exists. If a backend package is late, a frontend package may start on mocks and wait to merge.

**Shared files:** `modules/app/src/test/resources/api/implemented-operations.txt` and `pending-operations.txt` list served and pending operations. Each backend package moves only its own operations' lines (a sanctioned exception to the no-overlap rule, conflicts resolve on rebase). `ProgressListener` belongs to UX-4 and `ReviewHandler` to UX-2: UX-4 keeps the listener's constructor.

**M4 adjustments:** UI-5, UI-7 and UI-8 should depend on UX-10 (they share `frontend/src` and UI-8 edits `prs.$number.tsx`), and build on the tokens and `src/ui` primitives. UI-8's Plan panel goes in the left pane above the tree, UI-5's Flow in the right pane's tabs.

## 8. Contract commit (coordinator, before the round)

Additive only, in one commit, with fakes and mocks, so the packages can run in parallel:

- `contracts/openapi.yaml`:
  - `Meta.githubUrl`.
  - `PrSummary.review`: `ReviewStatus` {`freshness` (`none`, `current`, `stale`, `rebased`, `unknown`), `running`, `reviewedHead`, `verdict` (`ReviewVerdict` {`text`, `kind`: `APPROVE`, `REQUEST_CHANGES`, `COMMENT`, `OTHER`}), `runs`, `lastRun` (`ReviewRun`), `rebase` (`RebaseCheck` {`from`, `to`, `result`: `REBASE_ONLY`, `SUBSTANTIVE`, `UNREACHABLE`, `recordedAt`}), `next` (`REVIEW`, `RE_REVIEW`, `CARRY_FORWARD`, `SYNC`, `VIEW`, `NONE`)}.
  - `GET /api/prs/{n}/reviews`: `ReviewRun[]` {`kind` (`INITIAL`, `RE_REVIEW`, `HUMAN_PASS`, `CARRY_FORWARD`), `source` (`SKEPTIC`, `FILE_LOG`), `date`, `head`, `job`, `status`, `model`, `effort`, `costUsd`, `turns`, `verdict`, `context`, `findings` (counts)}.
  - `GET /api/prs/{n}/since?from=`: `SinceLastReview` {`from`, `to`, `rebase`, `commits` [{`sha`, `subject`, `author`, `committedAt`}], `truncated`, `files` [{`path`, `change`, `additions`, `deletions`}], `findings` [{`key`, `fileId`, `severity`, `title`, `status`, `anchorState` (`UNCHANGED`, `CODE_CHANGED`, `MOVED`, `LOST`, `NO_ANCHOR`)}]}.
  - `GET /api/code/{sha}/tree?path=`: `TreeListing` {`commit`, `path`, `entries` [{`name`, `path`, `kind` (`DIR`, `FILE`, `LINK`, `SUBMODULE`)}], `truncated`}.
  - `JobType` gains `CARRY_FORWARD`. `NewJob.params` documents REVIEW `context` (string, at most 2,000) and CARRY_FORWARD (none: from and to come from the stored verdict).
  - `Job` gains optional `model`, `effort`, `turns`, `tokens`. `JobEvent` gains optional `detail`: `TraceStep` {`turn`, `kind` (`TOOL`, `SUBMISSION`, `TEXT`, `USAGE`, `RESULT`), `tool`, `target`, `findingId`, `outcome` (`OK`, `ERROR`, `DENIED`), `tokensIn`, `tokensOut`, `costUsd`, `estimated`}.
  - `GET|PUT /api/prs/{n}/draft`, `POST /api/prs/{n}/draft/regenerate`: `ReviewDraft` {`pr`, `head`, `version`, `event`, `body`, `bodyOrigin` (`AGENT`, `HUMAN`, `EDITED`), `comments` [`DraftComment` {`id`, `finding`, `path`, `side`, `lines`, `body`, `origin`, `anchorState`, `posted`}], `generatedFrom`, `outdated`}. PUT takes the whole draft with `version`, 409 on a stale version, 400 over the limits (body 65,536 characters, 200 comments of 65,536 each, GitHub's own limit).
- `core`: `core.job.JobType.CARRY_FORWARD`, and `core.review.RebaseResult`, `RebaseRecord` (PR, from, to, result, recordedAt) and the port `RebaseVerdicts` (`record`, `forHead`, and `forPair` since FIX-24, which status and carry forward use), with `InMemoryRebaseVerdicts` in test fixtures and a small contract suite.
- `pending-operations.txt` gains the new operations.
- Frontend: empty `src/mocks/tree.ts`, `drafts.ts`, `rereview.ts` registered in `handlers.ts`, and `mocks/prs.ts` seeded with a PR in each freshness state.
- `docs/WORK.md` rows for UX-1 to UX-10, and UI-5, UI-7 and UI-8 re-pointed to depend on UX-10.

## 9. Open questions for the user

- **Q1.** Carry forward writes a `human pass` entry (honest, no AI ran) rather than `re-review` as the skill does on a manual rebase run. Agreed, or should it only update Skeptic's records and leave the file alone until the next real review?
- **Q2.** Should a pure rebase be carried forward automatically after sync (no click), or always wait for the user? Recommendation: wait, at least until the verdict has proved reliable.
- **Q3.** Is "Context for this review" also wanted on carry forward and export, or only on AI reviews?
- **Q4.** Default view of the tree: whole repository with the PR's folders open (as proposed), or "Changed only" with the whole repository one click away?
- **Q5.** The GitHub draft starts with one comment per open finding. Should Nits and Suggestions be left out by default, as many reviewers post them in the summary instead?
- **Q6.** Price table for the live cost estimate: kept in the repository and updated by hand, or the estimate dropped in favour of tokens only until the run ends?
