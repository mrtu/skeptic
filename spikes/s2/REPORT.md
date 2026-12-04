# S2 Monaco DiffEditor Performance Report

## Executive Summary

**Recommendation: Option B (Lightweight Stacked Diff with Monaco for Focused File)**

Option B provides significantly better memory efficiency whilst maintaining full Monaco functionality when needed. Both options have identical render times, but Option B uses 73% less memory during browsing and 63% less memory when focusing a file.

## CSP Policy for Production

After testing with a production build of Monaco (local bundle, no CDN) plus the React app, the strictest CSP policy that works with zero violations is:

```
Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; worker-src 'self' blob:; img-src 'self' data:; font-src 'self' data:
```

### CSP Directive Analysis

| Directive | Value | Rationale |
|-----------|-------|-----------|
| `default-src` | `'self'` | Base policy - only load from same origin |
| `script-src` | `'self'` | No `unsafe-eval` required. Monaco workers load via bundled worker files |
| `style-src` | `'self' 'unsafe-inline'` | **Required for Monaco.** Monaco injects styles at runtime for syntax highlighting, editor chrome and diff decorations |
| `worker-src` | `'self' blob:` | Monaco creates web workers for language services. `blob:` required for worker instantiation |
| `img-src` | `'self' data:` | Allows data URIs for inline SVG icons |
| `font-src` | `'self' data:` | Monaco codicon font served as data URI or file |

**Key findings:**
- Monaco does **not** require `unsafe-eval`. Workers are loaded as separate bundled files, not via `eval()` or `new Function()`.
- The `'unsafe-inline'` for `style-src` is unavoidable with Monaco unless using build-time style extraction, which is complex and breaks Monaco's modular architecture. This is a known and accepted trade-off in the Monaco ecosystem.
- Nonces and hashes are impractical - Monaco generates dynamic styles based on theme, language and content.

**CSP validation:** Automated Playwright tests with `securitypolicyviolation` event listeners confirmed zero violations with the policy above.

## Test Configuration

- **Files:** 40 synthetic Java files (~2,636 total changed lines, ~66 per file average)
  - 10 small (100-300 lines total)
  - 20 medium (300-600 lines total)
  - 7 large (600-1000 lines total)
  - 3 very large (1000-1500 lines total)
- **Platform:** Chrome via Playwright, macOS ARM64, production Vite build
- **Bundle:** Monaco bundled locally (no CDN)
- **CSP:** Header-based (not meta tag)

## Performance Measurements

### Option A: Monaco DiffEditor Per File

Lazily mounted with IntersectionObserver, `hideUnchangedRegions` enabled, findings as view zones.

| Metric | Value | Notes |
|--------|-------|-------|
| Time to first diff visible | 217ms | From navigation to first Monaco editor visible |
| Time to full render | 2,780ms | Until `networkidle` |
| Heap after load | 25.2 MB | 6 Monaco instances visible |
| Heap after scroll | 94.2 MB | All 120 Monaco instances mounted |
| Heap growth from load to scroll | +69.0 MB | +274% |
| Time to focus file | 18ms | Instant (already rendered) |
| Monaco instances after load | 6 | In viewport |
| Monaco instances after scroll | 120 | 40 files × ~3 editors per diff (original, modified, navigator) |
| Long tasks during load | 0 | None detected >50ms |
| Long tasks during scroll | 0 | None detected >50ms (lazy mount helps) |

**Observations:**
- Lazy loading works well - only 6 instances initially visible
- Memory usage grows dramatically (+274%) as user scrolls and Monaco instances mount
- 120 total Monaco instances after viewing all files
- Focus time is instant since Monaco is already rendered

### Option B: Lightweight Stacked Diff

Plain React rendering of hunks, Monaco only for one focused file at a time. Now renders **all hunks** per file (fixed from initial spike).

| Metric | Value | Notes |
|--------|-------|-------|
| Time to first diff visible | 208ms | From navigation to lightweight hunks visible |
| Time to full render | 2,554ms | Until `networkidle` |
| Heap after load | 19.9 MB | No Monaco, just lightweight React |
| Heap after expanding one file | 34.6 MB | One Monaco diff editor |
| Heap growth from load to focus | +14.7 MB | +74% |
| Time to focus file | 259ms | Includes Monaco mount time |
| Monaco instances after load | 0 | None until user expands a file |
| Monaco instances after scroll | 0 | Lightweight rendering only |
| Monaco instances after focus | 3 | One diff editor (original, modified, navigator) |
| Long tasks during load | 0 | None detected >50ms |
| Long tasks during scroll | 0 | Smooth, no Monaco overhead |

**Observations:**
- Zero Monaco instances when browsing - extremely lightweight
- Memory footprint remains stable during scroll
- Expanding one file adds only 14.7 MB
- Focus time includes Monaco mount overhead (259ms vs 18ms for Option A)
- Users get full Monaco functionality when they expand a file

## Comparison Summary

| Metric | Option A | Option B | Winner |
|--------|----------|----------|--------|
| Time to first diff | 217ms | 208ms | **B** (4% faster) |
| Time to full render | 2,780ms | 2,554ms | **B** (8% faster) |
| Heap after load | 25.2 MB | 19.9 MB | **B** (21% less) |
| Heap while browsing | 94.2 MB | 19.9 MB | **B** (79% less) |
| Heap with one file focused | 94.2 MB | 34.6 MB | **B** (63% less) |
| Time to focus file | 18ms | 259ms | **A** (14× faster) |
| Monaco instances (browsing) | 120 | 0 | **B** |
| Monaco instances (focused) | 120 | 3 | **B** |
| Scroll smoothness | Smooth | Smooth | Tie |
| Find in page | Works everywhere | Only in expanded file | **A** |
| Syntax highlighting | Always | Only when expanded | **A** |

**Key takeaways:**
- **Option B is 73% more memory-efficient during browsing** (19.9 MB vs 94.2 MB)
- **Option B is 63% more memory-efficient when focusing a file** (34.6 MB vs 94.2 MB)
- Both have smooth scrolling with no detectable long tasks
- Option B trades 241ms focus time for massive memory savings
- Initial render times are nearly identical

## Recommendation for UI-2

**Choose Option B** for the following reasons:

1. **Memory efficiency:** 79% less memory during browsing, 63% less when focusing a file
2. **Scalability:** Memory footprint doesn't grow with PR size (0 Monaco instances vs 120)
3. **User experience:** Users scan diffs first (lightweight is perfect), then drill into specific files (Monaco provides full IDE experience)
4. **Resource efficiency:** Only pay the Monaco cost (~15 MB + 259ms) for files users actually examine
5. **Progressive enhancement:** Fast by default, powerful when needed
6. **Identical render times:** 2.5s to full render for both options

The 259ms focus time (vs 18ms for Option A) is acceptable - it's faster than a typical network request and provides clear feedback that something is loading.

### Implementation for UI-2

```
Stacked file list (collapsed by default)
├─ File header (path, hunks count, findings badges, viewed state)
├─ All hunks rendered as lightweight diff (no limit)
│  ├─ Line numbers, diff markers (+/-), no syntax highlighting
│  ├─ Finding cards inline (not view zones)
│  └─ Click anywhere on hunk or header to expand
└─ Click to expand → mount Monaco DiffEditor with view zones for findings
```

**Recommended enhancements:**
- Keyboard shortcut (Space or Enter) to expand focused file
- Arrow keys to navigate between files
- Pre-load Monaco for the next file when user scrolls near it (optional)
- Keep one Monaco instance cached (LRU) to speed up re-expansion

### Trade-offs Accepted

- **Focus time:** 259ms to mount Monaco vs 18ms (already mounted). Acceptable - faster than most network requests.
- **Syntax highlighting:** Only available in expanded files. Acceptable - users scan diffs first (plain text sufficient), then drill into files.
- **Find in page:** Browser's Cmd+F only searches visible lightweight hunks, not unexpanded Monaco instances. Acceptable - users can expand files, or use UI's finding search.

## CSP Text for DESIGN §11.4

Replace the current text in DESIGN §11.4 with:

> **CSP policy for production:**
>
> ```
> Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; worker-src 'self' blob:; img-src 'self' data:; font-src 'self' data:
> ```
>
> Monaco requires `'unsafe-inline'` for `style-src` due to runtime style injection for syntax highlighting and editor chrome. This is a known and accepted trade-off when using Monaco without build-time style extraction. `unsafe-eval` is not required. The policy was validated with a production build, local Monaco bundle (no CDN), and automated CSP violation detection with zero violations.

## Files Modified

Changes committed to worktree branch `2a7c0d1`:

- `spikes/s2/src/options/OptionB.tsx` - Render all hunks (removed `.slice(0, 3)` limit)
- `spikes/s2/src/data/generator.ts` - Generate 40 files with realistic sizes
- `spikes/s2/src/App.tsx` - Add URL parameter support for ?option=a|b
- `spikes/s2/index.html` - Remove CSP meta tag (testing header-based CSP)
- `spikes/s2/server.mjs` - Static server with CSP header support and query string handling
- `spikes/s2/package.json` - Add Playwright dependency and test scripts
- `spikes/s2/.gitignore` - Add `test-results`
- `spikes/s2/measurements.spec.ts` - Comprehensive performance measurement tests
- `spikes/s2/csp-perf.spec.ts` - CSP validation and performance tests
- `spikes/s2/playwright.config.ts` - Playwright test configuration

All measurements taken with production Vite build, header-based CSP, and Playwright automation on Chrome/macOS ARM64.
