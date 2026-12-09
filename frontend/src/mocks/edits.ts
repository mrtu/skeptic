import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

type Finding = components['schemas']['Finding']
type FindingEdit = components['schemas']['FindingEdit']
type NewFinding = components['schemas']['NewFinding']
type Job = components['schemas']['Job']
type PendingEdit = components['schemas']['PendingEdit']
type ClosedEdit = components['schemas']['ClosedEdit']
type Problem = components['schemas']['Problem']
type Severity = components['schemas']['Severity']
type ResolverInfo = {
  request: Request
  params: Record<string, string | readonly string[] | undefined>
  requestId: string
}

/**
 * Stateful mocks for human edits and export (contract: `/api/prs/{n}/findings`, `/api/findings/{key}`,
 * `/api/prs/{n}/export`), until APP-3 serves them. Mutating calls need the session token the mock issues.
 */
export interface EditsMockOptions {
  findings?: Finding[]
  /** PRs whose review file fails the linter. Export is refused with 409 for them. */
  lintFailing?: Record<number, string[]>
  /** How many polls an export job stays RUNNING before it succeeds. */
  runningPolls?: number
  /** How many polls an export job then stays INTERRUPTED, as after an app restart, before it ends. */
  interruptedPolls?: number
  /** Ends export jobs with this status instead of SUCCEEDED. */
  jobOutcome?: { status: Job['status']; error?: string; outcome?: string }
  /** Closed edits by PR, served by `/api/prs/{n}/closed-edits`, the most recently closed first. */
  closedEdits?: Record<number, ClosedEdit[]>
  /**
   * Stopped reviews (BUDGET_EXCEEDED or INTERRUPTED). While one of a PR is stopped its export is refused with
   * REVIEW_RESUMABLE, `/api/jobs?pr=` lists it and `/api/jobs/{id}/dismiss` ends it CANCELLED.
   */
  stoppedReviews?: Job[]
  /**
   * The stopped review the app finds resumable, which its REVIEW_RESUMABLE refusal names in `job`: the PR's newest
   * review run. By default the first stopped review of the PR. Another stopped review then holds nothing (F17-2).
   */
  resumable?: string
}

export interface EditsMockState {
  findings: Finding[]
  jobs: Map<string, { job: Job; polls: number }>
  closedEdits: Record<number, ClosedEdit[]>
  reviews: Job[]
  /** How many times the findings were read: a dismiss must make the page read them again. */
  findingsReads: number
  /** The token the mock accepts. Change it to act as an app restart. */
  token: string
  /** How many session tokens were issued. */
  sessions: number
  /** Every mutating request, with the session header it carried. */
  requests: { method: string; path: string; token: string | null; body: unknown }[]
}

const SEVERITIES: Severity[] = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']
const LETTER: Record<Severity, string> = { BLOCKER: 'B', WARNING: 'W', SUGGESTION: 'S', NIT: 'N' }
const HEAD = 'a3b79471234567890abcdef1234567890abcdef1'

function problem(
  status: number,
  title: string,
  detail: string,
  errors?: string[],
  code?: string,
  job?: string,
) {
  const body: Problem = { type: 'about:blank', title, status, detail }
  if (errors) body.errors = errors
  if (code) body.code = code
  if (job) body.job = job
  return HttpResponse.json(body, {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  })
}

function ulid(prefix: string, n: number): string {
  return prefix + String(n).padStart(26 - prefix.length, '0')
}

export function seedFindings(): Finding[] {
  const anchor = (path: string, start: number, end: number) => ({
    commit: HEAD,
    path,
    side: 'HEAD' as const,
    lines: { start, end },
    role: 'PRIMARY' as const,
    derived: false,
  })
  return [
    {
      key: '01JDED1T000000000000000001',
      pr: 18287,
      fileId: '18287-B1',
      severity: 'BLOCKER',
      title: 'Experiment lookup skips the org scope',
      body: [
        '- **Where:** `polymon/dao/ExperimentDao.java:40-44`',
        '- **Raised:** 2026-12-01 · **Status:** Open',
        '- **What:** The DAO call drops the `orgId` filter.',
        '- **Failure:** One org reads the experiments of another.',
        '- **Rule:** Security - tenant isolation. See [the guide](https://example.com/guide)',
      ].join('\n'),
      introduced: 'INTRODUCED',
      origin: 'FILE',
      status: 'OPEN',
      anchors: [anchor('polymon/dao/ExperimentDao.java', 40, 44)],
      flow: [],
      pendingEdits: [],
    },
    {
      key: '01JDED1T000000000000000002',
      pr: 18287,
      severity: 'WARNING',
      title: 'Draft: retry loop has no back-off',
      body: 'Untrusted <script>alert(1)</script> and [a link](javascript:alert(1)).',
      introduced: 'INTRODUCED',
      origin: 'SUBMISSION',
      status: 'DRAFT',
      anchors: [anchor('polymon/jobs/Retrier.java', 12, 20)],
      flow: [],
      pendingEdits: [],
    },
    {
      key: '01JDED1T000000000000000003',
      pr: 18300,
      fileId: '18300-S1',
      severity: 'SUGGESTION',
      title: 'Name the constant',
      body: 'A magic number in the batch size.',
      introduced: 'INTRODUCED',
      origin: 'FILE',
      status: 'OPEN',
      anchors: [anchor('polymon/batch/Batcher.java', 7, 7)],
      flow: [],
      pendingEdits: [],
    },
  ]
}

const TEXT_FIELDS = ['title', 'where', 'what', 'failure', 'rule']

/** Why the skill's fields are refused, as the app answers: unknown fields, then missing or bad values. */
function fieldErrors(
  value: Record<string, unknown>,
  allowed: string[],
  required: string[],
): string | undefined {
  const unknown = Object.keys(value).filter((k) => !allowed.includes(k))
  if (unknown.length > 0) return unknown.map((k) => `unknown field ${k}`).join('; ')
  const missing = required.filter((k) => typeof value[k] !== 'string' || value[k] === '')
  if (missing.length > 0) return missing.map((k) => `${k} is required`).join('; ')
  for (const k of TEXT_FIELDS) {
    const v = value[k]
    if (v === undefined) continue
    if (typeof v !== 'string' || v.length < 1 || /[\r\n]/.test(v)) return `${k} must be one line`
    if (v.length > (k === 'title' ? 200 : 2000)) return `${k} is too long`
  }
  return undefined
}

/** Applies one action and records it as a pending edit. Returns an error message for an invalid edit. */
function apply(finding: Finding, edit: FindingEdit, pendingId: string): string | undefined {
  const keys = Object.keys(edit)
  if (keys.length !== 1) return 'Exactly one action is allowed'
  const pending = (kind: PendingEdit['kind'], payload: Record<string, unknown>) =>
    finding.pendingEdits.push({
      id: pendingId,
      kind,
      payload: payload as PendingEdit['payload'],
      createdAt: '2026-12-07T10:00:00Z',
    })
  if (edit.severity !== undefined) {
    if (!SEVERITIES.includes(edit.severity)) return 'Unknown severity'
    finding.severity = edit.severity
    pending('severity', { severity: edit.severity })
  } else if (edit.text !== undefined) {
    const text = edit.text as Record<string, unknown>
    if (Object.keys(text).length === 0) return 'A text edit changes at least one field'
    const error = fieldErrors(text, TEXT_FIELDS, [])
    if (error) return error
    if (edit.text.title !== undefined) finding.title = edit.text.title
    pending('text', { ...edit.text })
  } else if (edit.accept !== undefined) {
    if (typeof edit.accept !== 'object' || edit.accept === null)
      return 'accept must carry the fields'
    const required =
      finding.severity === 'NIT' ? ['where', 'what', 'rule'] : ['where', 'what', 'failure', 'rule']
    const error = fieldErrors(edit.accept as Record<string, unknown>, TEXT_FIELDS, required)
    if (error) return error
    if (finding.status !== 'DRAFT') return 'Only a draft can be accepted'
    finding.status = 'OPEN'
    if (edit.accept.title !== undefined) finding.title = edit.accept.title
    pending('accept', { ...edit.accept })
  } else if (edit.void !== undefined) {
    const reason = edit.void.reason
    if (typeof reason !== 'string' || reason.length < 1 || reason.length > 1000) return 'Bad reason'
    finding.status = 'VOIDED'
    pending('void', { reason })
  } else {
    return 'Unknown action'
  }
  return undefined
}

function nextFileId(findings: Finding[], pr: number, severity: Severity): string {
  const letter = LETTER[severity]
  const prefix = `${pr}-${letter}`
  const used = findings
    .filter((f) => f.fileId?.startsWith(prefix))
    .map((f) => Number(f.fileId?.slice(prefix.length)))
  return `${prefix}${Math.max(0, ...used) + 1}`
}

function finishExport(state: EditsMockState, pr: number, job: string) {
  for (const f of state.findings) {
    if (f.pr !== pr) continue
    if (f.origin === 'HUMAN' && !f.fileId) f.fileId = nextFileId(state.findings, pr, f.severity)
    const exported: ClosedEdit[] = f.pendingEdits.map((e) => ({
      ...e,
      finding: f.key,
      state: 'EXPORTED',
      lapsed: false,
      closedBy: job,
      closedAt: '2026-12-07T10:05:00Z',
      exportedBy: job,
    }))
    f.closedEdits = [...exported, ...(f.closedEdits ?? [])]
    state.closedEdits[pr] = [...exported, ...(state.closedEdits[pr] ?? [])]
    f.pendingEdits = []
  }
}

const STOPPED = new Set<Job['status']>(['BUDGET_EXCEEDED', 'INTERRUPTED'])

export function createEditsHandlers(options: EditsMockOptions = {}) {
  const state: EditsMockState = {
    findings: structuredClone(options.findings ?? seedFindings()),
    jobs: new Map(),
    closedEdits: structuredClone(options.closedEdits ?? {}),
    reviews: structuredClone(options.stoppedReviews ?? []),
    findingsReads: 0,
    token: 'mock-edits-session-token-0000000000000001',
    sessions: 0,
    requests: [],
  }
  const lintFailing = options.lintFailing ?? { 18300: ['Findings: 18300-S1 has no Where line'] }
  const runningPolls = options.runningPolls ?? 1
  const interruptedPolls = options.interruptedPolls ?? 0
  let counter = 0

  const authorised = (request: Request, path: string, body: unknown) => {
    const token = request.headers.get('X-Skeptic-Session')
    state.requests.push({ method: request.method, path, token, body })
    return token === state.token
  }
  const forbidden = () =>
    problem(403, 'Forbidden', 'The X-Skeptic-Session header is missing or invalid')

  // With two MSW servers in one process (the global test server and a test's own), a request without a
  // body reaches a resolver twice under one request id. Answer each request once and replay the answer.
  const answered = new Map<string, Promise<Response | undefined>>()
  const once =
    (resolver: (info: ResolverInfo) => Response | undefined | Promise<Response | undefined>) =>
    (info: ResolverInfo) => {
      let answer = answered.get(info.requestId)
      if (!answer) {
        answer = Promise.resolve(resolver(info))
        answered.set(info.requestId, answer)
      }
      return answer.then((response) => response?.clone())
    }

  const handlers = [
    http.post(
      '/api/session',
      once(() => {
        state.sessions += 1
        return HttpResponse.json({ token: state.token, expiresAt: '2099-01-01T00:00:00Z' })
      }),
    ),

    http.get('/api/prs/:n/findings', ({ params }) => {
      state.findingsReads++
      return HttpResponse.json(state.findings.filter((f) => f.pr === Number(params.n)))
    }),

    http.post(
      '/api/prs/:n/findings',
      once(async ({ request, params }) => {
        const body = (await request.json()) as NewFinding
        if (!authorised(request, `/api/prs/${params.n}/findings`, body)) return forbidden()
        const pr = Number(params.n)
        if (!body || !SEVERITIES.includes(body.severity) || !body.anchor?.path) {
          return problem(400, 'Bad Request', 'Invalid finding')
        }
        const required = ['title', 'where', 'what', 'rule']
        if (body.severity !== 'NIT') required.push('failure')
        const error = fieldErrors(
          body as unknown as Record<string, unknown>,
          [...TEXT_FIELDS, 'severity', 'introduced', 'anchor'],
          required,
        )
        if (error) return problem(400, 'Bad Request', error, [error])
        counter += 1
        const finding: Finding = {
          key: ulid('01JDHMN', counter),
          pr,
          severity: body.severity,
          title: body.title,
          introduced: body.introduced ?? 'INTRODUCED',
          origin: 'HUMAN',
          status: 'OPEN',
          anchors: [
            {
              commit: body.anchor.head ?? HEAD,
              path: body.anchor.path,
              side: body.anchor.side,
              lines: body.anchor.lines,
              role: 'PRIMARY',
              derived: false,
            },
          ],
          flow: [],
          pendingEdits: [
            { id: `pe-${counter}`, kind: 'add', payload: {}, createdAt: '2026-12-07T10:00:00Z' },
          ],
        }
        state.findings.push(finding)
        return HttpResponse.json(finding, { status: 201 })
      }),
    ),

    http.patch(
      '/api/findings/:key',
      once(async ({ request, params }) => {
        const body = (await request.json()) as FindingEdit
        if (!authorised(request, `/api/findings/${params.key}`, body)) return forbidden()
        const finding = state.findings.find((f) => f.key === params.key)
        if (!finding) return problem(404, 'Not Found', 'No such finding')
        counter += 1
        const error = apply(finding, body ?? {}, `pe-${counter}`)
        if (error) return problem(400, 'Bad Request', error)
        return HttpResponse.json(finding)
      }),
    ),

    http.post(
      '/api/prs/:n/export',
      once(({ request, params }) => {
        if (!authorised(request, `/api/prs/${params.n}/export`, null)) return forbidden()
        const pr = Number(params.n)
        const stopped = state.reviews.find(
          (r) =>
            r.pr === pr &&
            STOPPED.has(r.status) &&
            (options.resumable === undefined || r.id === options.resumable),
        )
        if (stopped) {
          return problem(
            409,
            'Conflict',
            `A review of PR ${pr} can still be resumed, so it can't be exported now`,
            [
              `Review ${stopped.id} ended ${stopped.status} and can be resumed: an export now would make it end PROMOTION_CONFLICT. Resume it, start a new review, which exports the edits first, or dismiss it, so it can no longer be resumed`,
            ],
            'REVIEW_RESUMABLE',
            stopped.id,
          )
        }
        const errors = lintFailing[pr]
        if (errors) {
          return problem(
            409,
            'Conflict',
            'The review file fails the linter, so it is read-only until a review job fixes it',
            errors,
            'LINT_FAILED',
          )
        }
        counter += 1
        const job: Job = {
          id: ulid('01JDEXP', counter),
          type: 'EXPORT',
          pr,
          status: 'QUEUED',
          attempt: 1,
          createdAt: '2026-12-07T10:00:00Z',
        }
        state.jobs.set(job.id, { job, polls: 0 })
        return HttpResponse.json(job, { status: 202 })
      }),
    ),

    // As the app answers: newest first, `lapsed=true` for the lapsed only, then at most `limit` (50 by default)
    http.get('/api/prs/:n/closed-edits', ({ params, request }) => {
      const query = new URL(request.url).searchParams
      const limit = Number(query.get('limit') ?? 50)
      const lapsedOnly = query.get('lapsed') === 'true'
      const closed = state.closedEdits[Number(params.n)] ?? []
      return HttpResponse.json(closed.filter((e) => !lapsedOnly || e.lapsed).slice(0, limit))
    }),

    // The PR's reviews, for the export bar's dismiss
    http.get('/api/jobs', ({ request }) => {
      const pr = Number(new URL(request.url).searchParams.get('pr'))
      return HttpResponse.json(state.reviews.filter((r) => r.pr === pr))
    }),

    http.post(
      '/api/jobs/:id/dismiss',
      once(({ request, params }) => {
        if (!authorised(request, `/api/jobs/${params.id}/dismiss`, null)) return forbidden()
        const index = state.reviews.findIndex((r) => r.id === params.id)
        if (index < 0) return problem(404, 'Not Found', `No job ${String(params.id)}`)
        const review = state.reviews[index]
        if (!STOPPED.has(review.status)) {
          return problem(
            409,
            'Conflict',
            `Job ${review.id} is ${review.status} and can't be dismissed`,
          )
        }
        const dismissed: Job = {
          ...review,
          status: 'CANCELLED',
          error: 'DISMISSED: dismissed by the user, so it will not be resumed',
        }
        state.reviews[index] = dismissed
        return HttpResponse.json(dismissed, { status: 202 })
      }),
    ),

    // Only export jobs started here. Others fall through to the jobs mocks.
    http.get(
      '/api/jobs/:id',
      once(({ params }) => {
        const entry = state.jobs.get(String(params.id))
        if (!entry) return undefined
        entry.polls += 1
        if (entry.polls <= runningPolls) {
          entry.job = { ...entry.job, status: 'RUNNING' }
        } else if (entry.polls <= runningPolls + interruptedPolls) {
          // The app restarted: the recovery queues the export again
          entry.job = { ...entry.job, status: 'INTERRUPTED' }
        } else if (!['SUCCEEDED', 'FAILED', 'NEEDS_ATTENTION'].includes(entry.job.status)) {
          const outcome = options.jobOutcome ?? { status: 'SUCCEEDED' as const }
          entry.job = { ...entry.job, status: outcome.status }
          if (outcome.error) entry.job.error = outcome.error
          if (outcome.outcome) (entry.job as Job & { outcome?: string }).outcome = outcome.outcome
          if (outcome.status === 'SUCCEEDED') finishExport(state, entry.job.pr ?? 0, entry.job.id)
        }
        return HttpResponse.json(entry.job)
      }),
    ),
  ]

  return { handlers, state }
}

export const editsHandlers = createEditsHandlers().handlers
