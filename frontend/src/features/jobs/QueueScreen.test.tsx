import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import type { components } from '../../api/schema'
import { handlers } from '../../mocks/handlers'
import { NETWORK_REVIEW, RUNNING_REVIEW, SLEPT_REVIEW, STOPPED_REVIEW } from '../../mocks/jobs'
import { filterCounts, primaryFor, QueueScreen, statusTooltip } from './QueueScreen'
import { expectInert, HOSTILE, mountScreen, press } from './test-utils'

type NewJob = components['schemas']['NewJob']
type PrSummary = components['schemas']['PrSummary']

const GITHUB = 'https://github.com/example-org/example-repo'

const server = setupServer(...handlers)
let posted: NewJob[] = []
let findingsRequests = 0

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  forgetSessionToken()
  posted = []
  findingsRequests = 0
  server.use(
    http.get('/api/meta', () =>
      HttpResponse.json({ name: 'skeptic', version: 't', features: {}, githubUrl: GITHUB }),
    ),
    http.get('/api/prs/:n/findings', () => {
      findingsRequests++
      return HttpResponse.json([])
    }),
    http.post('/api/jobs', async ({ request }) => {
      const body = (await request.json()) as NewJob
      posted.push(body)
      return HttpResponse.json(
        {
          id: '01JEX0QUEUED0000000000000Q',
          type: body.type,
          pr: body.pr,
          status: 'QUEUED',
          attempt: 0,
          createdAt: '2026-12-10T10:00:00Z',
        },
        { status: 202 },
      )
    }),
  )
})
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

const rowOf = (pr: number) => document.querySelector<HTMLTableRowElement>(`tr[data-pr="${pr}"]`)!

async function mountQueue() {
  const view = mountScreen(QueueScreen)
  await screen.findByText('Save experiments per org')
  return view
}

function cellOf(row: HTMLElement, column: string) {
  const headers = screen.getAllByRole('columnheader').map((h) => h.textContent)
  return within(row).getAllByRole('cell')[headers.indexOf(column)]
}

describe('the queue', () => {
  it('labels the primary action by what will happen next (UX §3.2)', async () => {
    await mountQueue()
    const primary = (pr: number) => within(cellOf(rowOf(pr), 'Action')).getAllByRole('button')[0]
    expect(primary(18304)).toHaveTextContent('Review')
    expect(primary(18301)).toHaveTextContent('Re-review')
    expect(primary(18302)).toHaveTextContent('Carry forward')
    expect(primary(18303)).toHaveTextContent('Sync')
    expect(primary(18288)).toHaveTextContent('View')
    expect(primary(18287)).toHaveTextContent('Open')
    expect(primaryFor('NONE').label).toBe('Open')
  })

  it('counts PRs per freshness in the filter tabs and filters the table', async () => {
    await mountQueue()
    const tabs = screen.getByRole('tablist', { name: 'Filter PRs by review freshness' })
    const names = within(tabs)
      .getAllByRole('tab')
      .map((t) => t.textContent)
    expect(names).toEqual(['Needs review2', 'Stale3', 'Reviewed1', 'All6'])
    fireEvent.click(within(tabs).getByRole('tab', { name: /Stale/ }))
    const rows = await screen.findAllByRole('row')
    expect(rows.slice(1).map((r) => r.getAttribute('data-pr'))).toEqual(['18301', '18302', '18303'])
  })

  it('shows status, verdict, findings and last run from the PR list alone, with no findings request', async () => {
    await mountQueue()
    const stale = rowOf(18301)
    expect(cellOf(stale, 'Status')).toHaveTextContent('Stale')
    expect(cellOf(stale, 'Verdict')).toHaveTextContent('Changes requested')
    // The verdict belongs to an older head: it says which
    expect(cellOf(stale, 'Verdict')).toHaveTextContent('at c1d0a6f')
    expect(within(cellOf(stale, 'Findings')).getByRole('img')).toHaveAccessibleName(
      '1 blocker, 3 warnings, 2 suggestions',
    )
    expect(cellOf(stale, 'Last run')).toHaveTextContent('$4.10 · 2 runs')
    expect(cellOf(rowOf(18304), 'Findings')).toHaveTextContent('-')
    expect(findingsRequests).toBe(0)
  })

  it('shows a running review’s turns and cost so far from its job, before any call ends (UX §1.4)', async () => {
    await mountQueue()
    // The PR's lastRun has neither: the running job's latest events have three turns and an estimate
    await waitFor(() =>
      expect(cellOf(rowOf(18288), 'Status')).toHaveTextContent('Running3 turns · $0.74'),
    )
  })

  it('shows a running review’s run time and says when the Mac slept during it (JOB-2)', async () => {
    server.use(
      http.get(`/api/jobs/${RUNNING_REVIEW}`, () =>
        HttpResponse.json({
          id: RUNNING_REVIEW,
          type: 'REVIEW',
          pr: 18288,
          status: 'RUNNING',
          attempt: 1,
          createdAt: '2026-12-10T10:00:00Z',
          startedAt: '2026-12-10T10:00:00Z',
          runMs: 125_000,
          sleptMs: 47 * 60_000,
          stages: [],
        }),
      ),
    )
    await mountQueue()
    const status = cellOf(rowOf(18288), 'Status')
    await waitFor(() =>
      expect(within(status).getByTestId('job-duration')).toHaveTextContent('2m 05s'),
    )
    expect(status).toHaveTextContent('paused while the Mac slept for 47 min')
  })

  it('shows no run time for a running review from before JOB-2', async () => {
    server.use(
      http.get(`/api/jobs/${RUNNING_REVIEW}`, () =>
        HttpResponse.json({
          id: RUNNING_REVIEW,
          type: 'REVIEW',
          pr: 18288,
          status: 'RUNNING',
          attempt: 1,
          turns: 2,
          createdAt: '2026-12-10T10:00:00Z',
          startedAt: '2026-12-10T10:00:00Z',
          stages: [],
        }),
      ),
    )
    await mountQueue()
    const status = cellOf(rowOf(18288), 'Status')
    await waitFor(() => expect(status).toHaveTextContent('2 turns'))
    expect(within(status).queryByTestId('job-duration')).toBeNull()
  })

  describe('a status the PR page resolves (U7-4)', () => {
    const withReview = (number: number, review: Partial<PrSummary['review']>) =>
      server.use(
        http.get('/api/prs', () =>
          HttpResponse.json([
            {
              number,
              title: 'Save experiments per org',
              author: 'ana',
              url: `https://github.com/example-org/example-repo/pull/${number}`,
              state: 'OPEN',
              reviewState: 'reviewed',
              review: { freshness: 'stale', running: false, runs: 1, next: 'VIEW', ...review },
            } satisfies PrSummary,
          ]),
        ),
      )
    const menuOf = async (pr: number) => {
      fireEvent.keyDown(screen.getByRole('button', { name: `More actions for #${pr}` }), {
        key: 'Enter',
      })
      const menu = await screen.findByRole('menu')
      return within(menu)
        .getAllByRole('menuitem')
        .map((item) => item.textContent)
    }

    it('a stopped review reads Resume, opens the PR page, and offers no new review', async () => {
      withReview(18301, { resumeJob: '01JDJOB1234567890ABCDEFJ' })
      const { router } = await mountQueue()
      const primary = within(cellOf(rowOf(18301), 'Action')).getAllByRole('button')[0]
      expect(primary).toHaveTextContent('Resume')
      const items = await menuOf(18301)
      expect(items.some((t) => /Review/.test(t ?? ''))).toBe(false)
      fireEvent.keyDown(document.activeElement!, { key: 'Escape' })
      fireEvent.click(primary)
      await waitFor(() => expect(router.state.location.pathname).toBe('/prs/18301'))
      expect(posted).toEqual([])
    })

    it('a review sleep or a lost network paused says so, and still reads Resume (JOB-2)', async () => {
      withReview(18305, { resumeJob: SLEPT_REVIEW })
      await mountQueue()
      const status = cellOf(rowOf(18305), 'Status')
      await waitFor(() => expect(status).toHaveTextContent('paused: the Mac slept'))
      const primary = within(cellOf(rowOf(18305), 'Action')).getAllByRole('button')[0]
      expect(primary).toHaveTextContent('Resume')
      act(() => primary.focus())
      await waitFor(() =>
        expect(screen.getByRole('tooltip')).toHaveTextContent(
          'The last review paused: the Mac slept: resume or dismiss it on the PR page',
        ),
      )
    })

    it('a review the network paused says so, a budget stop says nothing of a pause', async () => {
      withReview(18306, { resumeJob: NETWORK_REVIEW })
      const view = await mountQueue()
      await waitFor(() =>
        expect(cellOf(rowOf(18306), 'Status')).toHaveTextContent('paused: the network was lost'),
      )
      view.unmount()
      withReview(18301, { resumeJob: STOPPED_REVIEW })
      let read = 0
      server.use(
        http.get(`/api/jobs/${STOPPED_REVIEW}`, () => {
          read++
          return undefined
        }),
      )
      await mountQueue()
      await waitFor(() => expect(read).toBeGreaterThan(0))
      // The stopped job's answer lands after its request
      await act(() => new Promise((r) => setTimeout(r, 50)))
      expect(cellOf(rowOf(18301), 'Status')).not.toHaveTextContent('paused')
    })

    it('a rebased file that fails lint reads Fix lint and offers no carry forward', async () => {
      withReview(18301, {
        freshness: 'rebased',
        failsLint: true,
        rebase: {
          from: 'c1d0a6f1234567890abcdef1234567890abcdef1',
          to: 'c5d0a6f1234567890abcdef1234567890abcdef3',
          result: 'REBASE_ONLY',
          recordedAt: '2026-12-09T10:00:00Z',
        },
      })
      await mountQueue()
      const primary = within(cellOf(rowOf(18301), 'Action')).getAllByRole('button')[0]
      expect(primary).toHaveTextContent('Fix lint')
      expect((await menuOf(18301)).some((t) => /Carry forward/.test(t ?? ''))).toBe(false)
    })
  })

  it('names the reviewed head, the current head and the rebase verdict in the Status tooltip', () => {
    const pr = {
      number: 1,
      title: 't',
      author: 'a',
      url: '',
      state: 'OPEN',
      reviewState: 'behind',
      head: 'd6e1b7a1234567890abcdef1234567890abcdef4',
      review: {
        freshness: 'rebased',
        running: false,
        runs: 1,
        next: 'CARRY_FORWARD',
        reviewedHead: 'd2e1b7a1234567890abcdef1234567890abcdef4',
        rebase: {
          from: 'd2e1b7a1234567890abcdef1234567890abcdef4',
          to: 'd6e1b7a1234567890abcdef1234567890abcdef4',
          result: 'REBASE_ONLY',
          recordedAt: '2026-12-09T09:00:00Z',
        },
      },
    } satisfies PrSummary
    expect(statusTooltip(pr)).toMatch(
      /^Reviewed at d2e1b7a\. Head now d6e1b7a\. Rebase check: rebase only, /,
    )
  })

  it('opens the review history from Last run, with the context as text', async () => {
    await mountQueue()
    fireEvent.click(within(cellOf(rowOf(18301), 'Last run')).getByRole('button'))
    const popover = await screen.findByRole('dialog', { name: 'Review history of #18301' })
    await within(popover).findByText('Check the org scoping in the DAO first.')
    const runs = within(popover).getAllByRole('listitem')
    expect(runs).toHaveLength(2)
    expect(runs[0]).toHaveTextContent('Re-review')
    expect(runs[0]).toHaveTextContent('opus · high')
    expect(runs[0]).toHaveTextContent('$4.10')
    expect(runs[1]).toHaveTextContent('Review')
    // Skeptic runs carry the mark and link their job
    expect(within(runs[0]).getByRole('img', { name: /Written by the agent/ })).toBeInTheDocument()
    expect(within(runs[0]).getByRole('link', { name: 'job' })).toHaveAttribute(
      'href',
      '/jobs/01JEX0STA1E000000000000002',
    )
    fireEvent.keyDown(popover, { key: 'Escape' })
    expect(screen.queryByRole('dialog', { name: 'Review history of #18301' })).toBeNull()
  })

  it('starts a first review from the primary action and says it was queued', async () => {
    await mountQueue()
    fireEvent.click(within(cellOf(rowOf(18304), 'Action')).getByRole('button', { name: 'Review' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Review of #18304 queued')
    expect(posted).toEqual([{ type: 'REVIEW', pr: 18304, params: {} }])
    expect(screen.getByRole('link', { name: 'View job' })).toHaveAttribute(
      'href',
      '/jobs/01JEX0QUEUED0000000000000Q',
    )
  })

  it('re-reviews with the last run’s model and effort', async () => {
    await mountQueue()
    fireEvent.click(
      within(cellOf(rowOf(18301), 'Action')).getByRole('button', { name: 'Re-review' }),
    )
    await screen.findByRole('status')
    expect(posted).toEqual([
      { type: 'REVIEW', pr: 18301, params: { model: 'opus', effort: 'high' } },
    ])
  })

  it('carries a rebased review forward only after confirming, with no AI', async () => {
    await mountQueue()
    fireEvent.click(
      within(cellOf(rowOf(18302), 'Action')).getByRole('button', { name: 'Carry forward' }),
    )
    const dialog = await screen.findByRole('dialog', { name: 'Carry forward #18302' })
    expect(posted).toEqual([])
    expect(dialog).toHaveTextContent('runs no AI')
    expect(dialog).toHaveTextContent('human pass')
    expect(within(dialog).getByText('Rebase only')).toBeInTheDocument()
    expect(within(dialog).getByText('d6e1b7a')).toBeInTheDocument()
    fireEvent.click(within(dialog).getByRole('button', { name: 'Carry forward' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Carry forward of #18302 queued')
    expect(posted).toEqual([{ type: 'CARRY_FORWARD', pr: 18302 }])
  })

  it('syncs a PR whose rebase check is unknown', async () => {
    await mountQueue()
    fireEvent.click(within(cellOf(rowOf(18303), 'Action')).getByRole('button', { name: 'Sync' }))
    await screen.findByRole('status')
    expect(posted).toEqual([{ type: 'SYNC', pr: 18303 }])
  })

  it('shows a refusal in the app’s own words', async () => {
    server.use(
      http.post('/api/jobs', () =>
        HttpResponse.json(
          { status: 409, detail: 'A review of #18304 is already running' },
          { status: 409 },
        ),
      ),
    )
    await mountQueue()
    fireEvent.click(within(cellOf(rowOf(18304), 'Action')).getByRole('button', { name: 'Review' }))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'A review of #18304 is already running',
    )
  })

  it('moves with j and k, opens with Enter and runs the primary action with r', async () => {
    const { router } = await mountQueue()
    // Nothing is selected until the user picks a row, so r does nothing yet
    expect(document.querySelector('tr[data-selected]')).toBeNull()
    press('r')
    expect(posted).toEqual([])
    press('j')
    expect(screen.getAllByRole('row')[1]).toHaveAttribute('data-selected')
    press('j')
    press('j')
    const third = screen.getAllByRole('row')[3]
    expect(third).toHaveAttribute('data-selected')
    expect(document.activeElement).toBe(third)
    press('k')
    expect(screen.getAllByRole('row')[2]).toHaveAttribute('data-selected')
    press('j')
    press('j')
    const second = screen.getAllByRole('row')[4]
    expect(second).toHaveAttribute('data-selected')
    // 18302 is rebased: r opens the carry forward dialog
    expect(second.getAttribute('data-pr')).toBe('18302')
    press('r')
    expect(await screen.findByRole('dialog', { name: 'Carry forward #18302' })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(screen.queryByRole('dialog', { name: /Carry forward/ })).toBeNull())
    second.focus()
    press('Enter')
    await waitFor(() => expect(router.state.location.pathname).toBe('/prs/18302'))
  })

  it('keeps the selection on the PR when a refetch reorders the list, so r acts on it (U7-1)', async () => {
    const { client } = await mountQueue()
    press('j')
    press('j')
    press('j')
    press('j')
    expect(document.querySelector('tr[data-selected]')?.getAttribute('data-pr')).toBe('18302')
    // Another PR's job ends and the refetch lists it first: 18302 moves down a row
    act(() => {
      client.setQueryData<PrSummary[]>(['prs'], (was = []) => {
        const moved = was[was.length - 1]
        return [moved, ...was.filter((pr) => pr !== moved)]
      })
    })
    await waitFor(() =>
      expect(document.querySelector('tr[data-pr]')?.getAttribute('data-pr')).toBe('18304'),
    )
    expect(document.querySelector('tr[data-selected]')?.getAttribute('data-pr')).toBe('18302')
    press('r')
    expect(await screen.findByRole('dialog', { name: 'Carry forward #18302' })).toBeInTheDocument()
    expect(posted).toEqual([])
  })

  it('links each PR to its page and to GitHub from the configured repository', async () => {
    await mountQueue()
    const row = rowOf(18301)
    expect(within(row).getByRole('link', { name: '#18301' })).toHaveAttribute('href', '/prs/18301')
    const github = await within(row).findByRole('link', { name: /#18301 on GitHub/ })
    expect(github).toHaveAttribute('href', `${GITHUB}/pull/18301`)
    expect(github).toHaveAttribute('rel', 'noopener noreferrer')
  })

  it('renders hostile PR text as text', async () => {
    server.use(
      http.get('/api/prs', () =>
        HttpResponse.json([
          {
            number: 7,
            title: HOSTILE,
            author: HOSTILE,
            url: 'javascript:alert(1)',
            state: 'OPEN',
            reviewState: 'none',
            findingCounts: {},
            review: {
              freshness: 'stale',
              running: false,
              runs: 1,
              next: 'RE_REVIEW',
              verdict: { kind: 'OTHER', text: HOSTILE },
            },
          },
        ]),
      ),
    )
    mountScreen(QueueScreen)
    await waitFor(() => expect(rowOf(7)).not.toBeNull())
    const row = rowOf(7)
    expect(row.textContent).toContain('<img src=x onerror=alert(1)><script>alert(2)</script>')
    expect(row.textContent).toContain('‮evil')
    expectInert(row)
    expect(row.querySelector('a[href^="javascript"]')).toBeNull()
  })

  it('says why the queue is empty and what to do', async () => {
    server.use(http.get('/api/prs', () => HttpResponse.json([])))
    mountScreen(QueueScreen)
    expect(await screen.findByText('No PRs yet')).toBeInTheDocument()
  })

  it('counts filters from freshness alone', () => {
    const pr = (freshness: 'none' | 'current' | 'stale' | 'rebased' | 'unknown'): PrSummary => ({
      number: 1,
      title: '',
      author: '',
      url: '',
      state: 'OPEN',
      reviewState: 'none',
      review: { freshness, running: false, runs: 0, next: 'NONE' },
    })
    expect(
      filterCounts([pr('none'), pr('current'), pr('stale'), pr('rebased'), pr('unknown')]),
    ).toEqual({ 'needs-review': 1, stale: 3, reviewed: 1, all: 5 })
  })
})

describe('the Add PR box (UX-12)', () => {
  const QUEUED = '01JEX0QUEUED0000000000000Q'
  const HEAD = 'abcdef0123456789abcdef0123456789abcdef01'
  let syncStatus: components['schemas']['JobStatus'] = 'SUCCEEDED'
  let syncError: string | undefined

  beforeEach(() => {
    syncStatus = 'SUCCEEDED'
    syncError = undefined
    server.use(
      // The sync the box posted, as the app sends its detail
      http.get(`/api/jobs/${QUEUED}`, () =>
        HttpResponse.json({
          id: QUEUED,
          type: 'SYNC',
          pr: 18999,
          head: HEAD,
          status: syncStatus,
          priority: 'user',
          attempt: 1,
          createdAt: '2026-12-10T10:00:00Z',
          ...(syncError ? { error: syncError } : {}),
          params: {},
          stages: [],
          permissionDenials: [],
        }),
      ),
      http.get('/api/prs/:n/reviews', () => HttpResponse.json([])),
    )
  })

  const box = () => screen.getByRole('textbox', { name: 'PR to add: number or GitHub URL' })
  const add = () => screen.getByRole('form', { name: 'Add PR' })

  it('"Sync and review" reads a GitHub URL, syncs, asks for the review and opens the PR', async () => {
    const { router } = await mountQueue()
    fireEvent.change(box(), { target: { value: `${GITHUB}/pull/18999/files` } })
    fireEvent.click(within(add()).getByRole('button', { name: /Sync and review/ }))

    const dialog = await screen.findByRole('dialog', { name: 'Review #18999' })
    expect(posted).toEqual([{ type: 'SYNC', pr: 18999 }])
    fireEvent.change(within(dialog).getByLabelText('Effort'), { target: { value: 'low' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Start review' }))
    await waitFor(() =>
      expect(posted).toEqual([
        { type: 'SYNC', pr: 18999 },
        { type: 'REVIEW', pr: 18999, params: { effort: 'low' } },
      ]),
    )
    await waitFor(() => expect(router.state.location.pathname).toBe('/prs/18999'))
  })

  it('"Sync only" syncs a number and opens the PR, with no review', async () => {
    const { router } = await mountQueue()
    fireEvent.change(box(), { target: { value: '#18999' } })
    fireEvent.click(within(add()).getByRole('button', { name: /Sync only/ }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/prs/18999'))
    expect(posted).toEqual([{ type: 'SYNC', pr: 18999 }])
  })

  it('Enter in the box is "Sync and review", which still waits for the dialog', async () => {
    await mountQueue()
    fireEvent.change(box(), { target: { value: '18999' } })
    fireEvent.submit(add())
    expect(await screen.findByRole('dialog', { name: 'Review #18999' })).toBeInTheDocument()
    expect(posted).toEqual([{ type: 'SYNC', pr: 18999 }])
  })

  it('says input that is not a PR is not one, and posts nothing', async () => {
    await mountQueue()
    fireEvent.change(box(), { target: { value: 'https://github.com/other/repo/pull/12' } })
    fireEvent.click(within(add()).getByRole('button', { name: /Sync only/ }))
    expect(await within(add()).findByRole('alert')).toHaveTextContent('Not a PR')
    expect(box()).toHaveAttribute('aria-invalid', 'true')
    fireEvent.change(box(), { target: { value: 'review 18999' } })
    fireEvent.click(within(add()).getByRole('button', { name: /Sync and review/ }))
    expect(within(add()).getByRole('alert')).toHaveTextContent('Not a PR')
    expect(posted).toEqual([])
  })

  it('shows a failed sync’s error as text with a link to its job', async () => {
    syncStatus = 'FAILED'
    syncError = `GH_FAILED: ${HOSTILE}`
    const { router } = await mountQueue()
    fireEvent.change(box(), { target: { value: '18999' } })
    fireEvent.click(within(add()).getByRole('button', { name: /Sync and review/ }))
    const alert = (await screen.findByText(/The sync of #18999 failed/)).closest('p')!
    expect(alert.textContent).toContain(HOSTILE)
    expectInert()
    expect(within(alert).getByRole('link', { name: 'View job' })).toHaveAttribute(
      'href',
      `/jobs/${QUEUED}`,
    )
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(router.state.location.pathname).toBe('/')
    expect(posted).toEqual([{ type: 'SYNC', pr: 18999 }])
  })

  it('says so when the app refuses the sync', async () => {
    server.use(
      http.post('/api/jobs', () =>
        HttpResponse.json(
          { title: 'Bad Request', status: 400, detail: 'Unknown SYNC params: x' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    await mountQueue()
    fireEvent.change(box(), { target: { value: '18999' } })
    fireEvent.click(within(add()).getByRole('button', { name: /Sync only/ }))
    expect(
      await screen.findByText('The app did not sync #18999: Unknown SYNC params: x'),
    ).toBeInTheDocument()
  })

  it('a focuses the box', async () => {
    await mountQueue()
    press('a')
    expect(box()).toHaveFocus()
  })
})
