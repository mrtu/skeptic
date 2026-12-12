import './entry.css'
import { lazy, Suspense, useCallback, type ReactNode } from 'react'
import { Button, Kbd, Tooltip, useShortcut, type TabItem } from '../../ui'
import { useFeatures } from '../flags/useFeatures'
import type { WorkspaceSearch } from '../workspace/search'

// The Explain screen loads in its own chunk the first time it opens, never with the PR workspace (its load budget,
// e2e/bundle.spec.ts). This module stays light: the flag, the way in, the tab and its shortcut
const ExplainView = lazy(() => import('./ExplainView'))

/** The right-pane tab Explain takes while it is open (explain-mode.md §3). */
export const EXPLAIN_TAB = 'explain'

/** Explain is built on the plan's stories and the Flow view, behind the same flag. */
export const EXPLAIN_FLAG = 'impact'

/** The shortcut that opens Explain from anywhere on the PR page (§3, step 1). */
export const EXPLAIN_KEY = 'x'

export interface ExplainWorkspace {
  /** The way in, for the left pane's top: one click opens Explain. Undefined while the flag is off. */
  entry: ReactNode | undefined
  /** The Explain tab for the right pane, while Explain is open. */
  tabs: TabItem[]
}

/**
 * Explain on the PR page (UI-9, docs/design/explain-mode.md §3 and §7, Q3): always opt-in, one click away with the
 * Explain button or `x`, and the diff stays the default view. Open, it takes the right pane as its own tab, and
 * Escape gives the pane back. Nothing here costs money: the explanation runs only on its own button.
 */
export function useExplainWorkspace(
  pr: number,
  search: WorkspaceSearch,
  onSearch: (next: WorkspaceSearch, options?: { replace?: boolean }) => void,
): ExplainWorkspace {
  const features = useFeatures()
  const on = features.data?.[EXPLAIN_FLAG] === true
  const open = search.tab === EXPLAIN_TAB
  const show = useCallback(() => {
    if (search.tab !== EXPLAIN_TAB) onSearch({ ...search, tab: EXPLAIN_TAB })
  }, [onSearch, search])
  useShortcut(EXPLAIN_KEY, show, {
    scope: 'PR workspace',
    description: 'Explain: the PR through its impacted flows',
    enabled: on,
  })
  if (!on) return { entry: undefined, tabs: [] }
  return {
    entry: (
      <div className="explain-entry">
        <Tooltip content="Read the PR through its impacted flows: stories, call trees and the review on them">
          <Button
            size="sm"
            icon="workflow"
            className="explain-entry-button"
            aria-pressed={open}
            onClick={show}
          >
            Explain
          </Button>
        </Tooltip>
        <Kbd keys={EXPLAIN_KEY} />
      </div>
    ),
    tabs: open
      ? [
          {
            id: EXPLAIN_TAB,
            label: 'Explain',
            content: (
              <Suspense
                fallback={
                  <p className="explain-loading" role="status">
                    Loading Explain...
                  </p>
                }
              >
                <ExplainView key={pr} pr={pr} search={search} onSearch={onSearch} />
              </Suspense>
            ),
          },
        ]
      : [],
  }
}
