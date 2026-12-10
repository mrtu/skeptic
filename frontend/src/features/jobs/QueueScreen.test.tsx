import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  RouterProvider,
} from '@tanstack/react-router'
import { render, screen, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import type { components } from '../../api/schema'
import { QueueScreen } from './QueueScreen'

type Finding = components['schemas']['Finding']

/** A PR as the app's `GET /api/prs` sends it today: `PrsController.PrSummary` has no `findingCounts`. */
const PR = {
  number: 18315,
  title: 'Experiment scopes',
  author: 'alice',
  url: 'https://github.com/netspringio/netspring/pull/18315',
  state: 'OPEN',
  head: 'a3b79471234567890abcdef1234567890abcdef1',
  reviewState: 'none',
  updatedAt: '2026-12-10T09:00:00Z',
}

const finding = (n: number, severity: Finding['severity'], status: Finding['status']): Finding => ({
  key: `01JDFND000000000000000000${n}`,
  pr: PR.number,
  fileId: `18315-${severity[0]}${n}`,
  severity,
  title: `Finding ${n}`,
  origin: 'FILE',
  status,
  anchors: [],
  flow: [],
  pendingEdits: [],
})

// Seven open findings, as 18315 had at the first look, and three that are no longer open
const FINDINGS: Finding[] = [
  finding(1, 'BLOCKER', 'OPEN'),
  finding(2, 'WARNING', 'OPEN'),
  finding(3, 'WARNING', 'OPEN'),
  finding(4, 'WARNING', 'REGRESSED'),
  finding(5, 'SUGGESTION', 'OPEN'),
  finding(6, 'SUGGESTION', 'OPEN'),
  finding(7, 'NIT', 'OPEN'),
  finding(8, 'WARNING', 'VOIDED'),
  finding(9, 'NIT', 'FIXED'),
  finding(10, 'BLOCKER', 'NOT_RELEVANT'),
]

const server = setupServer(
  http.get('/api/prs', () => HttpResponse.json([PR, { ...PR, number: 18304, title: 'Clean' }])),
  http.get('/api/prs/:n/findings', ({ params }) =>
    HttpResponse.json(Number(params.n) === PR.number ? FINDINGS : []),
  ),
)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

function mountQueue() {
  const root = createRootRoute()
  const queue = createRoute({ getParentRoute: () => root, path: '/', component: QueueScreen })
  const pr = createRoute({ getParentRoute: () => root, path: '/prs/$number' })
  const router = createRouter({
    routeTree: root.addChildren([queue, pr]),
    history: createMemoryHistory({ initialEntries: ['/'] }),
  })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
}

const cell = (row: HTMLElement) => {
  const headers = screen.getAllByRole('columnheader').map((h) => h.textContent)
  return within(row).getAllByRole('cell')[headers.indexOf('Findings')]
}

describe('the queue', () => {
  it('counts open findings per severity on the app’s real PR shape (first look, 2026-12-10)', async () => {
    mountQueue()
    const row = (await screen.findByText('Experiment scopes')).closest('tr')!
    const findings = cell(row)
    await within(findings).findByTitle(
      '7 open findings: 1 blocker, 3 warnings, 2 suggestions, 1 nit',
    )
    expect(findings).toHaveTextContent('B1W3S2N1')
    // A PR with none says so, not "-"
    const clean = screen.getByText('Clean').closest('tr')!
    expect(await within(cell(clean)).findByText('None open')).toBeInTheDocument()
  })

  it('uses the counts the app sends when it sends them', async () => {
    server.use(
      http.get('/api/prs', () => HttpResponse.json([{ ...PR, findingCounts: { WARNING: 4 } }])),
      http.get('/api/prs/:n/findings', () => HttpResponse.error()),
    )
    mountQueue()
    const row = (await screen.findByText('Experiment scopes')).closest('tr')!
    expect(await within(cell(row)).findByTitle('4 open findings: 4 warnings')).toBeInTheDocument()
  })
})
