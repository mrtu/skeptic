import { createFileRoute, useNavigate } from '@tanstack/react-router'
import { useCallback } from 'react'
import { RereviewPage, validateRereviewSearch, type RereviewSearch } from '../features/rereview'

/**
 * `/prs/<n>?file=<path>&line=<n>&finding=<key>&tab=<tab>`: the PR workspace (UX §1.1) with re-reviews (UX §3, §4).
 * The search is the workspace's state, so back, forward and links work (P9).
 */
export const Route = createFileRoute('/prs/$number')({
  validateSearch: validateRereviewSearch,
  component: PrReviewPage,
})

function PrReviewPage() {
  const { number } = Route.useParams()
  const search = Route.useSearch()
  const navigate = useNavigate()
  const onSearch = useCallback(
    (next: RereviewSearch, options?: { replace?: boolean }) => {
      const clean = Object.fromEntries(
        Object.entries(next).filter(([, value]) => value !== undefined),
      ) as RereviewSearch
      void navigate({
        to: '/prs/$number',
        params: { number },
        search: clean,
        replace: options?.replace ?? false,
      })
    },
    [navigate, number],
  )
  return <RereviewPage number={Number(number)} search={search} onSearch={onSearch} />
}
