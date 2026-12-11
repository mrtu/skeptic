import { createFileRoute } from '@tanstack/react-router'
import { Suspense, lazy } from 'react'

// The Flow view and its model load with the route, never with the entry bundle (the workspace's load budget)
const FlowPanel = lazy(() => import('../features/flow').then((m) => ({ default: m.FlowPanel })))

const SHA = /^[0-9a-f]{40}$/
const SYMBOL = /^\S{1,2048}$/

interface FlowSearch {
  symbol?: string
  base?: string
  pr?: number
}

/**
 * `/flow/<sha>?symbol=<id>&base=<sha>&pr=<n>`: the Flow view on its own, for links and the smoke (UI-5). The PR
 * workspace mounts the same `FlowPanel` in its right pane.
 */
export const Route = createFileRoute('/flow/$sha')({
  validateSearch: (search: Record<string, unknown>): FlowSearch => {
    const out: FlowSearch = {}
    if (typeof search.symbol === 'string' && SYMBOL.test(search.symbol)) out.symbol = search.symbol
    if (typeof search.base === 'string' && SHA.test(search.base)) out.base = search.base
    const pr = Number(search.pr)
    if (Number.isInteger(pr) && pr > 0) out.pr = pr
    return out
  },
  component: FlowRoute,
})

function FlowRoute() {
  const { sha } = Route.useParams()
  const { symbol, base, pr } = Route.useSearch()
  if (!SHA.test(sha)) {
    return <p className="code-error">Not a commit: a flow link names a full 40-character commit.</p>
  }
  if (!symbol) {
    return <p className="code-error">No symbol: a flow link names one with ?symbol=.</p>
  }
  return (
    <div className="flow-route">
      <Suspense fallback={<p role="status">Loading the Flow view...</p>}>
        <FlowPanel
          sha={sha}
          symbol={symbol}
          {...(base ? { base } : {})}
          {...(pr !== undefined ? { pr } : {})}
        />
      </Suspense>
    </div>
  )
}
