import { createFileRoute, useNavigate } from '@tanstack/react-router'
import { useCallback } from 'react'
import { RereviewPage } from '../features/rereview'
import { validateWorkspaceSearch, type WorkspaceSearch } from '../features/workspace'

/**
 * `/prs/<n>?file=<path>&line=<n>&finding=<key>&tab=<tab>`: the PR workspace (UX §1.1) with re-reviews (UX §3, §4) and
 * the GitHub review draft (UX §5). The search is the workspace's state, so back, forward and links work (P9).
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
  return <RereviewPage key={number} number={Number(number)} search={search} onSearch={onSearch} />
}
