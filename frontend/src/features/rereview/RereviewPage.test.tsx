// Re-reviews on the PR page (UX-9), mounted through the PR route with the app's mocks: the freshness bar and its
// action in each state, "Since review", the Agent tab live and after, the previous run while a new one runs, and
// untrusted text kept inert. Monaco cannot run in happy-dom: the focused diff and the editor are stand-ins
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
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { components } from '../../api/schema'
import { handlers } from '../../mocks/handlers'
import { FINISHED_REVIEW, RUNNING_REVIEW } from '../../mocks/jobs'
import { mockPrDetail } from '../../mocks/prs'
import {
  HOSTILE_SUBJECT,
  HOSTILE_TITLE,
  resetRereviewMocks,
  STOPPED_JOB,
  STOPPED_PR,
  LINT_PR,
} from '../../mocks/rereview'
import { ShortcutRegistry, ShortcutRegistryContext } from '../../ui'
import type { CodeEditorProps } from '../code/components/CodeEditor'
import { FakeIntersectionObserver } from '../diff/testing'
import { expectInert, HOSTILE } from '../jobs/test-utils'

type NewJob = components['schemas']['NewJob']
type JobEvent = components['schemas']['JobEvent']

vi.mock('../diff/components/FocusedDiff', () => ({
  default: () => <div data-testid="focused-diff" />,
}))
vi.mock('../code/components/CodeEditor', () => ({
  default: (props: CodeEditorProps) => <div data-testid="code-editor" data-path={props.path} />,
}))

const { Route: PrRoute } = await import('../../routes/prs.$number')

const STALE = 18301
const REBASED = 18302
const UNKNOWN = 18303
const CURRENT = 18287
const RUNNING = 18288
const NONE = 18304

const server = setupServer(...handlers)
let posted: NewJob[] = []
let requests: string[] = []

/** A stand-in for the browser's EventSource: the test sends what the server would. */
class FakeEventSource {
  static instances: FakeEventSource[] = []
  readonly listeners = new Map<string, ((e: MessageEvent) => void)[]>()
  onerror: (() => void) | null = null
  closed = false
  readonly url: string
  constructor(url: string) {
    this.url = url
    FakeEventSource.instances.push(this)
  }
  addEventListener(type: string, listener: (e: MessageEvent) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener])
  }
  close() {
    this.closed = true
  }
  emit(type: string, data: unknown) {
    act(() => {
      for (const l of this.listeners.get(type) ?? []) {
        l(new MessageEvent(type, { data: JSON.stringify(data) }))
      }
    })
  }
}

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  posted = []
  requests = []
  resetRereviewMocks()
  window.localStorage.clear()
  FakeEventSource.instances = []
  vi.stubGlobal('EventSource', FakeEventSource)
  vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver)
  FakeIntersectionObserver.revealOnObserve = true
  vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(() => {})
  server.events.on('request:start', ({ request }) => {
    requests.push(`${request.method} ${new URL(request.url).pathname}`)
  })
})
afterEach(() => {
  server.resetHandlers()
  server.events.removeAllListeners()
  FakeIntersectionObserver.reset()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
afterAll(() => server.close())

/** Records the jobs the page posts, and answers as the app does: queued, with an id. */
function recordJobs(status: 'QUEUED' | 'RUNNING' = 'QUEUED') {
  server.use(
    http.post('/api/jobs', async ({ request }) => {
      const body = (await request.json()) as NewJob
      posted.push(body)
      return HttpResponse.json(
        {
          id: '01JEX0NEWJ0B0000000000000N',
          type: body.type,
          pr: body.pr,
          status,
          createdAt: '2026-12-10T10:00:00Z',
          attempt: 0,
        },
        { status: 202 },
      )
    }),
  )
}

function mount(at: string) {
  const root = createRootRoute({ component: () => <Outlet /> })
  const pr = PrRoute.update({
    id: '/prs/$number',
    path: '/prs/$number',
    getParentRoute: () => root,
  } as never) as unknown as AnyRoute
  const stub = (path: string) =>
    createRoute({ getParentRoute: () => root, path, component: () => <p>{`page ${path}`}</p> })
  const history = createMemoryHistory({ initialEntries: [at] })
  const router = createRouter({
    routeTree: root.addChildren([pr, stub('/code/$sha/$'), stub('/jobs/$id')]),
    history,
  })
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  render(
    <ShortcutRegistryContext.Provider value={new ShortcutRegistry()}>
      <QueryClientProvider client={client}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </ShortcutRegistryContext.Provider>,
  )
  return { router, client }
}

const bar = () => screen.findByRole('region', { name: 'Review freshness' })
const search = (router: ReturnType<typeof mount>['router']) =>
  router.state.location.search as Record<string, unknown>
const page = () => document.querySelector<HTMLElement>('.rr-page')!
const atLabels = () =>
  [...page().querySelectorAll('.review-at')].map((el) =>
    el.textContent?.replace(/\s+/g, ' ').trim(),
  )

async function header() {
  return within(await screen.findByRole('banner'))
}

describe('the freshness bar (R1, R2)', () => {
  it('stale: counts the new commits since the reviewed head, and Re-review opens the dialog', async () => {
    recordJobs()
    mount(`/prs/${STALE}`)
    const region = await bar()
    await within(region).findByText(/3 new commits/)
    expect(region).toHaveTextContent('3 new commits since the review at c1d0a6f')
    fireEvent.click(within(region).getByRole('button', { name: 'Re-review' }))
    const dialog = await screen.findByRole('dialog', { name: `Re-review #${STALE}` })
    expect(dialog).toBeInTheDocument()
  })

  it('stale: the findings pane and the zones say which head they are from', async () => {
    mount(`/prs/${STALE}`)
    await bar()
    await waitFor(() => expect(page()).toHaveAttribute('data-behind'))
    // The findings pane's title and the diff's toolbar name the head, as text
    await waitFor(() => expect(atLabels()).toEqual(['Findings at c1d0a6f', 'Findings at c1d0a6f']))
    expect(page().querySelector('.pr-workspace[data-previous]')).toBeNull()
    expect(page()).not.toHaveAttribute('data-rerun')
  })

  it('rebased: carries the review forward from the PR page, with no AI', async () => {
    recordJobs()
    const { router } = mount(`/prs/${REBASED}`)
    const region = await bar()
    expect(region).toHaveTextContent('Rebased onto master, same changes')
    fireEvent.click(within(region).getByRole('button', { name: 'Carry forward' }))
    const dialog = await screen.findByRole('dialog', { name: `Carry forward #${REBASED}` })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Carry forward' }))
    await waitFor(() => expect(posted).toEqual([{ type: 'CARRY_FORWARD', pr: REBASED }]))
    // The Agent tab follows the job it queued
    await waitFor(() => expect(search(router).tab).toBe('agent'))
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Agent' })).toHaveAttribute('aria-selected', 'true'),
    )
  })

  it('unknown with no check yet: Sync queues a sync in one click', async () => {
    recordJobs()
    mount(`/prs/${UNKNOWN}`)
    const region = await bar()
    expect(region).toHaveTextContent("Can't tell what changed: sync again")
    fireEvent.click(within(region).getByRole('button', { name: 'Sync' }))
    await waitFor(() => expect(posted).toEqual([{ type: 'SYNC', pr: UNKNOWN }]))
    // The Plan panel (UI-8) has its own status: "Analysis has not run"
    const queued = await screen.findByText(/Sync queued/)
    expect(queued.closest('[role="status"]')).not.toBeNull()
  })

  it('current: no bar, and the header offers a plain Re-review', async () => {
    mount(`/prs/${CURRENT}`)
    const h = await header()
    expect(await h.findByRole('button', { name: 'Re-review' })).not.toHaveClass('sk-button-primary')
    expect(screen.queryByRole('region', { name: 'Review freshness' })).toBeNull()
  })

  it('not reviewed: says so and offers the first review', async () => {
    mount(`/prs/${NONE}`)
    const region = await bar()
    expect(region).toHaveTextContent('Not reviewed yet')
    fireEvent.click(within(region).getByRole('button', { name: 'Review' }))
    expect(await screen.findByRole('dialog', { name: `Review #${NONE}` })).toBeInTheDocument()
  })

  it('stopped: names why and resumes it, the Agent tab following the resumed run', async () => {
    const { router } = mount(`/prs/${STOPPED_PR}`)
    const region = await bar()
    await within(region).findByText(/budget exceeded/)
    expect(region).toHaveTextContent('BUDGET_EXCEEDED: the review reached its budget of $20.00')
    fireEvent.click(within(region).getByRole('button', { name: 'Resume' }))
    await waitFor(() => expect(requests).toContain(`POST /api/jobs/${STOPPED_JOB}/resume`))
    await waitFor(() => expect(search(router).tab).toBe('agent'))
    expect(await within(await bar()).findByText('Review running')).toBeInTheDocument()
  })

  it('stopped: Dismiss ends it for good', async () => {
    mount(`/prs/${STOPPED_PR}`)
    const region = await bar()
    fireEvent.click(within(region).getByRole('button', { name: 'Dismiss' }))
    await waitFor(() => expect(requests).toContain(`POST /api/jobs/${STOPPED_JOB}/dismiss`))
    // The PR is read again: no stopped review now, so a re-review comes next
    await waitFor(async () => expect(await bar()).toHaveTextContent(/new commit since the review/))
  })

  it('a rebased review whose file fails the linter says so, and offers the re-review that fixes it', async () => {
    mount(`/prs/${LINT_PR}`)
    const region = await bar()
    expect(region).toHaveTextContent('but the review file fails the linter')
    expect(within(region).queryByRole('button', { name: 'Carry forward' })).toBeNull()
    expect(within(region).getByRole('button', { name: 'Re-review' })).toBeInTheDocument()
  })

  it('r opens the re-review dialog', async () => {
    mount(`/prs/${STALE}`)
    await bar()
    act(() => {
      fireEvent.keyDown(document.body, { key: 'r' })
    })
    expect(await screen.findByRole('dialog', { name: `Re-review #${STALE}` })).toBeInTheDocument()
  })
})

describe('since the last review (R3)', () => {
  it('shows the previous review, what changed and each finding’s anchor state', async () => {
    const { router } = mount(`/prs/${STALE}?tab=since`)
    const previous = await screen.findByRole('region', { name: 'Previous review' })
    const rows = await within(previous).findAllByRole('listitem')
    expect(rows.map((r) => r.getAttribute('data-anchor'))).toEqual([
      'CODE_CHANGED',
      'MOVED',
      'UNCHANGED',
      'LOST',
      'NO_ANCHOR',
    ])
    expect(within(rows[0]).getByText('code changed')).toBeInTheDocument()
    expect(within(rows[4]).getByText('fixed')).toBeInTheDocument()
    // The agent's findings carry the mark: the key joins the PR's findings
    expect(within(rows[0]).getByRole('img', { name: /agent/i })).toBeInTheDocument()

    const changed = screen.getByRole('region', { name: 'What changed' })
    expect(within(changed).getByText('Changes differ')).toBeInTheDocument()
    const commits = within(changed).getByRole('list', { name: 'Commits since the review' })
    expect(within(commits).getAllByRole('listitem')).toHaveLength(3)
    const files = within(changed).getByRole('list', { name: 'Files changed since the review' })
    expect(within(files).getAllByRole('listitem')).toHaveLength(4)

    // A file links into the diff, a finding into the Findings tab
    fireEvent.click(within(files).getByRole('button', { name: 'polymon/db/OrgScope.java' }))
    await waitFor(() => expect(search(router).file).toBe('polymon/db/OrgScope.java'))
    fireEvent.click(within(rows[1]).getByRole('button'))
    await waitFor(() => expect(search(router).finding).toBe('01JDABCDEF1234567890ABCDEFG'))
    expect(search(router).tab).toBeUndefined()
  })

  it('keeps commit subjects, authors and finding titles as text', async () => {
    mount(`/prs/${STALE}?tab=since`)
    const changed = await screen.findByRole('region', { name: 'What changed' })
    await within(changed).findByText(/fix: scope by org/)
    // The bidi override is shown, never applied
    expect(changed.textContent).toContain('⟨U+202E⟩')
    expect(changed.textContent).toContain('<b>mallory</b>')
    expect(HOSTILE_SUBJECT).toContain('<img')
    expect(screen.getByRole('region', { name: 'Previous review' }).textContent).toContain(
      HOSTILE_TITLE,
    )
    expectInert()
    expect((window as unknown as { __rrXss?: boolean }).__rrXss).toBeUndefined()
  })

  it('lists git could not read are said to be unread, not empty (FIX-27)', async () => {
    server.use(
      http.get('/api/prs/:n/since', () =>
        HttpResponse.json({
          from: 'c1d0a6f1234567890abcdef1234567890abcdef3',
          to: 'c5d0a6f1234567890abcdef1234567890abcdef3',
          commits: [],
          commitsListed: 'UNREAD',
          files: [],
          filesListed: 'UNREAD',
          truncated: true,
          findings: [],
        }),
      ),
    )
    mount(`/prs/${STALE}?tab=since`)
    const changed = await screen.findByRole('region', { name: 'What changed' })
    expect(await within(changed).findByText(/Git could not list the commits/)).toHaveTextContent(
      'That does not mean there are none.',
    )
    expect(within(changed).getByText(/Git could not list the files/)).toBeInTheDocument()
    expect(within(changed).queryByText(/No new commits/)).toBeNull()
    expect(within(changed).queryByText(/The lists stop at/)).toBeNull()
  })

  it('a 404 from /since says there is no previous review, and the history still shows', async () => {
    server.use(
      http.get('/api/prs/:n/since', () =>
        HttpResponse.json({ title: 'Not Found', status: 404 }, { status: 404 }),
      ),
    )
    mount(`/prs/${REBASED}?tab=since`)
    expect(await screen.findByText('No previous review')).toBeInTheDocument()
    expect(await screen.findByRole('region', { name: 'Review history' })).toBeInTheDocument()
  })

  it('lists the review history with each run’s context as text', async () => {
    mount(`/prs/${STALE}?tab=since`)
    const history = await screen.findByRole('region', { name: 'Review history' })
    expect(
      await within(history).findByText('Check the org scoping in the DAO first.'),
    ).toBeInTheDocument()
  })
})

describe('the Agent tab (P4)', () => {
  it('follows the running review over its stream', async () => {
    mount(`/prs/${RUNNING}?tab=agent`)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    await waitFor(() => expect(FakeEventSource.instances.length).toBeGreaterThan(0))
    const source = FakeEventSource.instances.find((s) => s.url.includes(RUNNING_REVIEW))!
    const step: JobEvent = {
      job: RUNNING_REVIEW,
      sequence: 500,
      at: '2026-12-10T10:00:00Z',
      type: 'tool-use',
      summary: 'Read',
      detail: { turn: 9, kind: 'TOOL', toolUseId: 'tu_live', tool: 'Read', target: HOSTILE },
    }
    source.emit('job-event', step)
    await within(trace).findByText(HOSTILE)
    expectInert()
    expect(screen.getByText('Running: Review')).toBeInTheDocument()
    expect(
      within(screen.getByRole('tabpanel')).getByRole('link', { name: 'Job page' }),
    ).toHaveAttribute('href', `/jobs/${RUNNING_REVIEW}`)
  })

  it('the bar shows the running review’s run time and the Mac’s sleep, from its job (JOB-2)', async () => {
    server.use(
      http.get(`/api/jobs/${RUNNING_REVIEW}`, () =>
        HttpResponse.json({
          id: RUNNING_REVIEW,
          type: 'REVIEW',
          pr: RUNNING,
          status: 'RUNNING',
          priority: 'user',
          attempt: 1,
          createdAt: '2026-12-10T10:00:00Z',
          startedAt: '2026-12-10T10:00:00Z',
          runMs: 125_000,
          sleptMs: 47 * 60_000,
          stages: [],
        }),
      ),
    )
    mount(`/prs/${RUNNING}`)
    const freshness = await bar()
    await waitFor(() =>
      expect(freshness.querySelector('.rr-bar-progress')).toHaveTextContent(/2m 05s$/),
    )
    expect(freshness).toHaveTextContent('Paused while the Mac slept for 47 min.')
  })

  it('falls back to the last review when none runs', async () => {
    mount(`/prs/${CURRENT}?tab=agent`)
    expect(await screen.findByText('Last run: Review')).toBeInTheDocument()
    expect(
      within(screen.getByRole('tabpanel')).getByRole('link', { name: 'Job page' }),
    ).toHaveAttribute('href', `/jobs/${FINISHED_REVIEW}`)
    // A finished run longer than its detail is read once, from its own stream, to count all of it (U7-2)
    await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1))
    expect(FakeEventSource.instances[0].url).toBe(`/api/jobs/${FINISHED_REVIEW}/events`)
  })

  it('reaches the fifth right-pane tab with 5 (UX §1.7)', async () => {
    const { router } = mount(`/prs/${CURRENT}`)
    const tabs = await waitFor(() => {
      const found = screen.getAllByRole('tab')
      expect(found.length).toBeGreaterThanOrEqual(5)
      return found
    })
    act(() => {
      fireEvent.keyDown(document.body, { key: '5' })
    })
    await waitFor(() => expect(tabs[4]).toHaveAttribute('aria-selected', 'true'))
    expect(search(router).tab).toBeDefined()
  })

  it('says there is no run yet on a PR never reviewed', async () => {
    mount(`/prs/${NONE}?tab=agent`)
    expect(await screen.findByText('No agent run yet')).toBeInTheDocument()
  })
})

describe('a re-run (UX §1.4)', () => {
  it('keeps the previous findings, dimmed, until the job ends, then reads them again', async () => {
    recordJobs('RUNNING')
    const job = '01JEX0NEWJ0B0000000000000N'
    let status: 'RUNNING' | 'SUCCEEDED' = 'RUNNING'
    server.use(
      http.get(`/api/jobs/${job}`, () =>
        HttpResponse.json({
          id: job,
          type: 'REVIEW',
          pr: STALE,
          status,
          createdAt: '2026-12-10T10:00:00Z',
          startedAt: '2026-12-10T10:00:01Z',
          attempt: 1,
          stages: [],
          params: { context: 'Did the org scoping land everywhere?' },
          recentEvents: [],
        }),
      ),
    )
    mount(`/prs/${STALE}`)
    const region = await bar()
    fireEvent.click(within(region).getByRole('button', { name: 'Re-review' }))
    const dialog = await screen.findByRole('dialog', { name: `Re-review #${STALE}` })
    fireEvent.change(within(dialog).getByRole('textbox', { name: 'Context for this review' }), {
      target: { value: 'Did the org scoping land everywhere?' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Start re-review' }))
    await waitFor(() =>
      expect(posted).toEqual([
        {
          type: 'REVIEW',
          pr: STALE,
          params: {
            model: 'opus',
            effort: 'high',
            context: 'Did the org scoping land everywhere?',
          },
        },
      ]),
    )

    // Running: the previous run stays, dimmed and labelled
    await waitFor(() => expect(page()).toHaveAttribute('data-rerun'))
    expect(atLabels()).toContain('Findings previous run, at c1d0a6f')
    expect(page().querySelector('.pr-workspace[data-previous]')).not.toBeNull()
    expect(await bar()).toHaveTextContent("The findings and verdict below are the previous run's")
    expect(await screen.findByText('Did the org scoping land everywhere?')).toBeInTheDocument()

    // The job ends: the stream says so, the page reads the findings again and drops the previous-run look
    const findingsBefore = requests.filter((r) => r === `GET /api/prs/${STALE}/findings`).length
    status = 'SUCCEEDED'
    await waitFor(() =>
      expect(FakeEventSource.instances.some((s) => s.url.includes(job))).toBe(true),
    )
    FakeEventSource.instances.find((s) => s.url.includes(job))!.emit('end', {})
    await waitFor(() => expect(page()).not.toHaveAttribute('data-rerun'))
    await waitFor(() =>
      expect(requests.filter((r) => r === `GET /api/prs/${STALE}/findings`).length).toBeGreaterThan(
        findingsBefore,
      ),
    )
  })
})

// Wave UXb review, UX-9
describe('the page across PRs, runs and syncs (U9-1 to U9-4)', () => {
  it('a change of PR keeps nothing of the last one: its open dialog goes (U9-1)', async () => {
    const { router } = mount(`/prs/${STALE}`)
    const region = await bar()
    fireEvent.click(within(region).getByRole('button', { name: 'Re-review' }))
    await screen.findByRole('dialog', { name: `Re-review #${STALE}` })
    await act(() => router.navigate({ to: '/prs/$number', params: { number: String(CURRENT) } }))
    await screen.findByText(/Add experiment validation/)
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('after an export, the Agent tab and the dialog take the last review run (U9-2)', async () => {
    const detail = mockPrDetail(CURRENT)!
    const exportRun = {
      kind: 'HUMAN_PASS',
      source: 'SKEPTIC',
      date: '2026-12-05T10:00:00Z',
      job: '01JEX0EXP0RT00000000000001',
      status: 'SUCCEEDED',
    } as const
    server.use(
      http.get(`/api/prs/${CURRENT}`, () =>
        HttpResponse.json({ ...detail, review: { ...detail.review!, lastRun: exportRun } }),
      ),
      http.get(`/api/prs/${CURRENT}/reviews`, () =>
        HttpResponse.json([
          exportRun,
          { ...detail.review!.lastRun!, model: 'sonnet', effort: 'medium' },
        ]),
      ),
    )
    mount(`/prs/${CURRENT}?tab=agent`)
    expect(await screen.findByText('Last run: Review')).toBeInTheDocument()
    expect(
      within(screen.getByRole('tabpanel')).getByRole('link', { name: 'Job page' }),
    ).toHaveAttribute('href', `/jobs/${FINISHED_REVIEW}`)
    fireEvent.click(screen.getByRole('button', { name: 'Re-review' }))
    const dialog = await screen.findByRole('dialog', { name: `Re-review #${CURRENT}` })
    expect(within(dialog).getByLabelText('Model')).toHaveValue('sonnet')
    expect(within(dialog).getByLabelText('Effort')).toHaveValue('medium')
  })

  it('once the job it started ends, the page follows the PR again: a later review shows (U9-3)', async () => {
    recordJobs('RUNNING')
    const job = '01JEX0NEWJ0B0000000000000N'
    let status: 'RUNNING' | 'SUCCEEDED' = 'RUNNING'
    let elsewhere = false
    const detail = mockPrDetail(STALE)!
    server.use(
      http.get(`/api/jobs/${job}`, () =>
        HttpResponse.json({
          id: job,
          type: 'REVIEW',
          pr: STALE,
          status,
          createdAt: '2026-12-10T10:00:00Z',
          attempt: 1,
          stages: [],
          recentEvents: [],
        }),
      ),
      http.get(`/api/prs/${STALE}`, () =>
        HttpResponse.json(
          elsewhere
            ? {
                ...detail,
                review: {
                  ...detail.review!,
                  running: true,
                  next: 'VIEW',
                  lastRun: { ...detail.review!.lastRun!, job: RUNNING_REVIEW, status: 'RUNNING' },
                },
              }
            : detail,
        ),
      ),
    )
    const { client } = mount(`/prs/${STALE}`)
    fireEvent.click(within(await bar()).getByRole('button', { name: 'Re-review' }))
    const dialog = await screen.findByRole('dialog', { name: `Re-review #${STALE}` })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Start re-review' }))
    await waitFor(() =>
      expect(FakeEventSource.instances.some((e) => e.url.includes(job))).toBe(true),
    )
    status = 'SUCCEEDED'
    FakeEventSource.instances.find((e) => e.url.includes(job))!.emit('end', {})
    await waitFor(() => expect(page()).not.toHaveAttribute('data-rerun'))
    // A review started elsewhere: the PR says so, and the page shows it, not the ended job
    elsewhere = true
    await act(() => client.invalidateQueries({ queryKey: ['pr', STALE] }))
    await waitFor(() =>
      expect(
        within(screen.getByRole('tabpanel')).getByRole('link', { name: 'Job page' }),
      ).toHaveAttribute('href', `/jobs/${RUNNING_REVIEW}`),
    )
  })

  it('a failed sync says so (U9-4)', async () => {
    recordJobs()
    server.use(
      http.get('/api/jobs/01JEX0NEWJ0B0000000000000N', () =>
        HttpResponse.json({
          id: '01JEX0NEWJ0B0000000000000N',
          type: 'SYNC',
          pr: UNKNOWN,
          status: 'FAILED',
          error: 'git fetch timed out',
          attempt: 1,
          createdAt: '2026-12-10T10:00:00Z',
          stages: [],
        }),
      ),
    )
    mount(`/prs/${UNKNOWN}`)
    const region = await bar()
    fireEvent.click(within(region).getByRole('button', { name: 'Sync' }))
    expect(await screen.findByText('Sync failed: git fetch timed out')).toBeInTheDocument()
  })

  it('files cut alone leave the commit count exact (U9-4)', async () => {
    server.use(
      http.get('/api/prs/:n/since', () =>
        HttpResponse.json({
          from: 'c1d0a6f1234567890abcdef1234567890abcdef3',
          to: 'c5d0a6f1234567890abcdef1234567890abcdef3',
          commits: [1, 2, 3].map((i) => ({
            sha: `${i}`.repeat(40),
            subject: `Commit ${i}`,
            author: 'ana',
            committedAt: '2026-12-09T10:00:00Z',
          })),
          commitsListed: 'COMPLETE',
          files: [],
          filesListed: 'CUT',
          truncated: true,
          findings: [],
        }),
      ),
    )
    mount(`/prs/${STALE}`)
    const region = await bar()
    await within(region).findByText(/new commits/)
    expect(region).toHaveTextContent('3 new commits since the review')
    expect(region).not.toHaveTextContent('3+')
  })
})
