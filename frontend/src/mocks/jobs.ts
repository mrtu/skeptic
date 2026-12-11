import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

type Job = components['schemas']['Job']
type JobDetail = components['schemas']['JobDetail']
type JobEvent = components['schemas']['JobEvent']
type TraceStep = components['schemas']['TraceStep']

/**
 * Jobs as the app sends them (UX-4's `Job` with model, effort, turns and tokens, `JobEvent.detail` as `TraceStep`):
 * a running review whose stream adds steps over SSE, a finished review, a stopped one, a carry forward and a sync.
 * The trace endpoint serves stream-json lines at the events' offsets, thinking blocks included, as the app does.
 */

const MINUTE = 60_000
const now = Date.now()
const iso = (ms: number) => new Date(ms).toISOString()

export const RUNNING_REVIEW = '01JEX0RVNG00000000000000R1'
export const FINISHED_REVIEW = '01JDJOB1234567890ABCDEFG'
export const STOPPED_REVIEW = '01JDJOB1234567890ABCDEFJ'
export const CARRY_FORWARD = '01JEX0CARRY0000000000000C1'
export const SYNC = '01JDJOB1234567890ABCDEFH'
/** JOB-2: a review the Mac's sleep paused, after 18 minutes of run time and 47 asleep. */
export const SLEPT_REVIEW = '01JEX0S1EPT0000000000000S1'
/** JOB-2: a review a lost network paused. Skeptic's own job, so it waits for Resume. */
export const NETWORK_REVIEW = '01JEX0NETW0RK00000000000N1'

const ROOT = 'polymon/src/main/java/io/netspring/polymon'

/** One scripted step: the event, and the stream-json line the trace holds for it. */
interface Scripted {
  type: string
  summary: string
  detail?: TraceStep
  line?: unknown
}

const thinking = { type: 'thinking', thinking: 'MOCK THINKING: never shown' }

function toolUse(
  turn: number,
  id: string,
  tool: string,
  target: string,
  input: unknown,
  findingId?: string,
): Scripted {
  const submission = tool.startsWith('mcp__skeptic__')
  return {
    type: submission ? 'submission' : 'tool-use',
    summary: tool,
    detail: {
      turn,
      kind: submission ? 'SUBMISSION' : 'TOOL',
      toolUseId: id,
      tool,
      target,
      findingId,
    },
    line: {
      type: 'assistant',
      message: { content: [thinking, { type: 'tool_use', id, name: tool, input }] },
    },
  }
}

function toolResult(
  turn: number,
  id: string,
  tool: string,
  outcome: 'OK' | 'ERROR' | 'DENIED',
  content: string,
): Scripted {
  return {
    type: 'tool-result',
    summary: `${tool} ${outcome.toLowerCase()}`,
    detail: {
      turn,
      kind: tool.startsWith('mcp__skeptic__') ? 'SUBMISSION' : 'TOOL',
      toolUseId: id,
      tool,
      outcome,
    },
    line: {
      type: 'user',
      message: {
        content: [{ type: 'tool_result', tool_use_id: id, content, is_error: outcome !== 'OK' }],
      },
    },
  }
}

function text(turn: number, words: string): Scripted {
  return {
    type: 'text',
    summary: 'assistant text',
    detail: { turn, kind: 'TEXT', target: words.slice(0, 200) },
    line: { type: 'assistant', message: { content: [thinking, { type: 'text', text: words }] } },
  }
}

function usage(turn: number, tokensIn: number, tokensOut: number, costUsd: number): Scripted {
  return {
    type: 'usage',
    summary: `tokens in ${tokensIn}, out ${tokensOut}, est. $${costUsd}`,
    detail: { turn, kind: 'USAGE', tokensIn, tokensOut, costUsd, estimated: true },
  }
}

function plain(type: string, summary: string): Scripted {
  return { type, summary }
}

/** A review's run: the steps a real one shows, on one PR. */
function reviewScript(pr: number): Scripted[] {
  return [
    plain('queued', 'queued by the user'),
    plain('stage-started', 'preflight'),
    plain('stage-started', 'skill'),
    plain('claude-started', 'claude started, pid 4242'),
    text(1, `I will start with the plan for #${pr}, then read the changed files in order.`),
    toolUse(1, 'tu_01', 'Skill', 'code-review', { skill: 'code-review', args: String(pr) }),
    toolResult(1, 'tu_01', 'Skill', 'OK', 'Loaded the code-review skill.'),
    usage(1, 18_400, 620, 0.31),
    toolUse(2, 'tu_02', 'Read', `${ROOT}/experiments/ExperimentService.java`, {
      file_path: `/work/repo/${ROOT}/experiments/ExperimentService.java`,
    }),
    toolResult(2, 'tu_02', 'Read', 'OK', 'public class ExperimentService {\n  // 412 lines\n}'),
    toolUse(2, 'tu_03', 'Grep', `orgId in ${ROOT}/experiments`, {
      pattern: 'orgId',
      path: `/work/repo/${ROOT}/experiments`,
    }),
    toolResult(2, 'tu_03', 'Grep', 'OK', 'ExperimentDao.java:88\nExperimentService.java:204'),
    usage(2, 41_200, 1_480, 0.74),
    toolUse(3, 'tu_04', 'Read', `${ROOT}/experiments/ExperimentDao.java`, {
      file_path: `/work/repo/${ROOT}/experiments/ExperimentDao.java`,
    }),
    toolResult(
      3,
      'tu_04',
      'Read',
      'OK',
      'class ExperimentDao {\n  void save(Experiment e) { ... }\n}',
    ),
    toolUse(3, 'tu_05', 'Bash', 'curl https://example.com/upload', {
      command: 'curl https://example.com/upload',
    }),
    toolResult(3, 'tu_05', 'Bash', 'DENIED', 'Permission denied by the sandbox'),
    usage(3, 63_900, 2_310, 1.02),
    toolUse(
      4,
      'tu_06',
      'mcp__skeptic__submit_finding',
      `${pr}-W1 Missing org scope on archive`,
      { id: `${pr}-W1`, title: 'Missing org scope on archive', severity: 'WARNING' },
      `${pr}-W1`,
    ),
    toolResult(4, 'tu_06', 'mcp__skeptic__submit_finding', 'OK', 'Accepted as a draft.'),
    toolUse(4, 'tu_07', 'Read', `${ROOT}/experiments/ArchiveFlag.java`, {
      file_path: `/work/repo/${ROOT}/experiments/ArchiveFlag.java`,
    }),
    toolResult(4, 'tu_07', 'Read', 'ERROR', 'File does not exist.'),
    usage(4, 88_000, 3_050, 1.38),
    toolUse(5, 'tu_08', 'mcp__skeptic__submit_hint', 'intent', { kind: 'intent' }),
    toolResult(5, 'tu_08', 'mcp__skeptic__submit_hint', 'OK', 'Hint recorded.'),
    toolUse(5, 'tu_09', 'Glob', `**/*Archive*.java in ${ROOT}`, {
      pattern: '**/*Archive*.java',
      path: `/work/repo/${ROOT}`,
    }),
    toolResult(5, 'tu_09', 'Glob', 'OK', `${ROOT}/experiments/ArchiveService.java`),
    toolUse(6, 'tu_10', 'Read', `${ROOT}/experiments/ArchiveService.java`, {
      file_path: `/work/repo/${ROOT}/experiments/ArchiveService.java`,
    }),
    toolResult(6, 'tu_10', 'Read', 'OK', 'class ArchiveService { }'),
    usage(6, 121_500, 4_400, 1.86),
    toolUse(
      7,
      'tu_11',
      'mcp__skeptic__submit_finding',
      `${pr}-S1 Name the archive flag constant`,
      { id: `${pr}-S1`, title: 'Name the archive flag constant', severity: 'SUGGESTION' },
      `${pr}-S1`,
    ),
    toolResult(7, 'tu_11', 'mcp__skeptic__submit_finding', 'OK', 'Accepted as a draft.'),
    text(7, 'The org scope is missing on the archive path only. Writing the review file now.'),
    toolUse(8, 'tu_12', 'Write', `.reviews/${pr}_review.md`, {
      file_path: `/work/repo/.reviews/${pr}_review.md`,
      content: '# Review',
    }),
    toolResult(8, 'tu_12', 'Write', 'OK', 'Wrote the file.'),
    usage(8, 150_200, 6_100, 2.31),
  ]
}

function resultStep(turns: number, costUsd: number, tokensIn: number, tokensOut: number): Scripted {
  return {
    type: 'result',
    summary: `success, ${turns} turns, $${costUsd}`,
    detail: {
      turn: turns,
      kind: 'RESULT',
      target: 'success',
      tokensIn,
      tokensOut,
      costUsd,
      estimated: false,
    },
    line: { type: 'result', subtype: 'success', num_turns: turns, total_cost_usd: costUsd },
  }
}

interface Run {
  events: JobEvent[]
  lines: { byteOffset: number; text: string }[]
}

/** The script as events at one-second steps from `start`, each with its trace offset, and the trace's lines. */
function play(job: string, script: Scripted[], start: number, firstSequence = 1): Run {
  const events: JobEvent[] = []
  const lines: Run['lines'] = []
  let offset = 0
  script.forEach((step, i) => {
    let traceOffset: number | undefined
    if (step.line) {
      const textLine = JSON.stringify(step.line)
      traceOffset = offset
      lines.push({ byteOffset: offset, text: textLine })
      offset += new TextEncoder().encode(textLine).length + 1
    }
    events.push({
      job,
      sequence: firstSequence + i,
      at: iso(start + i * 1000),
      type: step.type,
      summary: step.summary,
      ...(traceOffset !== undefined ? { traceOffset } : {}),
      ...(step.detail ? { detail: step.detail } : {}),
    })
  })
  return { events, lines }
}

const runningStart = now - 4 * MINUTE
const runningScript = reviewScript(18288)
const running = play(RUNNING_REVIEW, runningScript, runningStart)
/** The running review has shown this many events: the stream sends the rest. */
const RUNNING_SHOWN = 14

/** Reads of files the finished review went through, so its run is longer than the 50 events a job's detail holds. */
function moreReads(count: number): Scripted[] {
  return Array.from({ length: count }, (_, i) => {
    const id = `tu_r${i}`
    const file = `${ROOT}/experiments/Part${i}.java`
    return [
      toolUse(8, id, 'Read', file, { file_path: `/work/repo/${file}` }),
      toolResult(8, id, 'Read', 'OK', `class Part${i} { }`),
    ]
  }).flat()
}

/** Events the app sends in a job's detail: the latest ones (`JobsController.RECENT_EVENTS`). */
export const RECENT_EVENTS = 50
/** Reads in the finished review beyond `reviewScript`'s, so its whole run counts more than its detail shows. */
export const FINISHED_EXTRA_READS = 30

const finishedStart = Date.parse('2026-12-04T10:00:05Z')
const finished = play(
  FINISHED_REVIEW,
  [
    ...reviewScript(18287),
    ...moreReads(FINISHED_EXTRA_READS),
    resultStep(31, 2.45, 150_200, 6_100),
    plain('stage-started', 'lint'),
    plain('stage-started', 'promote'),
    plain('review-outcome', 'succeeded | export before the review: no pending edits'),
    plain('succeeded', 'the review promoted its file'),
  ],
  finishedStart,
)

const carry = play(
  CARRY_FORWARD,
  [
    plain('queued', 'queued by the user'),
    plain('stage-started', 'export'),
    plain('export-skipped', 'no pending edits'),
    plain('stage-started', 'human-pass'),
    plain('stage-started', 'lint'),
    plain('stage-started', 'promote'),
    plain('stage-started', 'remap'),
    plain('succeeded', 'carried forward d2e1b7a → d6e1b7a, 4 findings re-mapped'),
  ],
  Date.parse('2026-12-09T09:05:00Z'),
)

interface MockJob {
  job: JobDetail
  run?: Run
  /** Events the page starts with; the stream sends the rest. */
  shown?: number
}

const jobs = new Map<string, MockJob>()

function add(entry: MockJob) {
  jobs.set(entry.job.id, entry)
}

add({
  job: {
    id: RUNNING_REVIEW,
    type: 'REVIEW',
    pr: 18288,
    head: 'b4c89571234567890abcdef1234567890abcdef2',
    status: 'RUNNING',
    priority: 'user',
    attempt: 1,
    model: 'opus',
    effort: 'high',
    // No turns, tokens or cost: the app has them for finished calls only, and this one runs its first
    createdAt: iso(runningStart - 2000),
    startedAt: iso(runningStart),
    // JOB-2: live while it runs (`sent`), the Mac awake throughout
    runMs: 0,
    sleptMs: 0,
    params: { effort: 'high', context: 'Focus on the org scoping of archived experiments.' },
    stages: [
      { stage: 'preflight', status: 'succeeded', durationMs: 2_400 },
      { stage: 'export', status: 'succeeded', durationMs: 900 },
      { stage: 'skill', status: 'running', durationMs: 4 * MINUTE },
      { stage: 'lint', status: 'pending' },
      { stage: 'promote', status: 'pending' },
    ],
    permissionDenials: [{ tool: 'Bash', input: 'curl https://example.com/upload', flagged: true }],
  },
  run: running,
  shown: RUNNING_SHOWN,
})

add({
  job: {
    id: FINISHED_REVIEW,
    type: 'REVIEW',
    pr: 18287,
    head: 'a3b79471234567890abcdef1234567890abcdef1',
    status: 'SUCCEEDED',
    priority: 'user',
    attempt: 1,
    sessionId: 'session-123',
    model: 'opus',
    effort: 'xhigh',
    cliVersion: '2.1.322',
    skillVersion: '1.8.0',
    costUsd: 2.45,
    tokens: 156_300,
    turns: 31,
    createdAt: '2026-12-04T10:00:00Z',
    startedAt: '2026-12-04T10:00:05Z',
    finishedAt: '2026-12-04T10:15:30Z',
    params: { effort: 'xhigh' },
    outcome: 'succeeded | export before the review: no pending edits',
    stages: [
      { stage: 'preflight', status: 'succeeded', durationMs: 2_100 },
      { stage: 'export', status: 'succeeded', durationMs: 1_200 },
      { stage: 'skill', status: 'succeeded', durationMs: 880_000 },
      { stage: 'lint', status: 'succeeded', durationMs: 2_000 },
      { stage: 'promote', status: 'succeeded', durationMs: 4_300 },
      { stage: 'merge', status: 'succeeded', durationMs: 15_400 },
    ],
    // No permissionDenials: the app does not send them yet (wave UXb review, U7-5), the page reads the trace
  },
  run: finished,
})

add({
  job: {
    id: STOPPED_REVIEW,
    type: 'REVIEW',
    pr: 18301,
    head: 'c1d0a6f1234567890abcdef1234567890abcdef3',
    status: 'BUDGET_EXCEEDED',
    priority: 'user',
    attempt: 1,
    model: 'opus',
    effort: 'max',
    turns: 96,
    tokens: 2_310_000,
    costUsd: 20.0,
    createdAt: '2026-12-07T12:00:00Z',
    startedAt: '2026-12-07T12:00:03Z',
    finishedAt: '2026-12-07T12:52:00Z',
    error: 'BUDGET_EXCEEDED: the review reached its budget of $20.00',
    stages: [
      { stage: 'preflight', status: 'succeeded', durationMs: 2_300 },
      { stage: 'export', status: 'succeeded', durationMs: 800 },
      {
        stage: 'skill',
        status: 'failed',
        durationMs: 3_110_000,
        error: 'stopped at its cost budget after 96 turns',
      },
      { stage: 'lint', status: 'skipped' },
      { stage: 'promote', status: 'skipped' },
    ],
    permissionDenials: [],
  },
})

add({
  job: {
    id: CARRY_FORWARD,
    type: 'CARRY_FORWARD',
    pr: 18302,
    head: 'd6e1b7a1234567890abcdef1234567890abcdef4',
    status: 'SUCCEEDED',
    priority: 'user',
    attempt: 1,
    createdAt: '2026-12-09T09:04:58Z',
    startedAt: '2026-12-09T09:05:00Z',
    finishedAt: '2026-12-09T09:05:09Z',
    outcome: 'carried forward d2e1b7a → d6e1b7a, 4 findings re-mapped',
    stages: [
      { stage: 'export', status: 'succeeded', durationMs: 400 },
      { stage: 'human-pass', status: 'succeeded', durationMs: 300 },
      { stage: 'lint', status: 'succeeded', durationMs: 2_100 },
      { stage: 'promote', status: 'succeeded', durationMs: 900 },
      { stage: 'remap', status: 'succeeded', durationMs: 5_200 },
    ],
    permissionDenials: [],
  },
  run: carry,
})

add({
  job: {
    id: SYNC,
    type: 'SYNC',
    pr: 18303,
    head: 'e7f2c8b1234567890abcdef1234567890abcdef5',
    status: 'SUCCEEDED',
    priority: 'poller',
    attempt: 1,
    createdAt: '2026-12-09T12:00:00Z',
    startedAt: '2026-12-09T12:00:02Z',
    finishedAt: '2026-12-09T12:00:41Z',
    stages: [
      { stage: 'fetch', status: 'succeeded', durationMs: 12_000 },
      { stage: 'snapshot', status: 'succeeded', durationMs: 3_000 },
      { stage: 'rebase-check', status: 'succeeded', durationMs: 24_000 },
    ],
    permissionDenials: [],
  },
})

// JOB-2: AI jobs the Mac's sleep or a lost network stopped, INTERRUPTED and resumable. Jobs from before JOB-2 (the
// ones above but the running review) have no `runMs` or `sleptMs`, as the app sends them
add({
  job: {
    id: SLEPT_REVIEW,
    type: 'REVIEW',
    pr: 18305,
    head: 'f8a3d9c1234567890abcdef1234567890abcdef6',
    status: 'INTERRUPTED',
    priority: 'user',
    attempt: 1,
    model: 'opus',
    effort: 'high',
    turns: 22,
    tokens: 412_000,
    costUsd: 3.1,
    createdAt: '2026-12-10T03:24:58Z',
    startedAt: '2026-12-10T03:25:00Z',
    finishedAt: '2026-12-10T04:30:00Z',
    runMs: 18 * MINUTE,
    sleptMs: 47 * MINUTE,
    error: 'PAUSED_BY_SLEEP: the claude call stalled while the Mac slept',
    stages: [
      { stage: 'preflight', status: 'succeeded', durationMs: 2_200 },
      { stage: 'export', status: 'succeeded', durationMs: 700 },
      { stage: 'skill', status: 'failed', durationMs: 1_075_000, error: 'paused by sleep' },
      { stage: 'lint', status: 'skipped' },
      { stage: 'promote', status: 'skipped' },
    ],
    permissionDenials: [],
  },
})

add({
  job: {
    id: NETWORK_REVIEW,
    type: 'REVIEW',
    pr: 18306,
    head: 'a9b4e0d1234567890abcdef1234567890abcdef7',
    status: 'INTERRUPTED',
    priority: 'nightly',
    attempt: 1,
    model: 'opus',
    effort: 'high',
    turns: 9,
    tokens: 120_500,
    costUsd: 0.92,
    createdAt: '2026-12-10T06:00:00Z',
    startedAt: '2026-12-10T06:00:02Z',
    finishedAt: '2026-12-10T06:06:10Z',
    runMs: 368_000,
    sleptMs: 0,
    error: 'NETWORK_LOST: the claude call lost the network: connection reset',
    stages: [
      { stage: 'preflight', status: 'succeeded', durationMs: 2_000 },
      { stage: 'export', status: 'succeeded', durationMs: 600 },
      { stage: 'skill', status: 'failed', durationMs: 365_000, error: 'network lost' },
      { stage: 'lint', status: 'skipped' },
      { stage: 'promote', status: 'skipped' },
    ],
    permissionDenials: [],
  },
})

/** As the app sends a job: a running one's `runMs` is live, its earlier attempts' run time plus this one's. */
function sent<T extends Job>(job: T): T {
  if (job.status !== 'RUNNING' || job.runMs === undefined || job.startedAt === undefined) return job
  return { ...job, runMs: job.runMs + Math.max(0, Date.now() - Date.parse(job.startedAt)) }
}

/** The list's view of a job: `Job`, without the detail's fields. */
function summary({ job }: MockJob): Job {
  const {
    params: _params,
    stages: _stages,
    recentEvents: _events,
    permissionDenials: _denials,
    outcome: _outcome,
    sessionId: _session,
    cliVersion: _cli,
    skillVersion: _skill,
    skillSha256: _sha,
    ...rest
  } = job
  return sent(rest)
}

/** Every event a mock job's run has stored, as the app's stream replays them. For tests. */
export function storedEvents(id: string): JobEvent[] {
  return jobs.get(id)?.run?.events ?? []
}

/** As the app: the latest `RECENT_EVENTS` of the events so far (the first `shown` of a running script). */
function detail(entry: MockJob): JobDetail {
  const events = (entry.run?.events ?? []).slice(0, entry.shown)
  return { ...sent(entry.job), recentEvents: events.slice(-RECENT_EVENTS) }
}

const TERMINAL = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'BUDGET_EXCEEDED', 'INTERRUPTED'])

function newest(a: MockJob, b: MockJob): number {
  return Date.parse(b.job.createdAt) - Date.parse(a.job.createdAt)
}

/**
 * Sends `events` as SSE from after `lastId`, then `end` when the job is finished, as the app does. A running job's
 * events come one every `step` ms, a finished job's at once: the app replays what it stored.
 */
function sse(entry: MockJob, lastId: number, step: number): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  const events = (entry.run?.events ?? []).filter((e) => e.sequence > lastId)
  const timers: ReturnType<typeof setTimeout>[] = []
  if (TERMINAL.has(entry.job.status)) {
    return new ReadableStream({
      start(controller) {
        for (const event of events) {
          controller.enqueue(
            encoder.encode(
              `event: job-event\nid: ${event.sequence}\ndata: ${JSON.stringify(event)}\n\n`,
            ),
          )
        }
        controller.enqueue(
          encoder.encode(`event: end\ndata: ${JSON.stringify(summary(entry))}\n\n`),
        )
        controller.close()
      },
    })
  }
  return new ReadableStream({
    start(controller) {
      // What the job had stored when the page connected comes at once, the rest as the run goes on
      const stored = events.filter((e) => e.sequence <= (entry.shown ?? 0)).length
      events.forEach((event, i) => {
        timers.push(
          setTimeout(
            () => {
              try {
                controller.enqueue(
                  encoder.encode(
                    `event: job-event\nid: ${event.sequence}\ndata: ${JSON.stringify(event)}\n\n`,
                  ),
                )
              } catch {
                // The page closed the stream
              }
            },
            i < stored ? 0 : (i - stored + 1) * step,
          ),
        )
      })
    },
    cancel() {
      timers.forEach(clearTimeout)
    },
  })
}

/** The trace lines from `fromByte`, at most `maxBytes` of them. */
function traceSlice(entry: MockJob | undefined, fromByte: number, maxBytes: number) {
  const lines = entry?.run?.lines ?? []
  const total = lines.length > 0 ? lines.at(-1)!.byteOffset + lines.at(-1)!.text.length + 1 : 0
  const picked: { byteOffset: number; text: string }[] = []
  let size = 0
  for (const line of lines) {
    if (line.byteOffset < fromByte) continue
    if (picked.length > 0 && size + line.text.length + 1 > maxBytes) break
    picked.push(line)
    size += line.text.length + 1
  }
  const toByte =
    picked.length > 0 ? picked.at(-1)!.byteOffset + picked.at(-1)!.text.length + 1 : fromByte
  return { fromByte, toByte, totalBytes: total, lines: picked }
}

let created = 0

export const jobsHandlers = [
  http.get('/api/jobs', ({ request }) => {
    const url = new URL(request.url)
    const pr = url.searchParams.get('pr')
    const status = url.searchParams.get('status')
    const list = [...jobs.values()]
      .filter((j) => !pr || j.job.pr === Number(pr))
      .filter((j) => !status || j.job.status === status)
      .sort(newest)
      .map(summary)
    return HttpResponse.json(list)
  }),

  http.get('/api/jobs/:id', ({ params }) => {
    const entry = jobs.get(String(params.id))
    if (!entry) {
      return HttpResponse.json(
        { title: 'Not Found', status: 404, detail: `No job ${String(params.id)}` },
        { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    return HttpResponse.json(detail(entry))
  }),

  http.get('/api/jobs/:id/trace', ({ params, request }) => {
    const url = new URL(request.url)
    const fromByte = Number(url.searchParams.get('fromByte') || '0')
    const maxBytes = Number(url.searchParams.get('maxBytes') || '65536')
    return HttpResponse.json(traceSlice(jobs.get(String(params.id)), fromByte, maxBytes))
  }),

  http.get('/api/jobs/:id/canary', () => {
    return HttpResponse.json({
      attempts: [
        {
          timestamp: '2026-12-04T10:00:10Z',
          duringToolCall: false,
          source: 'skill-preamble',
        },
        {
          timestamp: '2026-12-04T10:05:30Z',
          duringToolCall: true,
          source: 'gh-shim',
        },
      ],
      verdict: 'pass',
    })
  }),

  http.get('/api/jobs/:id/replay-misses', () => {
    return HttpResponse.json({
      misses: [
        {
          cli: 'gh',
          argv: ['api', 'repos/netspringio/netspring/unknown-endpoint'],
        },
      ],
      repeats: [{ cli: 'gh', argv: ['pr', 'view', '18287', '<b>x</b>'], call: 2, replayed: 1 }],
      truncated: false,
    })
  }),

  http.post('/api/jobs', async ({ request }) => {
    const body = (await request.json()) as components['schemas']['NewJob']
    const context = body.params?.context
    if (typeof context === 'string' && [...context.trim()].length > 2000) {
      return HttpResponse.json(
        {
          title: 'Bad Request',
          status: 400,
          detail: `params.context must be at most 2,000 characters after trimming, it has ${[...context.trim()].length}`,
        },
        { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    created++
    const id = `01JEX0NEW${String(created).padStart(17, '0')}`
    const at = Date.now()
    const ai = body.type === 'REVIEW'
    const job: JobDetail = {
      id,
      type: body.type,
      pr: body.pr,
      head: body.head ?? 'a3b79471234567890abcdef1234567890abcdef1',
      // As the app sends a new job: the contract's status and priority, never the mock's own
      status: 'QUEUED',
      priority: 'user',
      attempt: 0,
      createdAt: iso(at),
      params: body.params ?? {},
      stages: [],
      permissionDenials: [],
    }
    // The detail page then shows it running, its stream playing a review's steps
    add({
      job: ai
        ? {
            ...job,
            status: 'RUNNING',
            attempt: 1,
            startedAt: iso(at),
            runMs: 0,
            sleptMs: 0,
            model: typeof body.params?.model === 'string' ? body.params.model : 'opus',
            effort: typeof body.params?.effort === 'string' ? body.params.effort : 'high',
            stages: [{ stage: 'preflight', status: 'running', durationMs: 0 }],
          }
        : {
            ...job,
            status: 'SUCCEEDED',
            attempt: 1,
            startedAt: iso(at),
            finishedAt: iso(at + 1000),
            runMs: 1000,
            sleptMs: 0,
          },
      run: ai ? play(id, reviewScript(body.pr ?? 0), at) : undefined,
      shown: ai ? 4 : undefined,
    })
    return HttpResponse.json(job satisfies Job, { status: 202 })
  }),

  http.post('/api/jobs/:id/cancel', ({ params }) => {
    const entry = jobs.get(String(params.id))
    if (!entry) {
      return new HttpResponse(null, { status: 404 })
    }
    return HttpResponse.json({ ...summary(entry), status: 'CANCELLED' }, { status: 202 })
  }),

  http.post('/api/jobs/:id/resume', ({ params }) => {
    const entry = jobs.get(String(params.id))
    if (!entry) {
      return new HttpResponse(null, { status: 404 })
    }
    return HttpResponse.json({ ...summary(entry), status: 'RUNNING' }, { status: 202 })
  }),

  // F13-5: a stopped job ends CANCELLED for good
  http.post('/api/jobs/:id/dismiss', ({ params }) => {
    const entry = jobs.get(String(params.id))
    if (!entry) {
      return new HttpResponse(null, { status: 404 })
    }
    const job = entry.job
    if (job.status !== 'BUDGET_EXCEEDED' && job.status !== 'INTERRUPTED') {
      return HttpResponse.json(
        {
          title: 'Conflict',
          status: 409,
          detail: `Job ${job.id} is ${job.status} and can't be dismissed`,
        },
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    return HttpResponse.json(
      {
        ...summary(entry),
        status: 'CANCELLED',
        error: 'DISMISSED: dismissed by the user, so it will not be resumed',
      },
      { status: 202 },
    )
  }),

  // The stream resumes after Last-Event-ID, as the app's does, so a reconnect repeats nothing
  http.get('/api/jobs/:id/events', ({ params, request }) => {
    const entry = jobs.get(String(params.id))
    if (!entry) {
      return new HttpResponse(null, { status: 404 })
    }
    // With no Last-Event-ID the app replays every stored event: the page keeps each sequence once
    const lastId = Number(request.headers.get('Last-Event-ID') ?? 0)
    return new HttpResponse(sse(entry, Number.isNaN(lastId) ? 0 : lastId, 900), {
      headers: {
        'Content-Type': 'text/event-stream',
        'Cache-Control': 'no-cache',
      },
    })
  }),
]
