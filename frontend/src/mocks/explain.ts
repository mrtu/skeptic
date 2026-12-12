import { http, HttpResponse, type HttpHandler } from 'msw'
import type { components } from '../api/schema'
import { codeRef } from './annotations'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR, diffMockFindings } from './diff'
import { FLOW } from './flow'

type Schemas = components['schemas']
type Explanation = Schemas['Explanation']
type Job = Schemas['Job']
type Problem = Schemas['Problem']

/**
 * The agent's explanation of the workspace mock PR's flows (AI-9), shaped exactly as the app serves it at
 * `/api/prs/{n}/explain` (contracts/openapi.yaml `Explanation`), for UI-9. Its stories and symbols are the plan mock's
 * (`mocks/plan.ts` `PLAN_STORIES`, on the Flow mock's symbols), so each note lands on a node of the tree.
 *
 * - `GET` answers the latest explanation: SUCCEEDED, out of date because the overlay of a module its stories touch has
 *   moved on (`OVERLAY_CHANGED`), with one note dropped. One summary is hostile on purpose: the UI shows it as text.
 *   Its texts cite three refs as `[[n]]` (REF-4) and one marker whose ref was dropped, and two of its stage notes sit
 *   on calls (`edge`): one the tree draws, one it does not.
 * - `POST` needs the session token (403 without), answers 202 with a REQUESTED explanation and its queued job, and a
 *   second `POST` while that one is queued or running answers 409 `EXPLAIN_RUNNING`, as the queue refuses it. `GET`
 *   then answers the requested one as its job moves on: REQUESTED, RUNNING, then SUCCEEDED and current.
 * - `EXPLAIN_MOCK_NO_PLAN_PR` answers 404 `PLAN_NOT_FOUND` to `POST` and 404 `EXPLANATION_NOT_FOUND` to `GET`, and
 *   `EXPLAIN_MOCK_BROKE_PR` answers 409 `BUDGET_EXHAUSTED` to `POST`. Any other PR is 404 `EXPLANATION_NOT_FOUND`.
 */
export const EXPLAIN_MOCK_PR = DIFF_MOCK_PR
export const EXPLAIN_MOCK_NO_PLAN_PR = 18301
export const EXPLAIN_MOCK_BROKE_PR = 18302
export const HOSTILE_EXPLAIN_MARK = 'window.__explainXss'
export const HOSTILE_SUMMARY = `Archives each experiment <img src=x onerror="${HOSTILE_EXPLAIN_MARK}=true"> nightly, now per org.`

/** Where `ExperimentService#save` calls the guard: its file and a line inside it, the first finding's anchor. */
export const SAVE_SITE = {
  path: diffMockFindings[0].anchors[0].path,
  line: diffMockFindings[0].anchors[0].lines.start,
}

/**
 * The citations the texts make as `[[n]]` (REF-4), each a ref Skeptic built at the explanation's head: a symbol, lines
 * of a file, and a call edge. `[[4]]` names no stored ref: the agent cited something that did not resolve, so it reads
 * "(reference dropped)" and `refsDropped` counts it.
 */
export const CITATIONS: NonNullable<Explanation['refs']> = [
  { n: 1, ref: codeRef(DIFF_MOCK_HEAD, 'HEAD', { symbol: FLOW.guard }) },
  {
    n: 2,
    ref: codeRef(DIFF_MOCK_HEAD, 'HEAD', {
      path: SAVE_SITE.path,
      lines: [SAVE_SITE.line, SAVE_SITE.line + 2],
    }),
  },
  {
    n: 3,
    ref: codeRef(DIFF_MOCK_HEAD, 'HEAD', {
      path: SAVE_SITE.path,
      lines: [SAVE_SITE.line, SAVE_SITE.line],
      symbol: FLOW.save,
      callee: FLOW.guard,
    }),
  },
]

const EXPLAIN_JOB: Job = {
  id: '01JF5Q7A00000000000000EXJ1',
  type: 'EXPLAIN',
  pr: EXPLAIN_MOCK_PR,
  head: DIFF_MOCK_HEAD,
  status: 'SUCCEEDED',
  priority: 'user',
  attempt: 1,
  createdAt: '2026-12-11T09:58:00Z',
  startedAt: '2026-12-11T09:58:01Z',
  finishedAt: '2026-12-11T10:01:40Z',
  costUsd: 1.84,
  model: 'claude-opus-5-5',
  effort: 'medium',
  turns: 14,
  tokens: 182400,
  runMs: 219000,
  sleptMs: 0,
}

export const EXPLAIN_MOCK: Explanation = {
  id: '01JF5Q7A00000000000000EXP1',
  pr: EXPLAIN_MOCK_PR,
  head: DIFF_MOCK_HEAD,
  mergeBase: DIFF_MOCK_BASE,
  planJob: '01JF5Q7A00000000000000ANA1',
  status: 'SUCCEEDED',
  model: 'claude-opus-5-5',
  effort: 'medium',
  budgetUsd: 5,
  costUsd: 1.84,
  requestedAt: '2026-12-11T09:58:00Z',
  startedAt: '2026-12-11T09:58:01Z',
  finishedAt: '2026-12-11T10:01:40Z',
  job: EXPLAIN_JOB,
  stories: [
    {
      story: 'S1',
      flowSummary:
        'The saveExperiment mutation reaches ExperimentService#save through the CommonFetchers#sync wrapper. ' +
        'The PR makes save take the caller’s org and check it with OrgGuard [[1]] before the experiment is ' +
        'stored [[2]].',
      stageNotes: [
        {
          symbol: FLOW.saveMutation,
          note: 'Entry point: resolves the GraphQL mutation. The PR passes the caller’s org down.',
        },
        {
          symbol: FLOW.sync,
          note: 'Wraps every GraphQL field in a transaction. Unchanged, but every field it wraps sees the new check.',
        },
        {
          symbol: FLOW.save,
          note: 'Now takes an OrgId [[2]] and refuses an experiment of another org before saving it [[4]].',
        },
        {
          symbol: FLOW.save,
          note: 'Only reached once the caller’s org is known: the guard refuses a foreign experiment [[3]].',
          edge: {
            callee: FLOW.guard,
            path: SAVE_SITE.path,
            line: SAVE_SITE.line,
            confidence: 'RESOLVED',
          },
        },
        {
          symbol: FLOW.save,
          note: 'Stores the experiment only after the guard passed.',
          edge: {
            callee: FLOW.daoSave,
            path: SAVE_SITE.path,
            line: SAVE_SITE.line + 1,
            confidence: 'RESOLVED',
          },
        },
        { symbol: FLOW.guard, note: 'New: throws when the experiment’s org is not the caller’s.' },
      ],
    },
    {
      story: 'S2',
      flowSummary: HOSTILE_SUMMARY,
      stageNotes: [
        { symbol: FLOW.cleanup, note: 'The nightly job’s entry. Unchanged.' },
        {
          symbol: FLOW.archiver,
          note: 'Archives one experiment. The PR scopes the lookup to its org.',
        },
      ],
    },
  ],
  dropped: 1,
  droppedReasons: ['symbol "com.example.Missing#x()" is not in story S1\'s tree: its note dropped'],
  outOfDate: ['OVERLAY_CHANGED'],
  refs: CITATIONS,
  refsDropped: 1,
  overlay: [
    { module: 'core/experiments', commit: '5eed000000000000000000000000000000000001' },
    { module: 'graphql' },
  ],
}

function problem(status: number, title: string, detail: string, code?: string) {
  const body: Problem = { type: 'about:blank', title, status, detail }
  if (code) body.code = code
  return HttpResponse.json(body, {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  })
}

let requested: Explanation | undefined
/** How many times `GET` has answered the requested explanation: it runs on the second, and is written on the third. */
let polls = 0

/** Back to the stored explanation, for tests. */
export function resetExplainMock() {
  requested = undefined
  polls = 0
}

/**
 * The requested explanation as its job moves on, as the app answers it while the job is claimed, runs and succeeds:
 * REQUESTED, then RUNNING with its cost so far, then SUCCEEDED with the stored explanation's stories and citations,
 * current (nothing out of date).
 */
function progressed(at: Explanation): Explanation {
  polls += 1
  if (polls < 2) return at
  const job = at.job!
  if (polls < 3) {
    return {
      ...at,
      status: 'RUNNING',
      startedAt: job.createdAt,
      costUsd: 0.42,
      job: { ...job, status: 'RUNNING', startedAt: job.createdAt, costUsd: 0.42 },
    }
  }
  return {
    ...at,
    status: 'SUCCEEDED',
    budgetUsd: 5,
    startedAt: job.createdAt,
    finishedAt: job.createdAt,
    costUsd: 1.91,
    job: {
      ...job,
      status: 'SUCCEEDED',
      startedAt: job.createdAt,
      finishedAt: job.createdAt,
      costUsd: 1.91,
    },
    stories: EXPLAIN_MOCK.stories,
    dropped: EXPLAIN_MOCK.dropped,
    droppedReasons: EXPLAIN_MOCK.droppedReasons,
    overlay: EXPLAIN_MOCK.overlay,
    refs: EXPLAIN_MOCK.refs,
    refsDropped: EXPLAIN_MOCK.refsDropped,
  }
}

export const explainHandlers: HttpHandler[] = [
  http.get('/api/prs/:n/explain', ({ params }) => {
    const pr = Number(params.n)
    if (pr !== EXPLAIN_MOCK_PR) {
      return problem(
        404,
        'Not Found',
        `PR ${pr} has no explanation: ask for one`,
        'EXPLANATION_NOT_FOUND',
      )
    }
    if (!requested) return HttpResponse.json(EXPLAIN_MOCK)
    requested = progressed(requested)
    return HttpResponse.json(requested)
  }),
  http.post('/api/prs/:n/explain', ({ params, request }) => {
    if (!request.headers.get('X-Skeptic-Session')) {
      return problem(403, 'Forbidden', 'A session token is required')
    }
    const pr = Number(params.n)
    if (pr === EXPLAIN_MOCK_NO_PLAN_PR) {
      return problem(
        404,
        'Not Found',
        `PR ${pr} has no plan at its latest synced head: wait for its analysis`,
        'PLAN_NOT_FOUND',
      )
    }
    if (pr === EXPLAIN_MOCK_BROKE_PR) {
      return problem(
        409,
        'Conflict',
        `Nothing remains under the cost cap of PR ${pr}`,
        'BUDGET_EXHAUSTED',
      )
    }
    if (pr !== EXPLAIN_MOCK_PR) {
      return problem(404, 'Not Found', `PR ${pr} is not synced`, 'PR_NOT_SYNCED')
    }
    if (requested && (requested.status === 'REQUESTED' || requested.status === 'RUNNING')) {
      return problem(
        409,
        'Conflict',
        `PR ${pr} already has an explanation queued or running (job ${requested.job?.id}): wait for it`,
        'EXPLAIN_RUNNING',
      )
    }
    const job: Job = {
      id: '01JF5Q7A00000000000000EXJ2',
      type: 'EXPLAIN',
      pr,
      head: DIFF_MOCK_HEAD,
      status: 'QUEUED',
      priority: 'user',
      attempt: 1,
      createdAt: new Date().toISOString(),
    }
    polls = 0
    requested = {
      id: '01JF5Q7A00000000000000EXP2',
      pr,
      head: DIFF_MOCK_HEAD,
      mergeBase: DIFF_MOCK_BASE,
      planJob: EXPLAIN_MOCK.planJob,
      status: 'REQUESTED',
      model: 'claude-opus-5-5',
      effort: 'medium',
      costUsd: 0,
      requestedAt: job.createdAt,
      job,
      stories: [],
      dropped: 0,
      droppedReasons: [],
      outOfDate: [],
      overlay: [],
    }
    return HttpResponse.json(requested, { status: 202 })
  }),
]
