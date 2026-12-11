// The PR page of a PR Skeptic has never synced (UX-12), mounted through its route on the app's mocks. The PR answers
// 404 "not synced" until its SYNC job has succeeded, as the app does. A review costs money: it is posted only on the
// dialog's confirm, after the sync, never by "Sync only"
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
  type AnyRoute,
} from '@tanstack/react-router'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import type { components } from '../../api/schema'
import { DIFF_MOCK_PR } from '../../mocks/diff'
import { handlers } from '../../mocks/handlers'
import { expectInert, HOSTILE } from '../jobs/test-utils'

type NewJob = components['schemas']['NewJob']
type JobStatus = components['schemas']['JobStatus']

vi.mock('../diff', () => ({ DiffWorkspace: () => <div data-testid="workspace" /> }))

const { Route: PrRoute } = await import('../../routes/prs.$number')

const SYNCED_HEAD = 'abcdef0123456789abcdef0123456789abcdef01'
const SYNC_JOB = '01JEX0SYNC00000000000000S1'
const REVIEW_JOB = '01JEX0REVIEW000000000000R1'

const server = setupServer(...handlers)
let posted: NewJob[] = []
let synced = false
/** What the followed sync says on each read: the last one repeats. */
let syncStatuses: JobStatus[] = []
let syncError: string | undefined
let refuse: string | undefined

function problem(status: number, detail: string) {
  return HttpResponse.json(
    { title: status === 400 ? 'Bad Request' : 'Not Found', status, detail },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  )
}

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  forgetSessionToken()
  window.localStorage.clear()
  posted = []
  synced = false
  syncStatuses = ['SUCCEEDED']
  syncError = undefined
  refuse = undefined
  server.use(
    // Unsynced until the sync succeeds, then the shared mocks answer
    http.get('/api/prs/:n', ({ params }) =>
      synced ? undefined : problem(404, `PR ${String(params.n)} is not synced`),
    ),
    http.get('/api/prs/:n/reviews', ({ params }) =>
      synced ? undefined : problem(404, `PR ${String(params.n)} is not synced`),
    ),
    http.post('/api/jobs', async ({ request }) => {
      const body = (await request.json()) as NewJob
      if (refuse) return problem(400, refuse)
      posted.push(body)
      return HttpResponse.json(
        {
          id: body.type === 'SYNC' ? SYNC_JOB : REVIEW_JOB,
          type: body.type,
          pr: body.pr,
          status: 'QUEUED',
          priority: 'user',
          attempt: 0,
          createdAt: '2026-12-11T10:00:00Z',
        },
        { status: 202 },
      )
    }),
    http.get(`/api/jobs/${SYNC_JOB}`, () => {
      const status = syncStatuses.length > 1 ? syncStatuses.shift()! : syncStatuses[0]
      if (status === 'SUCCEEDED') synced = true
      return HttpResponse.json({
        id: SYNC_JOB,
        type: 'SYNC',
        pr: DIFF_MOCK_PR,
        head: SYNCED_HEAD,
        status,
        priority: 'user',
        attempt: 1,
        createdAt: '2026-12-11T10:00:00Z',
        ...(syncError ? { error: syncError } : {}),
        params: {},
        stages: [],
        permissionDenials: [],
      })
    }),
  )
})
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

function mountPrPage(at = `/prs/${DIFF_MOCK_PR}`) {
  const root = createRootRoute({ component: () => <Outlet /> })
  const pr = PrRoute.update({
    id: '/prs/$number',
    path: '/prs/$number',
    getParentRoute: () => root,
  } as never) as unknown as AnyRoute
  const job = createRoute({
    getParentRoute: () => root,
    path: '/jobs/$id',
    component: () => <p>job page</p>,
  })
  const history = createMemoryHistory({ initialEntries: [at] })
  const router = createRouter({ routeTree: root.addChildren([pr, job]), history })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return { router }
}

const notSynced = () => screen.findByText(`PR #${DIFF_MOCK_PR} is not synced`)
const button = (name: RegExp) => screen.getByRole('button', { name })

describe('the PR page of an unsynced PR (UX-12)', () => {
  it('"Sync and review" syncs, then asks for the review, and posts it with the chosen options', async () => {
    syncStatuses = ['RUNNING', 'SUCCEEDED']
    mountPrPage()
    await notSynced()
    fireEvent.click(button(/Sync and review/))

    await waitFor(() => expect(posted).toEqual([{ type: 'SYNC', pr: DIFF_MOCK_PR }]))
    expect(await screen.findByText(`Syncing #${DIFF_MOCK_PR}, then the review options...`))
    // The review waits for the sync, and then for the user's confirm
    const dialog = await screen.findByRole(
      'dialog',
      { name: `Review #${DIFF_MOCK_PR}` },
      {
        timeout: 4_000,
      },
    )
    expect(posted).toHaveLength(1)
    expect(dialog).toHaveTextContent(SYNCED_HEAD.slice(0, 7))
    fireEvent.change(within(dialog).getByLabelText('Effort'), { target: { value: 'max' } })
    fireEvent.change(within(dialog).getByLabelText('Model'), { target: { value: 'sonnet' } })
    fireEvent.change(within(dialog).getByLabelText('Context for this review'), {
      target: { value: 'Check the org scoping' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Start review' }))

    await waitFor(() =>
      expect(posted).toEqual([
        { type: 'SYNC', pr: DIFF_MOCK_PR },
        {
          type: 'REVIEW',
          pr: DIFF_MOCK_PR,
          params: { model: 'sonnet', effort: 'max', context: 'Check the org scoping' },
        },
      ]),
    )
    // The page moves to the PR
    expect(await screen.findByTestId('workspace')).toBeInTheDocument()
    expect(screen.queryByText(`PR #${DIFF_MOCK_PR} is not synced`)).toBeNull()
  })

  it('posts no review when the dialog is cancelled, and still opens the synced PR', async () => {
    mountPrPage()
    await notSynced()
    fireEvent.click(button(/Sync and review/))
    const dialog = await screen.findByRole('dialog', { name: `Review #${DIFF_MOCK_PR}` })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    expect(await screen.findByTestId('workspace')).toBeInTheDocument()
    expect(posted).toEqual([{ type: 'SYNC', pr: DIFF_MOCK_PR }])
  })

  it('"Sync only" posts the sync alone and opens the PR when it ends', async () => {
    syncStatuses = ['QUEUED', 'SUCCEEDED']
    mountPrPage()
    await notSynced()
    fireEvent.click(button(/Sync only/))
    expect(await screen.findByText(`Syncing #${DIFF_MOCK_PR}...`)).toBeInTheDocument()
    expect(await screen.findByTestId('workspace', {}, { timeout: 4_000 })).toBeInTheDocument()
    expect(posted).toEqual([{ type: 'SYNC', pr: DIFF_MOCK_PR }])
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('shows a failed sync’s error as text, with a link to its job, and posts no review', async () => {
    syncStatuses = ['FAILED']
    syncError = `GH_FAILED: no pull request found ${HOSTILE}`
    mountPrPage()
    await notSynced()
    fireEvent.click(button(/Sync and review/))
    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent(`The sync of #${DIFF_MOCK_PR} failed: GH_FAILED`)
    expect(alert.textContent).toContain(HOSTILE)
    expectInert(alert)
    expect(within(alert).getByRole('link', { name: 'View job' })).toHaveAttribute(
      'href',
      `/jobs/${SYNC_JOB}`,
    )
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(posted).toEqual([{ type: 'SYNC', pr: DIFF_MOCK_PR }])
    // The actions are offered again
    expect(button(/Sync only/)).toBeEnabled()
  })

  it('says so when the app refuses the sync with a 400', async () => {
    refuse = 'pr must be a pull request of the configured repository'
    mountPrPage()
    await notSynced()
    fireEvent.click(button(/Sync only/))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      `The app did not sync #${DIFF_MOCK_PR}: pr must be a pull request of the configured repository`,
    )
    expect(posted).toEqual([])
  })

  it('says a number that is not a PR is not one, and offers no sync', async () => {
    mountPrPage('/prs/not-a-number')
    expect(await screen.findByText('Not a PR number')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Sync/ })).toBeNull()
  })
})
