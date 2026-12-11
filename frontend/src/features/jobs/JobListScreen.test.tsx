import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import { handlers } from '../../mocks/handlers'
import {
  CARRY_FORWARD,
  FINISHED_REVIEW,
  NETWORK_REVIEW,
  RUNNING_REVIEW,
  SLEPT_REVIEW,
  STOPPED_REVIEW,
  SYNC,
} from '../../mocks/jobs'
import { JobListScreen, parseJobFilters } from './JobListScreen'
import { expectInert, HOSTILE, mountScreen } from './test-utils'

const server = setupServer(...handlers)
let statusQueries: (string | null)[] = []
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => {
  server.resetHandlers()
  statusQueries = []
})
afterAll(() => server.close())

const rowOf = (id: string) =>
  screen.getAllByRole('row').find((r) => r.querySelector(`a[href="/jobs/${id}"]`))!

/** Keyboard focus, as a Tab would give: Radix opens a tooltip on focus at once. */
function focus(element: Element) {
  act(() => {
    ;(element as HTMLElement).focus()
  })
}

function cellOf(row: HTMLElement, column: string) {
  const headers = screen.getAllByRole('columnheader').map((h) => h.textContent)
  return within(row).getAllByRole('cell')[headers.indexOf(column)]
}

describe('the jobs list', () => {
  it('shows type, PR, status, model and effort, turns, tokens, cost, duration and start', async () => {
    mountScreen(JobListScreen)
    await screen.findByRole('heading', { name: 'Jobs' })
    await waitFor(() => expect(screen.getAllByRole('row').length).toBeGreaterThan(1))
    expect(screen.getAllByRole('columnheader').map((h) => h.textContent)).toEqual([
      'Job',
      'PR',
      'Status',
      'Model',
      'Turns',
      'Tokens',
      'Cost',
      'Duration',
      'Started',
    ])
    const review = rowOf(FINISHED_REVIEW)
    expect(cellOf(review, 'Job')).toHaveTextContent('Review')
    expect(cellOf(review, 'PR')).toHaveTextContent('#18287')
    expect(cellOf(review, 'Status')).toHaveTextContent('Succeeded')
    expect(cellOf(review, 'Model')).toHaveTextContent('opus · xhigh')
    expect(cellOf(review, 'Turns')).toHaveTextContent('31')
    expect(cellOf(review, 'Tokens')).toHaveTextContent('156k')
    expect(cellOf(review, 'Cost')).toHaveTextContent('$2.45')
    expect(cellOf(review, 'Duration')).toHaveTextContent('15m 25s')

    const sync = rowOf(SYNC)
    expect(cellOf(sync, 'Model')).toHaveTextContent('-')
    expect(cellOf(sync, 'Turns')).toHaveTextContent('-')
    expect(rowOf(CARRY_FORWARD)).toHaveTextContent('Carry forward')
    expect(cellOf(rowOf(RUNNING_REVIEW), 'Status')).toHaveTextContent('Running')
  })

  it('explains each column, the type and the status in tooltips', async () => {
    mountScreen(JobListScreen)
    await waitFor(() => expect(screen.getAllByRole('row').length).toBeGreaterThan(1))
    focus(within(screen.getByRole('columnheader', { name: 'Turns' })).getByText('Turns'))
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Agent turns so far')

    const stopped = rowOf(STOPPED_REVIEW)
    focus(within(cellOf(stopped, 'Status')).getByText('Budget exceeded').closest('[tabindex]')!)
    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent(
        'Budget exceeded: BUDGET_EXCEEDED: the review reached its budget of $20.00',
      ),
    )

    focus(within(cellOf(stopped, 'Job')).getByText('Review').previousElementSibling!)
    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent(
        'An AI review of the PR with /code-review',
      ),
    )
  })

  it('shows run time, with the wall time in its tooltip and how long the Mac slept (JOB-2)', async () => {
    mountScreen(JobListScreen)
    await waitFor(() => expect(screen.getAllByRole('row').length).toBeGreaterThan(1))
    const slept = cellOf(rowOf(SLEPT_REVIEW), 'Duration')
    // 18 minutes of run time against 1h 05m on the wall clock, 47 minutes of it asleep
    expect(within(slept).getByTestId('job-duration')).toHaveTextContent('18m 00s')
    expect(slept).toHaveTextContent('paused while the Mac slept for 47 min')
    focus(within(slept).getByTestId('job-duration'))
    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent(
        'Run time: how long the job ran, the Mac awake. Wall time 1h 05m, from start to end. Paused while the Mac slept for 47 min',
      ),
    )
    // Awake throughout: no sleep note
    const network = cellOf(rowOf(NETWORK_REVIEW), 'Duration')
    expect(network).toHaveTextContent('6m 08s')
    expect(network).not.toHaveTextContent('slept')
  })

  it('shows the wall time of a job from before JOB-2, as before', async () => {
    mountScreen(JobListScreen)
    await waitFor(() => expect(screen.getAllByRole('row').length).toBeGreaterThan(1))
    const finished = cellOf(rowOf(FINISHED_REVIEW), 'Duration')
    expect(finished).toHaveTextContent('15m 25s')
    expect(finished).not.toHaveTextContent('slept')
    focus(within(finished).getByTestId('job-duration'))
    await waitFor(() => expect(screen.getByRole('tooltip')).toHaveTextContent('From start to end'))
  })

  it('says why sleep or a lost network paused an interrupted job', async () => {
    mountScreen(JobListScreen)
    await waitFor(() => expect(screen.getAllByRole('row').length).toBeGreaterThan(1))
    const sleep = cellOf(rowOf(SLEPT_REVIEW), 'Status')
    expect(sleep).toHaveTextContent('Interrupted')
    expect(sleep).toHaveTextContent('paused: the Mac slept')
    expect(cellOf(rowOf(NETWORK_REVIEW), 'Status')).toHaveTextContent(
      'paused: the network was lost',
    )
    // Only those codes: a budget stop says nothing of a pause
    expect(cellOf(rowOf(STOPPED_REVIEW), 'Status')).not.toHaveTextContent('paused')
  })

  it('filters by status on the server and by type here', async () => {
    server.use(
      http.get('/api/jobs', ({ request }) => {
        statusQueries.push(new URL(request.url).searchParams.get('status'))
        return undefined
      }),
    )
    mountScreen(JobListScreen)
    await waitFor(() => expect(screen.getAllByRole('row').length).toBeGreaterThan(1))
    fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'SUCCEEDED' } })
    await waitFor(() => expect(statusQueries).toContain('SUCCEEDED'))
    await waitFor(() =>
      expect(within(screen.getByRole('table')).queryByText('Budget exceeded')).toBeNull(),
    )
    fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'CARRY_FORWARD' } })
    const rows = screen.getAllByRole('row').slice(1)
    expect(rows).toHaveLength(1)
    expect(rows[0]).toHaveTextContent('Carry forward')
    fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'ASK' } })
    expect(screen.getByText('No jobs match')).toBeInTheDocument()
  })

  it('reads filters from a URL, dropping unknown values', () => {
    expect(parseJobFilters({ status: 'FAILED', type: 'REVIEW' })).toEqual({
      status: 'FAILED',
      type: 'REVIEW',
    })
    expect(parseJobFilters({ status: '<b>', type: 'NOPE' })).toEqual({})
  })

  it('renders hostile job text as text', async () => {
    server.use(
      http.get('/api/jobs', () =>
        HttpResponse.json([
          {
            id: '01JEX0HOSTILE0000000000001',
            type: 'REVIEW',
            pr: 1,
            status: 'FAILED',
            attempt: 1,
            createdAt: '2026-12-10T10:00:00Z',
            model: HOSTILE,
            effort: HOSTILE,
            error: HOSTILE,
          },
        ]),
      ),
    )
    mountScreen(JobListScreen)
    await waitFor(() => expect(document.body.textContent).toContain('<script>alert(2)</script>'))
    expectInert()
  })
})
