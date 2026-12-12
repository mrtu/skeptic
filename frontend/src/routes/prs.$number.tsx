import { createFileRoute, useNavigate } from '@tanstack/react-router'
import { useCallback } from 'react'
// The hook alone: the plan UI behind it is a lazy chunk (the workspace's load budget)
import { usePlanWorkspace } from '../features/plan/usePlanWorkspace'
// The same for Explain (UI-9): the tab and its shortcut here, the screen in its own chunk
import { useExplainWorkspace } from '../features/explain'
import { RereviewPage } from '../features/rereview'
import { validateWorkspaceSearch, type WorkspaceSearch } from '../features/workspace'

/**
 * `/prs/<n>?file=<path>&line=<n>&finding=<key>&tab=<tab>`: the PR workspace (UX §1.1) with re-reviews (UX §3, §4),
 * the GitHub review draft (UX §5), and behind the `impact` flag the Plan panel, the Flow tab (UI-8) and Explain
 * (UI-9, `tab=explain&story=<id>&node=<n>`). The search is the workspace's state, so back, forward and links work
 * (P9).
 */
export const Route = createFileRoute('/prs/$number')({
  validateSearch: validateWorkspaceSearch,
  component: PrReviewPage,
})

function PrReviewPage() {
  const { number } = Route.useParams()
  const search = Route.useSearch()
  const navigate = useNavigate()
  const onSearch = useCallback(
    (next: WorkspaceSearch, options?: { replace?: boolean }) => {
      const clean = Object.fromEntries(
        Object.entries(next).filter(([, value]) => value !== undefined),
      ) as WorkspaceSearch
      void navigate({
        to: '/prs/$number',
        params: { number },
        search: clean,
        replace: options?.replace ?? false,
      })
    },
    [navigate, number],
  )
  // Keyed by PR: another PR's followed job, dialogs and notices never carry over (wave UXb review, U9-1)
  return <PrPage key={number} pr={Number(number)} search={search} onSearch={onSearch} />
}

function PrPage({
  pr,
  search,
  onSearch,
}: {
  pr: number
  search: WorkspaceSearch
  onSearch: (next: WorkspaceSearch, options?: { replace?: boolean }) => void
}) {
  const plan = usePlanWorkspace(pr, search, onSearch)
  const explain = useExplainWorkspace(pr, search, onSearch)
  return (
    <RereviewPage
      number={pr}
      search={search}
      onSearch={onSearch}
      sidebarTop={
        explain.entry || plan.sidebar ? (
          <>
            {explain.entry}
            {plan.sidebar}
          </>
        ) : undefined
      }
      extraTabs={[...plan.tabs, ...explain.tabs]}
    />
  )
}
