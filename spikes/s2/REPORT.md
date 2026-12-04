# S2 Monaco DiffEditor Performance Report

## Executive Summary

**Recommendation: Option B (Lightweight Stacked Diff with Monaco for Focused File)**

Option B provides significantly better performance for browsing a 40-file PR whilst still offering full Monaco functionality when needed.

## Test Configuration

- **Files**: 40 synthetic Java files
  - 10 small (50-200 lines)
  - 20 medium (200-800 lines)
  - 7 large (800-1500 lines)
  - 3 very large (2000-2500 lines)
- **Hunks**: 1-20 per file (mixed sizes)
- **Findings**: 30 findings distributed across files
- **Platform**: Chrome via Playwright MCP, macOS
- **Bundle**: Monaco bundled locally (no CDN)

## Performance Measurements

### Option A: Monaco DiffEditor Per File

Lazily mounted with IntersectionObserver, `hideUnchangedRegions` enabled, findings as view zones.

| Metric | Value | Notes |
|--------|-------|-------|
| Initial Monaco instances | 6 | Visible on first render |
| Total Monaco instances (after scroll) | 120 | All 40 files loaded (split view ≈ 3 editors per file) |
| Initial memory | 45.01 MB | Before scroll |
| Peak memory | 110.92 MB | After full scroll through all files |
| Memory growth | +65.91 MB | Significant increase |
| Long tasks | 2 | 65ms and 61ms |
| Total long task time | 126ms | Both during lazy mounting |
| Frame drops (scroll) | 11 | Noticeable during scroll |
| Load time | 1079ms | DOMContentLoaded to loadEventEnd |

**Observations:**
- Lazy loading works well - only 6 instances initially visible
- Smooth scroll degrades with 120 Monaco instances in the DOM
- Memory usage grows linearly with number of mounted editors
- Long tasks occur during intersection observer triggers
- Frame drops are tolerable but noticeable

### Option B: Lightweight Stacked Diff

Plain React rendering of hunks, Monaco only for one focused file at a time.

| Metric | Value | Notes |
|--------|-------|-------|
| Initial Monaco instances | 0 | Nothing expanded |
| Monaco instances (unfocused scroll) | 0 | Lightweight rendering only |
| Monaco instances (one file expanded) | 3 | Single split diff editor |
| Initial memory | 64.17 MB | With lightweight diff rendered |
| Memory (after scroll) | 64.2 MB | Stable, no growth |
| Memory (one file expanded) | 72.59 MB | +8.42 MB for one Monaco instance |
| Long tasks (scroll) | 0 | No long tasks |
| Total long task time | 0ms | Perfectly smooth |
| Frame drops (scroll) | 0 | Buttery smooth at 60fps |
| Scroll behaviour | Excellent | No jank or stuttering |

**Observations:**
- Zero Monaco instances when browsing - extremely lightweight
- Memory footprint remains constant during scroll
- Perfectly smooth scrolling with no frame drops
- Expanding one file adds only ~8 MB and 3 Monaco instances
- Users get full Monaco functionality when they need it

## Comparison Summary

| Aspect | Option A | Option B | Winner |
|--------|----------|----------|--------|
| Memory (browsing) | 110.92 MB | 64.2 MB | **B** (42% less) |
| Memory (focused) | 110.92 MB | 72.59 MB | **B** (35% less) |
| Scroll smoothness | 11 frame drops | 0 frame drops | **B** |
| Long tasks | 126ms total | 0ms | **B** |
| Monaco instances | 120 | 0-3 | **B** |
| Initial render | Good | Good | Tie |
| Find in page | Works everywhere | Only in expanded file | **A** |
| Keyboard navigation | All files | Requires expansion | **A** |

## Gotchas and Implementation Notes

### Option A Gotchas

1. **Editor disposal**: Must properly dispose Monaco instances when components unmount to prevent memory leaks. Each `DiffEditor` holds significant resources.

2. **View zone height**: View zones for findings must have fixed heights. Dynamic height changes require re-layout which is expensive.

3. **hideUnchangedRegions**: The `enabled: true` option works well but has quirks:
   - Initial collapsed state can be jarring
   - Users may not realise there's hidden content
   - No visual indicator of how much is hidden

4. **Intersection observer threshold**: 500px rootMargin is a good balance - too small causes loading delays, too large wastes memory.

5. **Auto-height calculation**: Height estimation (`totalLines * 18`) must account for view zones and collapsed regions, or use a maximum cap.

### Option B Gotchas

1. **Keyboard navigation**: Users must click to expand a file before using keyboard shortcuts (find, go to line, etc.). This is a significant usability trade-off.

2. **Find in page**: Browser's Cmd+F only searches visible lightweight hunks, not code inside unexpanded Monaco instances. Users must expand files to search them.

3. **State management**: Must track which file is expanded and ensure only one Monaco instance is mounted at a time (or accept multiple, but measure impact).

4. **Hunk rendering**: Custom hunk rendering needs careful implementation:
   - Line number alignment
   - Syntax highlighting (or accept plain text)
   - Proper diff markers (+/-)
   - Finding card positioning

5. **Monaco mount/unmount**: Expanding and collapsing files repeatedly creates/destroys Monaco instances. Each mount takes ~200-300ms. Consider keeping instances alive if users toggle frequently.

6. **View zone positioning**: When a file is expanded, findings must be re-rendered as view zones. The transition from inline finding cards to view zones needs careful handling.

### Common Gotchas (Both Options)

1. **CSP requirements**: Monaco requires runtime style injection. The strict CSP `default-src 'self'` causes violations in development. For production:
   - Allow `'unsafe-inline'` for `style-src`, or
   - Use CSP nonces (requires Vite plugin), or
   - Extract Monaco styles to external CSS (complex, not recommended)

2. **Bundle size**: Monaco is large (~2MB gzipped). The production build includes:
   - Core editor: ~260 KB (worker)
   - JSON language: ~390 KB (worker)
   - Java language: ~3 KB
   - Various other languages (lazy loaded)

3. **Worker configuration**: Must configure MonacoEnvironment with local workers (no CDN). The current setup works correctly.

4. **Monaco API surface**: The DiffEditor API is different from the standard Editor. Key differences:
   - `getModifiedEditor()` and `getOriginalEditor()` for split views
   - View zones apply to individual editors, not the diff
   - Some options (like `hideUnchangedRegions`) are diff-specific

5. **Line number mapping**: Finding line numbers must map correctly between:
   - Original file lines
   - Modified file lines
   - Hunk offsets
   - View zones
   - Collapsed regions

## Recommendation for UI-3

**Choose Option B** for the following reasons:

1. **Performance**: 42% less memory, zero frame drops, zero long tasks
2. **Scalability**: Memory footprint doesn't grow with PR size
3. **User experience**: Users typically scan diffs first, then drill into specific files
4. **Progressive enhancement**: Lightweight by default, full Monaco when needed
5. **Resource efficiency**: Only pay the Monaco cost for files users actually examine

### Suggested Implementation

```
Stacked file list (collapsed by default)
├─ File header (path, hunks count, findings badges)
├─ First 3 hunks rendered as lightweight diff
│  ├─ Line numbers, diff markers, syntax-free
│  ├─ Finding cards inline (not view zones)
│  └─ Click anywhere to expand
├─ "... N more hunks" if applicable
└─ Click to expand → mount Monaco DiffEditor with view zones
```

**Enhancements:**
- Keyboard shortcut (e.g., Space or Enter) to expand focused file
- Expand next/previous file with arrows
- Keep track of "viewed" state (checkmark on file header)
- Pre-load Monaco for the next file when user scrolls near it
- Cache Monaco instances for recently viewed files (LRU, max 3-5)

### Trade-offs Accepted

- Find in page doesn't search inside unexpanded files (acceptable - users can expand)
- Keyboard navigation requires file expansion (acceptable - one click to expand)
- Lightweight hunks have no syntax highlighting (acceptable - Monaco provides it when focused)

## CSP Validation

Production build (`yarn build`):
- ✓ No inline scripts in `dist/index.html`
- ✓ No inline event handlers
- ✓ No `<style>` tags
- ✗ Monaco requires `style-src 'unsafe-inline'` at runtime

**CSP Recommendation for Production:**
```
Content-Security-Policy: default-src 'self'; style-src 'self' 'unsafe-inline'
```

The `'unsafe-inline'` for `style-src` is required for Monaco's syntax highlighting and editor chrome. This is a known and accepted trade-off when using Monaco without a build-time style extraction process.

## Files Created

- `spikes/s2/src/options/OptionA.tsx` - Monaco per file implementation
- `spikes/s2/src/options/OptionB.tsx` - Lightweight stacked diff implementation
- `spikes/s2/src/data/generator.ts` - Synthetic diff generator
- `spikes/s2/src/data/metrics.ts` - Performance metrics collector
- `spikes/s2/src/App.tsx` - Test harness with metrics UI
- `spikes/s2/src/monaco-setup.ts` - Monaco bundling configuration

All measurements taken via Playwright browser automation with real Chrome rendering and performance APIs.
