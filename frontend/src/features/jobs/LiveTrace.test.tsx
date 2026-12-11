import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { useState } from 'react'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import type { components } from '../../api/schema'
import { handlers } from '../../mocks/handlers'
import { LiveTrace } from './LiveTrace'
import { buildTrace, mergeEvents } from './trace'
import { capBytes, stepText } from './traceSlice'
import { expectInert, HOSTILE, mountScreen } from './test-utils'

type Job = components['schemas']['Job']
type JobEvent = components['schemas']['JobEvent']
type TraceStep = components['schemas']['TraceStep']

const server = setupServer(...handlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

const JOB: Job = {
  id: '01JEX0TRACE000000000000001',
  type: 'REVIEW',
  pr: 18315,
  status: 'RUNNING',
  attempt: 1,
  model: 'opus',
  effort: 'high',
  createdAt: '2026-12-10T10:00:00Z',
  startedAt: '2026-12-10T10:00:00Z',
}

let sequence = 0
function event(type: string, detail?: TraceStep, traceOffset?: number): JobEvent {
  sequence++
  return {
    job: JOB.id,
    sequence,
    at: new Date(Date.parse('2026-12-10T10:00:00Z') + sequence * 1000).toISOString(),
    type,
    summary: type,
    ...(detail ? { detail } : {}),
    ...(traceOffset !== undefined ? { traceOffset } : {}),
  }
}

/** A recorded run: two reads of one file, a grep, a denied Bash, a finding, a hint and a disposition. */
function recorded(): JobEvent[] {
  sequence = 0
  return [
    event('stage-started'),
    event('text', { turn: 1, kind: 'TEXT', target: 'Reading the plan first.' }, 0),
    event(
      'tool-use',
      { turn: 1, kind: 'TOOL', toolUseId: 'a', tool: 'Read', target: 'src/A.java' },
      100,
    ),
    event(
      'tool-result',
      { turn: 1, kind: 'TOOL', toolUseId: 'a', tool: 'Read', outcome: 'OK' },
      200,
    ),
    event('usage', {
      turn: 1,
      kind: 'USAGE',
      tokensIn: 12_000,
      tokensOut: 300,
      costUsd: 0.21,
      estimated: true,
    }),
    event(
      'tool-use',
      { turn: 2, kind: 'TOOL', toolUseId: 'b', tool: 'Read', target: 'src/A.java' },
      300,
    ),
    event(
      'tool-use',
      { turn: 2, kind: 'TOOL', toolUseId: 'c', tool: 'Grep', target: 'orgId in src' },
      400,
    ),
    event(
      'tool-use',
      { turn: 2, kind: 'TOOL', toolUseId: 'd', tool: 'Bash', target: 'curl x' },
      500,
    ),
    event(
      'tool-result',
      { turn: 2, kind: 'TOOL', toolUseId: 'd', tool: 'Bash', outcome: 'DENIED' },
      600,
    ),
    event(
      'tool-result',
      { turn: 2, kind: 'TOOL', toolUseId: 'c', tool: 'Grep', outcome: 'ERROR' },
      700,
    ),
    event(
      'submission',
      {
        turn: 3,
        kind: 'SUBMISSION',
        toolUseId: 'e',
        tool: 'mcp__skeptic__submit_finding',
        target: '18315-W1 Missing org scope',
        findingId: '18315-W1',
      },
      800,
    ),
    event(
      'submission',
      {
        turn: 3,
        kind: 'SUBMISSION',
        toolUseId: 'f',
        tool: 'mcp__skeptic__submit_hint',
        target: 'intent',
      },
      900,
    ),
    event(
      'submission',
      {
        turn: 3,
        kind: 'SUBMISSION',
        toolUseId: 'g',
        tool: 'mcp__skeptic__submit_disposition',
        target: '18315-B1 Fixed',
        findingId: '18315-B1',
      },
      1000,
    ),
    event('usage', {
      turn: 3,
      kind: 'USAGE',
      tokensIn: 40_000,
      tokensOut: 2_100,
      costUsd: 1.38,
      estimated: true,
    }),
  ]
}

function Harness({ job, events }: { job: Job; events: JobEvent[] }) {
  return <LiveTrace job={job} events={events} now={() => Date.parse('2026-12-10T10:04:05Z')} />
}

describe('the trace model', () => {
  it('counts turns, tool calls, distinct files read and submissions by kind', () => {
    const { rows, counters } = buildTrace(recorded())
    expect(counters).toMatchObject({
      turns: 3,
      toolCalls: 7,
      filesRead: 1,
      submissions: { findings: 1, hints: 1, dispositions: 1 },
      tokensIn: 40_000,
      tokensOut: 2_100,
      costUsd: 1.38,
      estimated: true,
      finished: false,
    })
    // Each tool use is one row, its outcome updating it in place: no row for usage or results
    expect(rows.map((r) => r.tool ?? r.kind)).toEqual([
      'EVENT',
      'TEXT',
      'Read',
      'Read',
      'Grep',
      'Bash',
      'mcp__skeptic__submit_finding',
      'mcp__skeptic__submit_hint',
      'mcp__skeptic__submit_disposition',
    ])
    expect(rows.find((r) => r.toolUseId === 'd')).toMatchObject({
      outcome: 'DENIED',
      traceOffset: 500,
      resultOffset: 600,
    })
  })

  it('keeps one event per sequence, in order, whatever arrives twice', () => {
    const events = recorded()
    const merged = mergeEvents(events.slice(0, 8), [
      ...events.slice(5).reverse(),
      ...events.slice(6),
    ])
    expect(merged.map((e) => e.sequence)).toEqual(events.map((e) => e.sequence))
    expect(buildTrace(merged).rows).toHaveLength(buildTrace(events).rows.length)
  })

  it('replaces the estimate with the result’s real cost', () => {
    const events = recorded()
    expect(buildTrace(events).counters).toMatchObject({ costUsd: 1.38, estimated: true })
    events.push(
      event('result', {
        turn: 9,
        kind: 'RESULT',
        target: 'success',
        tokensIn: 50_000,
        tokensOut: 3_000,
        costUsd: 2.45,
        estimated: false,
      }),
    )
    expect(buildTrace(events).counters).toMatchObject({
      costUsd: 2.45,
      estimated: false,
      finished: true,
      turns: 9,
    })
  })
  it('follows a repair call’s estimate after the first result, until its own result (wave UXb review)', () => {
    const events = recorded()
    events.push(
      event('result', { turn: 9, kind: 'RESULT', target: 'success', costUsd: 2.45 }),
      // The repair call: its usage counts every call so far, as the app seeds it
      event('usage', { turn: 10, kind: 'USAGE', costUsd: 2.9, estimated: true }),
    )
    expect(buildTrace(events).counters).toMatchObject({
      costUsd: 2.9,
      estimated: true,
      finished: false,
    })
    events.push(event('result', { turn: 11, kind: 'RESULT', target: 'success', costUsd: 3.1 }))
    expect(buildTrace(events).counters).toMatchObject({
      costUsd: 3.1,
      estimated: false,
      finished: true,
    })
  })
})

describe('LiveTrace', () => {
  it('shows the header counters and the steps', async () => {
    mountScreen(() => <Harness job={JOB} events={recorded()} />)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    const stat = (label: string) => within(trace).getByText(label).closest('div')!
    expect(stat('Model')).toHaveTextContent('opus · high')
    expect(stat('Turns')).toHaveTextContent('3')
    expect(stat('Tool calls')).toHaveTextContent('7')
    expect(stat('Files read')).toHaveTextContent('1')
    expect(stat('Submitted')).toHaveTextContent('1 finding · 1 hint · 1 disposition')
    expect(stat('Tokens')).toHaveTextContent('40k in · 2.1k out')
    expect(within(trace).getByTestId('trace-cost')).toHaveTextContent('$1.38 est.')
    expect(stat('Elapsed')).toHaveTextContent('4m 05s')

    const steps = within(trace).getAllByRole('listitem')
    expect(steps).toHaveLength(9)
    expect(steps[2]).toHaveTextContent('Read')
    expect(steps[2]).toHaveTextContent('src/A.java')
    expect(steps[2]).toHaveTextContent('ok')
    expect(steps[5]).toHaveTextContent('denied')
    expect(steps[4]).toHaveTextContent('error')
    // A submission carries the mark and links the PR's finding
    expect(within(steps[6]).getByRole('img', { name: /Written by the agent/ })).toBeInTheDocument()
    expect(within(steps[6]).getByRole('link', { name: '18315-W1' })).toHaveAttribute(
      'href',
      '/prs/18315?finding=18315-W1',
    )
    // A step still waiting for its result says so while the run is live
    expect(steps[7]).toHaveTextContent('running')
  })

  it('shows the final cost once the job has finished, with no estimate', async () => {
    const events = recorded()
    events.push(
      event('result', {
        turn: 9,
        kind: 'RESULT',
        target: 'success',
        tokensIn: 50_000,
        tokensOut: 3_000,
        costUsd: 2.45,
        estimated: false,
      }),
    )
    mountScreen(() => (
      <Harness
        job={{ ...JOB, status: 'SUCCEEDED', costUsd: 2.45, finishedAt: '2026-12-10T10:10:00Z' }}
        events={events}
      />
    ))
    const cost = await screen.findByTestId('trace-cost')
    expect(cost).toHaveTextContent('$2.45')
    expect(cost).not.toHaveTextContent('est.')
  })

  it('times a run by its run time, ticking on from when the page received it (JOB-2)', async () => {
    let clock = Date.parse('2026-12-10T10:04:05Z')
    const now = () => clock
    // 2 minutes of run time though 4m 05s passed on the wall clock: the Mac slept for the rest
    const job: Job = { ...JOB, runMs: 120_000, sleptMs: 125_000 }
    mountScreen(() => <LiveTrace job={job} events={recorded()} now={now} />)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    const elapsed = within(trace).getByText('Elapsed').closest('div')!
    expect(within(elapsed).getByTestId('job-duration')).toHaveTextContent('2m 00s')
    expect(elapsed).toHaveTextContent('paused while the Mac slept for 2 min')
    clock += 3_000
    await waitFor(
      () => expect(within(elapsed).getByTestId('job-duration')).toHaveTextContent('2m 03s'),
      { timeout: 3_000 },
    )
  })

  it('times a run from before JOB-2 by the wall clock', async () => {
    mountScreen(() => (
      <Harness
        job={{ ...JOB, status: 'SUCCEEDED', finishedAt: '2026-12-10T10:10:00Z' }}
        events={recorded()}
      />
    ))
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    const elapsed = within(trace).getByText('Elapsed').closest('div')!
    expect(elapsed).toHaveTextContent('10m 00s')
    expect(elapsed).not.toHaveTextContent('slept')
  })

  it('opens a step’s input and result from the trace, as plain text and never its thinking', async () => {
    const lines = [
      {
        byteOffset: 100,
        text: JSON.stringify({
          type: 'assistant',
          message: {
            content: [
              { type: 'thinking', thinking: 'SECRET THOUGHTS' },
              { type: 'tool_use', id: 'a', name: 'Read', input: { file_path: `/repo/${HOSTILE}` } },
            ],
          },
        }),
      },
      {
        byteOffset: 200,
        text: JSON.stringify({
          type: 'user',
          message: {
            content: [{ type: 'tool_result', tool_use_id: 'a', content: `line 1\n${HOSTILE}` }],
          },
        }),
      },
    ]
    server.use(
      http.get('/api/jobs/:id/trace', ({ request }) => {
        const from = Number(new URL(request.url).searchParams.get('fromByte'))
        const line = lines.find((l) => l.byteOffset === from)
        return HttpResponse.json({
          fromByte: from,
          toByte: from + 10,
          totalBytes: 1000,
          lines: line ? [line] : [],
        })
      }),
    )
    mountScreen(() => <Harness job={JOB} events={recorded()} />)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    const read = within(trace).getAllByRole('listitem')[2]
    const toggle = within(read).getByRole('button')
    expect(toggle).toHaveAttribute('aria-expanded', 'false')
    fireEvent.click(toggle)
    expect(toggle).toHaveAttribute('aria-expanded', 'true')
    const input = await within(read).findByText(/"file_path"/)
    expect(input.tagName).toBe('PRE')
    expect(within(read).getByText(/^line 1/).tagName).toBe('PRE')
    expect(read.textContent).not.toContain('SECRET THOUGHTS')
    expect(read.textContent).toContain('<img src=x onerror=alert(1)>')
    expectInert(read)
  })

  it('renders hostile trace targets, tools and finding ids as text', async () => {
    sequence = 0
    const events = [
      event('tool-use', {
        turn: 1,
        kind: 'TOOL',
        toolUseId: 'x',
        tool: '<b>Read</b>',
        target: HOSTILE,
      }),
      event('submission', {
        turn: 1,
        kind: 'SUBMISSION',
        toolUseId: 'y',
        tool: 'mcp__skeptic__submit_finding',
        target: HOSTILE,
        findingId: 'javascript:alert(1)',
      }),
      event('text', { turn: 1, kind: 'TEXT', target: HOSTILE }),
      { ...event('review-outcome'), summary: HOSTILE },
    ]
    mountScreen(() => <Harness job={JOB} events={events} />)
    const trace = await screen.findByRole('region', { name: 'Agent trace' })
    expect(trace.textContent).toContain('<img src=x onerror=alert(1)><script>alert(2)</script>')
    expect(trace.textContent).toContain('\u001b[31mred')
    expect(trace.textContent).toContain('<b>Read</b>')
    expectInert(trace)
    // The finding link goes to the PR page with the id as a query value, never as a URL of its own
    const link = within(trace).getByRole('link', { name: 'javascript:alert(1)' })
    expect(link.getAttribute('href')).toMatch(/^\/prs\/18315\?finding=/)
  })

  it('follows the end, offers a jump to the latest once the user scrolls up', async () => {
    const all = recorded()
    let add: (n: number) => void = () => {}
    function Growing() {
      const [count, setCount] = useState(6)
      add = (n) => setCount((c) => c + n)
      return <Harness job={JOB} events={all.slice(0, count)} />
    }
    mountScreen(Growing)
    const list = await screen.findByRole('list', { name: 'Steps' })
    Object.defineProperty(list, 'scrollHeight', { configurable: true, value: 1000 })
    Object.defineProperty(list, 'clientHeight', { configurable: true, value: 200 })
    act(() => add(1))
    expect(list.scrollTop).toBe(1000)
    expect(screen.queryByRole('button', { name: /Jump to latest/ })).toBeNull()

    list.scrollTop = 100
    fireEvent.scroll(list)
    act(() => add(3))
    expect(list.scrollTop).toBe(100)
    const jump = screen.getByRole('button', { name: /Jump to latest \(\d+ new\)/ })
    fireEvent.click(jump)
    expect(list.scrollTop).toBe(1000)
    expect(screen.queryByRole('button', { name: /Jump to latest/ })).toBeNull()
  })
})

describe('trace slices', () => {
  it('cuts at 4 KB between characters', () => {
    const capped = capBytes('é'.repeat(3000))
    expect(capped.cut).toBe(true)
    expect(new TextEncoder().encode(capped.text).length).toBeLessThanOrEqual(4096)
    expect(capped.text).not.toContain('�')
    expect(capBytes('short')).toEqual({ text: 'short', cut: false })
  })

  it('reads only the step’s own block from a line', () => {
    const line = JSON.stringify({
      message: {
        content: [
          { type: 'thinking', thinking: 'no' },
          { type: 'text', text: 'Hello' },
          { type: 'tool_use', id: 'q', name: 'Grep', input: { pattern: 'x' } },
        ],
      },
    })
    expect(stepText(line, 'text')).toBe('Hello')
    expect(stepText(line, 'input', 'q')).toContain('"pattern": "x"')
    expect(stepText(line, 'input', 'other')).toBeUndefined()
    expect(stepText('not json', 'text')).toBeUndefined()
  })
})
