import { http, HttpResponse, type HttpHandler } from 'msw'
import type { components } from '../api/schema'

type Schemas = components['schemas']
type SinceLastReview = Schemas['SinceLastReview']
type PrDetail = Schemas['PrDetail']
type ReviewRun = Schemas['ReviewRun']
type JobDetail = Schemas['JobDetail']
type JobEvent = Schemas['JobEvent']

/**
 * Mocks for re-reviews on the PR page (UX-9): `GET /api/prs/{n}/since` (`SinceLastReview`) for the PRs of `prs.ts`
 * that have a review, and two PRs whose next action is VIEW for a reason other than a running job: #18305, whose
 * review stopped at its budget and can be resumed (`resumeJob`), and #18306, rebased but with a review file that
 * fails the linter (`failsLint`). Commit subjects, authors and titles are hostile in places: they must stay text.
 */

const problem = (status: number, title: string, detail: string) =>
  HttpResponse.json(
    { title, status, detail },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  )

/** A commit subject that would run script if it were ever HTML, with a bidi override. */
export const HOSTILE_SUBJECT =
  '<img src=x onerror="window.__rrXss=true"> fix: scope by org ‮evil‬ [x](javascript:alert(1))'
export const HOSTILE_TITLE = '<script>window.__rrXss=true</script> Archive leaks across orgs'

/** The keys `findings.ts` serves for every PR: the since findings join them for who wrote each one. */
const KEYS = {
  W1: '01JDABCDEF1234567890ABCDEFG',
  W2: '01JDABCDEF1234567890ABCDEFH',
  B1: '01JDABCDEF1234567890ABCDEFI',
  LOST: '01JEX0GQNE0000000000000001',
  FIXED: '01JEX0F1XED000000000000001',
}

const iso = (s: string) => new Date(s).toISOString()

const since: Record<number, SinceLastReview> = {
  // Current: the review is of the latest head, so nothing changed
  18287: {
    from: 'a3b79471234567890abcdef1234567890abcdef1',
    to: 'a3b79471234567890abcdef1234567890abcdef1',
    commits: [],
    truncated: false,
    files: [],
    findings: [
      {
        key: KEYS.W1,
        fileId: '18287-W1',
        severity: 'WARNING',
        title: 'Incomplete validation',
        status: 'OPEN',
        anchorState: 'UNCHANGED',
      },
    ],
  },
  // Stale: three commits with real changes since the review
  18301: {
    from: 'c1d0a6f1234567890abcdef1234567890abcdef3',
    to: 'c5d0a6f1234567890abcdef1234567890abcdef3',
    rebase: {
      from: 'c1d0a6f1234567890abcdef1234567890abcdef3',
      to: 'c5d0a6f1234567890abcdef1234567890abcdef3',
      result: 'SUBSTANTIVE',
      recordedAt: '2026-12-08T15:00:00Z',
    },
    commits: [
      {
        sha: 'c2a1f001234567890abcdef1234567890abcd001',
        subject: 'Scope the experiment DAO by org',
        author: 'ana',
        committedAt: iso('2026-12-08T13:40:00Z'),
      },
      {
        sha: 'c3b2f001234567890abcdef1234567890abcd002',
        subject: HOSTILE_SUBJECT,
        author: '<b>mallory</b>',
        committedAt: iso('2026-12-08T14:10:00Z'),
      },
      {
        sha: 'c5d0a6f1234567890abcdef1234567890abcdef3',
        subject: 'Address review: drop the unbounded query',
        author: 'ana',
        committedAt: iso('2026-12-08T14:55:00Z'),
      },
    ],
    truncated: false,
    files: [
      {
        path: 'polymon/handlers/ExperimentHandler.java',
        change: 'MODIFIED',
        additions: 12,
        deletions: 4,
      },
      {
        path: 'polymon/handlers/ValidationService.java',
        change: 'MODIFIED',
        additions: 3,
        deletions: 9,
      },
      { path: 'polymon/db/OrgScope.java', change: 'ADDED', additions: 41, deletions: 0 },
      { path: 'polymon/db/LegacyQuery.java', change: 'DELETED', additions: 0, deletions: 57 },
    ],
    findings: [
      {
        key: KEYS.B1,
        fileId: '18301-B1',
        severity: 'BLOCKER',
        title: 'Potential SQL injection',
        status: 'OPEN',
        anchorState: 'CODE_CHANGED',
      },
      {
        key: KEYS.W1,
        fileId: '18301-W1',
        severity: 'WARNING',
        title: 'Incomplete validation',
        status: 'OPEN',
        anchorState: 'MOVED',
      },
      {
        key: KEYS.W2,
        fileId: '18301-W2',
        severity: 'WARNING',
        title: 'Missing null check',
        status: 'OPEN',
        anchorState: 'UNCHANGED',
      },
      {
        key: KEYS.LOST,
        fileId: '18301-W3',
        severity: 'WARNING',
        title: HOSTILE_TITLE,
        status: 'OPEN',
        anchorState: 'LOST',
      },
      {
        key: KEYS.FIXED,
        fileId: '18301-S1',
        severity: 'SUGGESTION',
        title: 'Name the constant',
        status: 'FIXED',
        anchorState: 'NO_ANCHOR',
      },
    ],
  },
  // Rebased: the same changes on a newer base
  18302: {
    from: 'd2e1b7a1234567890abcdef1234567890abcdef4',
    to: 'd6e1b7a1234567890abcdef1234567890abcdef4',
    rebase: {
      from: 'd2e1b7a1234567890abcdef1234567890abcdef4',
      to: 'd6e1b7a1234567890abcdef1234567890abcdef4',
      result: 'REBASE_ONLY',
      recordedAt: '2026-12-09T09:00:00Z',
    },
    commits: [
      {
        sha: 'd5a0b001234567890abcdef1234567890abcd011',
        subject: 'Add the archive flag',
        author: 'rui',
        committedAt: iso('2026-12-09T08:50:00Z'),
      },
      {
        sha: 'd6e1b7a1234567890abcdef1234567890abcdef4',
        subject: 'Hide archived experiments in the list',
        author: 'rui',
        committedAt: iso('2026-12-09T08:51:00Z'),
      },
    ],
    truncated: false,
    files: [
      {
        path: 'polymon/handlers/ExperimentHandler.java',
        change: 'MODIFIED',
        additions: 2,
        deletions: 2,
      },
    ],
    findings: [
      {
        key: KEYS.W1,
        fileId: '18302-W1',
        severity: 'WARNING',
        title: 'Incomplete validation',
        status: 'OPEN',
        anchorState: 'MOVED',
      },
    ],
  },
  // Unknown: no rebase check for the new head yet
  18303: {
    from: 'e3f2c8b1234567890abcdef1234567890abcdef5',
    to: 'e7f2c8b1234567890abcdef1234567890abcdef5',
    commits: [
      {
        sha: 'e7f2c8b1234567890abcdef1234567890abcdef5',
        subject: 'Parse offsets without a colon',
        author: 'joe',
        committedAt: iso('2026-12-09T11:30:00Z'),
      },
    ],
    truncated: false,
    files: [
      {
        path: 'polymon/handlers/ValidationService.java',
        change: 'MODIFIED',
        additions: 6,
        deletions: 1,
      },
    ],
    findings: [
      {
        key: KEYS.W2,
        fileId: '18303-S1',
        severity: 'SUGGESTION',
        title: 'Missing null check',
        status: 'OPEN',
        anchorState: 'CODE_CHANGED',
      },
    ],
  },
}

// ---- #18305: a review that stopped at its budget, and #18306: rebased, but its file fails the linter

export const STOPPED_PR = 18305
export const LINT_PR = 18306
export const STOPPED_JOB = '01JEX0ST0PPED0000000000005'

const stoppedRun: ReviewRun = {
  kind: 'RE_REVIEW',
  source: 'SKEPTIC',
  date: '2026-12-09T16:00:00Z',
  head: 'f1a2b3c1234567890abcdef1234567890abcd305',
  job: STOPPED_JOB,
  status: 'BUDGET_EXCEEDED',
  model: 'opus',
  effort: 'max',
  costUsd: 20,
  turns: 96,
  context: 'Is the retry loop bounded?',
}

const firstRun = (pr: number, head: string): ReviewRun => ({
  kind: 'INITIAL',
  source: 'SKEPTIC',
  date: '2026-12-08T10:00:00Z',
  head,
  job: `01JEX0F1RST000000000000${pr - 18000}`,
  status: 'SUCCEEDED',
  model: 'opus',
  effort: 'high',
  costUsd: 3.6,
  turns: 33,
  verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
  findings: { WARNING: 2 },
})

function detail(pr: Omit<PrDetail, 'baseRef' | 'heads' | 'stackParents' | 'linearIds'>): PrDetail {
  return {
    ...pr,
    baseRef: 'master',
    mergeBase: '438752d1234567890abcdef1234567890abcdef0',
    baseTip: '438752d1234567890abcdef1234567890abcdef0',
    heads: [
      {
        head: pr.head!,
        mergeBase: '438752d1234567890abcdef1234567890abcdef0',
        syncedAt: '2026-12-09T15:00:00Z',
        analysed: true,
        indexed: true,
      },
    ],
    stackParents: [],
    linearIds: [],
    costSpentUsd: 23.6,
    costCapUsd: 30,
  }
}

const STOPPED_HEAD = 'f1a2b3c1234567890abcdef1234567890abcd305'
const STOPPED_REVIEWED = 'f0a2b3c1234567890abcdef1234567890abcd305'
const LINT_HEAD = 'f9b8c7d1234567890abcdef1234567890abcd306'
const LINT_REVIEWED = 'f5b8c7d1234567890abcdef1234567890abcd306'

const extraPrs: Record<number, PrDetail> = {
  [STOPPED_PR]: detail({
    number: STOPPED_PR,
    title: 'Bound the retry loop',
    author: 'joe',
    url: `https://github.com/netspringio/netspring/pull/${STOPPED_PR}`,
    state: 'OPEN',
    head: STOPPED_HEAD,
    reviewedHead: STOPPED_REVIEWED,
    reviewState: 'needs-attention',
    findingCounts: { WARNING: 2 },
    updatedAt: '2026-12-09T15:00:00Z',
    review: {
      freshness: 'stale',
      running: false,
      reviewedHead: STOPPED_REVIEWED,
      verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
      runs: 2,
      lastRun: stoppedRun,
      rebase: {
        from: STOPPED_REVIEWED,
        to: STOPPED_HEAD,
        result: 'SUBSTANTIVE',
        recordedAt: '2026-12-09T15:00:00Z',
      },
      resumeJob: STOPPED_JOB,
      next: 'VIEW',
    },
  }),
  [LINT_PR]: detail({
    number: LINT_PR,
    title: 'Rename the cleanup flag',
    author: 'rui',
    url: `https://github.com/netspringio/netspring/pull/${LINT_PR}`,
    state: 'OPEN',
    head: LINT_HEAD,
    reviewedHead: LINT_REVIEWED,
    reviewState: 'behind',
    findingCounts: { WARNING: 2 },
    updatedAt: '2026-12-09T15:00:00Z',
    review: {
      freshness: 'rebased',
      running: false,
      reviewedHead: LINT_REVIEWED,
      verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
      runs: 1,
      lastRun: firstRun(LINT_PR, LINT_REVIEWED),
      rebase: {
        from: LINT_REVIEWED,
        to: LINT_HEAD,
        result: 'REBASE_ONLY',
        recordedAt: '2026-12-09T15:00:00Z',
      },
      failsLint: true,
      next: 'VIEW',
    },
  }),
}

since[STOPPED_PR] = {
  from: STOPPED_REVIEWED,
  to: STOPPED_HEAD,
  rebase: extraPrs[STOPPED_PR].review!.rebase,
  commits: [
    {
      sha: STOPPED_HEAD,
      subject: 'Cap the retries at five',
      author: 'joe',
      committedAt: iso('2026-12-09T14:00:00Z'),
    },
  ],
  truncated: false,
  files: [
    {
      path: 'polymon/handlers/ExperimentHandler.java',
      change: 'MODIFIED',
      additions: 5,
      deletions: 2,
    },
  ],
  findings: [
    {
      key: KEYS.W1,
      fileId: '18305-W1',
      severity: 'WARNING',
      title: 'Unbounded retries',
      status: 'OPEN',
      anchorState: 'CODE_CHANGED',
    },
  ],
}

since[LINT_PR] = {
  from: LINT_REVIEWED,
  to: LINT_HEAD,
  rebase: extraPrs[LINT_PR].review!.rebase,
  commits: [],
  truncated: false,
  files: [],
  findings: [
    {
      key: KEYS.W1,
      fileId: '18306-W1',
      severity: 'WARNING',
      title: 'Flag name reads backwards',
      status: 'OPEN',
      anchorState: 'UNCHANGED',
    },
  ],
}

const history: Record<number, ReviewRun[]> = {
  [STOPPED_PR]: [stoppedRun, firstRun(STOPPED_PR, STOPPED_REVIEWED)],
  [LINT_PR]: [firstRun(LINT_PR, LINT_REVIEWED)],
}

function stoppedEvents(): JobEvent[] {
  const at = Date.parse('2026-12-09T16:00:00Z')
  const step = (
    sequence: number,
    type: string,
    summary: string,
    detail?: JobEvent['detail'],
  ): JobEvent => ({
    job: STOPPED_JOB,
    sequence,
    at: new Date(at + sequence * 1000).toISOString(),
    type,
    summary,
    ...(detail ? { detail } : {}),
  })
  return [
    step(1, 'queued', 'queued by the user'),
    step(2, 'stage-started', 'skill'),
    step(3, 'tool-use', 'Read', {
      turn: 95,
      kind: 'TOOL',
      toolUseId: 'tu_s1',
      tool: 'Read',
      target: 'polymon/handlers/ExperimentHandler.java',
    }),
    step(4, 'tool-result', 'Read ok', {
      turn: 95,
      kind: 'TOOL',
      toolUseId: 'tu_s1',
      tool: 'Read',
      outcome: 'OK',
    }),
    step(5, 'usage', 'usage', {
      turn: 96,
      kind: 'USAGE',
      tokensIn: 2_250_000,
      tokensOut: 60_000,
      costUsd: 20,
      estimated: false,
    }),
    step(6, 'budget-exceeded', 'stopped at its cost budget after 96 turns'),
  ]
}

let stoppedStatus: JobDetail['status'] = 'BUDGET_EXCEEDED'

/** Back to the stopped state, for tests. */
export function resetRereviewMocks() {
  stoppedStatus = 'BUDGET_EXCEEDED'
}

function stoppedJob(): JobDetail {
  return {
    id: STOPPED_JOB,
    type: 'REVIEW',
    pr: STOPPED_PR,
    head: STOPPED_REVIEWED,
    status: stoppedStatus,
    priority: 'user',
    attempt: stoppedStatus === 'RUNNING' ? 2 : 1,
    model: 'opus',
    effort: 'max',
    turns: 96,
    tokens: 2_310_000,
    costUsd: 20,
    createdAt: '2026-12-09T16:00:00Z',
    startedAt: '2026-12-09T16:00:03Z',
    ...(stoppedStatus === 'RUNNING' ? {} : { finishedAt: '2026-12-09T16:52:00Z' }),
    ...(stoppedStatus === 'BUDGET_EXCEEDED'
      ? { error: 'BUDGET_EXCEEDED: the review reached its budget of $20.00' }
      : {}),
    params: { effort: 'max', context: 'Is the retry loop bounded?' },
    stages: [
      { stage: 'preflight', status: 'succeeded', durationMs: 2_300 },
      { stage: 'skill', status: stoppedStatus === 'RUNNING' ? 'running' : 'failed' },
    ],
    permissionDenials: [],
    recentEvents: stoppedEvents(),
  }
}

const isPr = (n: number) => (params: Record<string, unknown>) => Number(params.n) === n

export const rereviewHandlers: HttpHandler[] = [
  http.get('/api/prs/:n/since', ({ params, request }) => {
    const n = Number(params.n)
    const from = new URL(request.url).searchParams.get('from')
    if (from !== null && !/^[0-9a-f]{40}$/.test(from)) {
      return problem(400, 'Bad Request', `from must be a full commit SHA`)
    }
    const found = since[n]
    if (!found || (from !== null && from !== found.from)) {
      return problem(
        404,
        'Not Found',
        `PR ${String(params.n)} has no previous review to compare with`,
      )
    }
    return HttpResponse.json(found)
  }),

  http.get('/api/prs/:n', ({ params }) => {
    const pr = extraPrs[Number(params.n)]
    if (!pr) return undefined
    if (isPr(STOPPED_PR)(params) && stoppedStatus !== 'BUDGET_EXCEEDED') {
      const review = { ...pr.review!, resumeJob: undefined }
      if (stoppedStatus === 'RUNNING') {
        return HttpResponse.json({
          ...pr,
          review: { ...review, running: true, lastRun: { ...stoppedRun, status: 'RUNNING' } },
        })
      }
      return HttpResponse.json({ ...pr, review: { ...review, next: 'RE_REVIEW' } })
    }
    return HttpResponse.json(pr)
  }),

  http.get('/api/prs/:n/reviews', ({ params }) => {
    const runs = history[Number(params.n)]
    return runs ? HttpResponse.json(runs) : undefined
  }),

  http.get('/api/jobs/:id', ({ params }) =>
    params.id === STOPPED_JOB ? HttpResponse.json(stoppedJob()) : undefined,
  ),

  http.post('/api/jobs/:id/resume', ({ params }) => {
    if (params.id !== STOPPED_JOB) return undefined
    if (stoppedStatus !== 'BUDGET_EXCEEDED') {
      return problem(409, 'Conflict', `Job ${STOPPED_JOB} is ${stoppedStatus} and can't be resumed`)
    }
    stoppedStatus = 'RUNNING'
    const {
      recentEvents: _events,
      params: _params,
      stages: _stages,
      permissionDenials: _d,
      ...job
    } = stoppedJob()
    return HttpResponse.json(job, { status: 202 })
  }),

  http.post('/api/jobs/:id/dismiss', ({ params }) => {
    if (params.id !== STOPPED_JOB) return undefined
    if (stoppedStatus !== 'BUDGET_EXCEEDED') {
      return problem(
        409,
        'Conflict',
        `Job ${STOPPED_JOB} is ${stoppedStatus} and can't be dismissed`,
      )
    }
    stoppedStatus = 'CANCELLED'
    const {
      recentEvents: _events,
      params: _params,
      stages: _stages,
      permissionDenials: _d,
      ...job
    } = stoppedJob()
    return HttpResponse.json(
      { ...job, error: 'DISMISSED: dismissed by the user, so it will not be resumed' },
      { status: 202 },
    )
  }),

  // The resumed run's stream: its steps continue the job's turn count, then it stays open
  http.get('/api/jobs/:id/events', ({ params }) => {
    if (params.id !== STOPPED_JOB) return undefined
    const encoder = new TextEncoder()
    const timers: ReturnType<typeof setTimeout>[] = []
    const events: JobEvent[] = [
      {
        job: STOPPED_JOB,
        sequence: 7,
        at: new Date().toISOString(),
        type: 'resumed',
        summary: 'resumed by the user',
      },
      {
        job: STOPPED_JOB,
        sequence: 8,
        at: new Date().toISOString(),
        type: 'tool-use',
        summary: 'Read',
        detail: {
          turn: 97,
          kind: 'TOOL',
          toolUseId: 'tu_s2',
          tool: 'Read',
          target: 'polymon/handlers/RetryPolicy.java',
        },
      },
    ]
    return new HttpResponse(
      new ReadableStream({
        start(controller) {
          events.forEach((event, i) =>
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
                (i + 1) * 900,
              ),
            ),
          )
        },
        cancel() {
          timers.forEach(clearTimeout)
        },
      }),
      { headers: { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache' } },
    )
  }),
]
