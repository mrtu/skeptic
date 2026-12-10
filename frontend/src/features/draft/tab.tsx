import { lazy, Suspense } from 'react'
import type { ReviewDraftPanelProps } from './ReviewDraftPanel'

/** The right pane's tab for the draft (UX §1.1, §5). */
export const DRAFT_TAB = 'review'

// The Review tab and its editor load when the tab opens, never with the entry bundle
const Panel = lazy(() =>
  import('./ReviewDraftPanel').then((m) => ({ default: m.ReviewDraftPanel })),
)

/** The Review tab, loaded on first open. Import this from the page, not `ReviewDraftPanel`. */
export function ReviewDraftTab(props: ReviewDraftPanelProps) {
  return (
    <Suspense fallback={<p className="draft-loading">Loading the review draft...</p>}>
      <Panel {...props} />
    </Suspense>
  )
}
