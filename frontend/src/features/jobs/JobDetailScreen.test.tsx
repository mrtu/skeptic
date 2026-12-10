import { act, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { components } from '../../api/schema'
import { handlers } from '../../mocks/handlers'
import { CARRY_FORWARD, FINISHED_REVIEW, RUNNING_REVIEW, STOPPED_REVIEW } from '../../mocks/jobs'
import { JobDetailScreen } from './JobDetailScreen'
import { stageGeometry } from './StageTimeline'
import { expectInert, HOSTILE, mountScreen } from './test-utils'

type JobEvent = components['schemas']['JobEvent']

const server = setupServer(...handlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => {
  server.resetHandlers()
  vi.unstubAllGlobals()
})
afterAll(() => server.close())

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

beforeEach(() => {
  FakeEventSource.instances = []
  vi.stubGlobal('EventSource', FakeEventSource)
})

function mountJob(id: string) {
  return mountScreen(JobDetailScreen, { at: `/jobs/${id}`, path: '/jobs/$id' })
}

function step(sequence: number, toolUseId: string, target: string): JobEvent {
  return {
    job: RUNNING_REVIEW,
    sequence,
    at: '2026-12-10T10:00:00Z',
    type: 'tool-use',
    summary: 'Read',
    detail: { turn: 9, kind: 'TOOL', toolUseId, tool: 'Read', target },
  }
}

describe('the job page', () => {
  it('streams a running review’s steps, and a reconnect repeats none', async () => {
    mountJob(RUNNING_REVIEW)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    const before = within(trace).getAllByRole('listitem').length
    await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1))
    const source = FakeEventSource.instances[0]
    expect(source.url).toBe(`/api/jobs/${RUNNING_REVIEW}/events`)

    source.emit('job-event', step(100, 'live-1', 'src/Live1.java'))
    source.emit('job-event', step(101, 'live-2', 'src/Live2.java'))
    // The browser reconnected and the server sent both again
    source.emit('job-event', step(100, 'live-1', 'src/Live1.java'))
    source.emit('job-event', step(101, 'live-2', 'src/Live2.java'))
    const rows = within(trace).getAllByRole('listitem')
    expect(rows).toHaveLength(before + 2)
    expect(within(trace).getAllByText('src/Live1.java')).toHaveLength(1)
    expect(rows.at(-1)).toHaveTextContent('src/Live2.java')
    // An error never closes it: the browser reconnects by itself
    source.onerror?.()
    expect(source.closed).toBe(false)
  })

  it('closes the stream at the end and reloads the job', async () => {
    let reads = 0
    server.use(
      http.get(`/api/jobs/${RUNNING_REVIEW}`, () => {
        reads++
        return HttpResponse.json({
          id: RUNNING_REVIEW,
          type: 'REVIEW',
          pr: 18288,
          status: reads === 1 ? 'RUNNING' : 'SUCCEEDED',
          attempt: 1,
          createdAt: '2026-12-10T10:00:00Z',
          stages: [],
          recentEvents: [],
        })
      }),
    )
    mountJob(RUNNING_REVIEW)
    await screen.findByRole('region', { name: 'Agent trace' })
    await waitFor(() => expect(FakeEventSource.instances).toHaveLength(1))
    FakeEventSource.instances[0].emit('end', {})
    expect(FakeEventSource.instances[0].closed).toBe(true)
    await waitFor(() => expect(reads).toBe(2))
  })

  it('opens no stream for a finished job and builds its trace from its events alone', async () => {
    mountJob(FINISHED_REVIEW)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    expect(within(trace).getByTestId('trace-cost')).toHaveTextContent('$2.45')
    expect(within(trace).getByTestId('trace-cost')).not.toHaveTextContent('est.')
    expect(within(trace).getAllByRole('listitem').length).toBeGreaterThan(10)
    expect(FakeEventSource.instances).toHaveLength(0)
  })

  it('shows the header, the figures, the context and the stages', async () => {
    mountJob(RUNNING_REVIEW)
    const heading = await screen.findByRole('heading', { level: 1 })
    expect(heading).toHaveTextContent('Review#18288')
    expect(screen.getByText(RUNNING_REVIEW)).toBeInTheDocument()
    expect(screen.getByText('Running')).toBeInTheDocument()
    expect(
      within(screen.getByRole('region', { name: 'Context for this review' })).getByText(
        'Focus on the org scoping of archived experiments.',
      ),
    ).toBeInTheDocument()
    const stages = within(screen.getByRole('list', { name: 'Stages' })).getAllByRole('listitem')
    expect(stages.map((s) => s.getAttribute('data-status'))).toEqual([
      'succeeded',
      'succeeded',
      'running',
      'pending',
      'pending',
    ])
    expect(within(stages[2]).getByRole('img')).toHaveAccessibleName(
      /^skill: running in 4m 00s from 3\.3 s into the run$/,
    )
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeInTheDocument()
  })

  it('marks a failed stage and its error, and why the job stopped', async () => {
    mountJob(STOPPED_REVIEW)
    const stages = within(await screen.findByRole('list', { name: 'Stages' })).getAllByRole(
      'listitem',
    )
    const failed = stages.find((s) => s.getAttribute('data-status') === 'failed')!
    expect(failed).toHaveTextContent('skill')
    expect(failed).toHaveTextContent('stopped at its cost budget after 96 turns')
    expect(screen.getByText(/BUDGET_EXCEEDED: the review reached its budget/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Resume' })).toBeInTheDocument()
  })

  it('counts denials, canary attempts and replay misses in their sections', async () => {
    mountJob(FINISHED_REVIEW)
    await screen.findByRole('region', { name: 'Agent trace' })
    const summary = (title: string) => screen.getByText(title).closest('summary')!
    expect(summary('Permission denials')).toHaveTextContent('Permission denials1')
    await waitFor(() => expect(summary('Canary')).toHaveTextContent('Canary2'))
    await waitFor(() => expect(summary('Replay misses')).toHaveTextContent('Replay misses2'))
  })

  it('shows a carry forward as a job with no AI', async () => {
    mountJob(CARRY_FORWARD)
    const heading = await screen.findByRole('heading', { level: 1 })
    expect(heading).toHaveTextContent('Carry forward#18302')
    expect(screen.getByRole('heading', { name: 'Events' })).toBeInTheDocument()
    expect(
      screen.getByText(/4 findings re-mapped/, { selector: '.sk-job-outcome span' }),
    ).toBeInTheDocument()
  })

  it('renders hostile outcome, error, context and stage text as text', async () => {
    server.use(
      http.get(`/api/jobs/${STOPPED_REVIEW}`, () =>
        HttpResponse.json({
          id: STOPPED_REVIEW,
          type: 'REVIEW',
          pr: 18301,
          status: 'FAILED',
          attempt: 1,
          createdAt: '2026-12-07T12:00:00Z',
          error: `FAILED: ${HOSTILE}`,
          outcome: HOSTILE,
          params: { context: HOSTILE },
          stages: [{ stage: HOSTILE, status: 'failed', durationMs: 10, error: HOSTILE }],
          recentEvents: [],
        }),
      ),
    )
    mountJob(STOPPED_REVIEW)
    await screen.findByRole('list', { name: 'Stages' })
    expect(document.body.textContent).toContain('<script>alert(2)</script>')
    expectInert()
  })

  it('says when the job does not exist', async () => {
    mountJob('01JEX0MISSING0000000000000')
    expect(await screen.findByText('No such job')).toBeInTheDocument()
  })
})

describe('stage geometry', () => {
  it('places stages one after another by their share of the run', () => {
    expect(
      stageGeometry([
        { stage: 'a', status: 'succeeded', durationMs: 100 },
        { stage: 'b', status: 'succeeded', durationMs: 300 },
        { stage: 'c', status: 'pending' },
      ]),
    ).toEqual([
      { start: 0, width: 0.25 },
      { start: 0.25, width: 0.75 },
      { start: 1, width: 0 },
    ])
    expect(stageGeometry([{ stage: 'a', status: 'pending' }])).toEqual([{ start: 0, width: 0 }])
  })
})
