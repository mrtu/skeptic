import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import type { components } from '../../api/schema'
import { createEditsHandlers } from '../../mocks/edits'
import { JobActions, JobEnding } from './JobActions'

type Job = components['schemas']['Job']

const REVIEW: Job = {
  id: '01JDREV0000000000000000001',
  type: 'REVIEW',
  pr: 18287,
  status: 'BUDGET_EXCEEDED',
  attempt: 1,
  createdAt: '2026-12-07T09:00:00Z',
}

const server = setupServer()
let mock = createEditsHandlers({ stoppedReviews: [REVIEW] })
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  forgetSessionToken()
  mock = createEditsHandlers({ stoppedReviews: [REVIEW] })
  server.use(...mock.handlers)
})
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

function renderActions(job: Job) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  return render(
    <QueryClientProvider client={client}>
      <JobActions job={job} />
    </QueryClientProvider>,
  )
}

describe('JobActions', () => {
  it('dismisses a stopped job with the session token', async () => {
    renderActions(REVIEW)
    expect(screen.getByRole('button', { name: 'Resume' })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss' }))

    expect(await screen.findByRole('status')).toHaveTextContent(
      /dismissed.*can no longer be resumed/,
    )
    expect(mock.state.requests.at(-1)).toMatchObject({
      method: 'POST',
      path: `/api/jobs/${REVIEW.id}/dismiss`,
      token: mock.state.token,
    })
    expect(mock.state.reviews[0].status).toBe('CANCELLED')
  })

  it('says why a dismiss was refused, as text', async () => {
    mock.state.reviews[0] = { ...REVIEW, status: 'SUCCEEDED' }
    renderActions(REVIEW)
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss' }))
    expect(await screen.findByRole('alert')).toHaveTextContent("can't be dismissed")
  })

  it('offers no dismiss for a job that has not stopped', () => {
    renderActions({ ...REVIEW, status: 'SUCCEEDED' })
    expect(screen.queryByRole('button', { name: 'Dismiss' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Resume' })).toBeNull()
  })
})

describe('reindex', () => {
  const COMMIT = 'c0de000000000000000000000000000000000001'
  const INDEX: Job = {
    id: '01JDIDX0000000000000000001',
    type: 'INDEX',
    head: COMMIT,
    status: 'FAILED',
    error: 'INDEX_RUNNING: another index runs: one index runs at a time',
    attempt: 1,
    createdAt: '2026-12-07T09:00:00Z',
  }

  it('indexes a failed commit again on request, with the session token (FIX-19)', async () => {
    const sent: { body: unknown; token: string | null }[] = []
    server.use(
      http.post('/api/jobs', async ({ request }) => {
        sent.push({ body: await request.json(), token: request.headers.get('X-Skeptic-Session') })
        return HttpResponse.json(
          { ...INDEX, id: '01JDIDX0000000000000000002', status: 'QUEUED', error: undefined },
          { status: 202 },
        )
      }),
    )
    renderActions(INDEX)
    fireEvent.click(screen.getByRole('button', { name: 'Index again' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Indexing queued')
    expect(screen.getByRole('link', { name: 'job 01JDIDX0000000000000000002' })).toHaveAttribute(
      'href',
      '/jobs/01JDIDX0000000000000000002',
    )
    expect(sent).toEqual([
      { body: { type: 'INDEX', head: COMMIT, params: { reindex: true } }, token: mock.state.token },
    ])
  })

  it('is offered on a cancelled or interrupted index job, which has no resume (FIX-22, NX-3)', () => {
    for (const status of ['CANCELLED', 'INTERRUPTED'] as const) {
      const view = renderActions({ ...INDEX, status, error: undefined })
      expect(screen.getByRole('button', { name: 'Index again' })).toBeInTheDocument()
      // Index jobs are not resumed by hand: the app answers 409
      expect(screen.queryByRole('button', { name: 'Resume' })).toBeNull()
      expect(screen.queryByRole('button', { name: 'Dismiss' })).toBeNull()
      view.unmount()
    }
  })

  it.each([
    [400, 'INDEX_NOT_PINNED', /not one a synced PR pinned/],
    [409, 'INDEX_QUEUE_FULL', /queue is full.*try again once some have run/i],
  ])('says why the app refused with %i %s, in its own words', async (status, code, text) => {
    server.use(
      http.post('/api/jobs', () =>
        HttpResponse.json({ status, code, detail: '<b>untrusted</b>' }, { status }),
      ),
    )
    renderActions(INDEX)
    fireEvent.click(screen.getByRole('button', { name: 'Index again' }))
    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent(text)
    expect(document.querySelector('b')).toBeNull()
  })

  it('is offered only for an index job that failed', () => {
    const view = renderActions({ ...INDEX, status: 'SUCCEEDED', error: undefined })
    expect(screen.queryByRole('button', { name: 'Index again' })).toBeNull()
    view.unmount()
    renderActions({ ...REVIEW, status: 'FAILED' })
    expect(screen.queryByRole('button', { name: 'Index again' })).toBeNull()
  })
})

describe('JobEnding', () => {
  it('shows the error with what its code means, and the outcome, as text', () => {
    render(
      <JobEnding
        error="REVIEW_FILE_CHANGED: <b>NO-ISSUE_pr_1_review.md</b> changed"
        outcome="failed | export before the review: skipped: <i>no file</i>"
      />,
    )
    expect(
      screen.getByText(/REVIEW_FILE_CHANGED: <b>NO-ISSUE_pr_1_review.md<\/b> changed/),
    ).toBeInTheDocument()
    expect(screen.getByText(/nothing was spent/)).toBeInTheDocument()
    expect(
      screen.getByText(/export before the review: skipped: <i>no file<\/i>/),
    ).toBeInTheDocument()
    expect(document.querySelector('b, i')).toBeNull()
  })

  it('says a paused job the user started resumes by itself, only while it is interrupted (JOB-2)', () => {
    const error = 'PAUSED_BY_SLEEP: the claude call stalled while the Mac slept'
    const view = render(<JobEnding error={error} status="INTERRUPTED" priority="user" />)
    expect(screen.getByText(/^Paused: the Mac slept/)).toBeInTheDocument()
    expect(screen.getByTestId('paused-note')).toHaveTextContent(/resumes by itself/)
    view.unmount()

    // Resumed and running again, or another ending: no note
    const running = render(<JobEnding error={error} status="RUNNING" priority="user" />)
    expect(screen.queryByTestId('paused-note')).toBeNull()
    running.unmount()
    render(<JobEnding error="BUDGET_EXCEEDED: x" status="INTERRUPTED" priority="user" />)
    expect(screen.queryByTestId('paused-note')).toBeNull()
  })

  it('offers Resume and Dismiss for a job sleep or the network paused', () => {
    renderActions({ ...REVIEW, status: 'INTERRUPTED', error: 'NETWORK_LOST: connection reset' })
    expect(screen.getByRole('button', { name: 'Resume' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Dismiss' })).toBeInTheDocument()
  })
})
