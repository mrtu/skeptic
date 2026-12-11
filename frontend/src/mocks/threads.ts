import { http, HttpResponse, type HttpHandler } from 'msw'
import type { components } from '../api/schema'
import {
  addMockFinding,
  liveFinding,
  MOCK_THREAD,
  resetLiveFindings,
  STALE_THREAD,
  THREAD_FINDING_KEY,
} from './findings'

type Schemas = components['schemas']
type Thread = Schemas['Thread']
type ThreadMessage = Schemas['ThreadMessage']
type PendingEdit = Schemas['PendingEdit']
type ClosedEdit = Schemas['ClosedEdit']
type Finding = Schemas['Finding']
type Job = Schemas['Job']
type JobDetail = Schemas['JobDetail']
type JobEvent = Schemas['JobEvent']
type NewThreadMessage = Schemas['NewThreadMessage']
type NewFinding = Schemas['NewFinding']
type Problem = Schemas['Problem']

/**
 * Stateful mocks for a finding's thread and its proposals (THR §6): `GET /api/findings/{key}/thread`,
 * `POST /thread/messages`, `POST /api/edits/{id}/accept` and `/reject`, and the ASK job a Send starts
 * (`/api/jobs/{id}`, its SSE and its cancel). Every mutation needs the session token the session mock issues, and
 * the answers carry only what the contract says the app sends. Other keys and jobs fall through to the other mocks.
 *
 * A reply runs for `runningReads` reads of the thread, then the agent's message lands with a proposal. A text that
 * starts with `/refuse <CODE>` is refused with that code, so every refusal can be seen in `yarn dev:mock`.
 */
export interface ThreadMockOptions {
  /** Refuse every post with `ask: true` with this code (409). */
  refuse?: AskRefusal
  /** Reads of the thread a reply stays running before the agent answers. */
  runningReads?: number
  /** What remains under the PR head's cap. At 0 a Send is refused with BUDGET_EXHAUSTED. */
  remainingUsd?: number
  /** The main thread finding's thread is read-only (200 messages). */
  full?: boolean
  /** The main thread finding has a pending severity edit of the user's, which accepting its proposal replaces. */
  pendingSeverity?: boolean
  /** The main thread finding is fixed, with a reopen accepted from the agent that the linter cannot take back. */
  reopen?: boolean
  /** The main thread finding has a reply running when the page opens. */
  running?: boolean
  /**
   * The main thread finding is fixed, and the agent proposes reopening it: the linter cannot take its id back, so
   * the accept answers REOPEN_NEEDS_NEW_ID, as the app's does.
   */
  reopenProposal?: boolean
}

export type AskRefusal =
  'ASK_RUNNING' | 'ASK_QUEUE_FULL' | 'BUDGET_EXHAUSTED' | 'PREFLIGHT_NOT_PASSED' | 'THREAD_FULL'

const REFUSALS: Record<AskRefusal, string> = {
  ASK_RUNNING: 'An ask of this finding is queued or running',
  ASK_QUEUE_FULL: 'Three asks of this PR are queued or running',
  BUDGET_EXHAUSTED: "Nothing remains under the PR head's cost cap",
  PREFLIGHT_NOT_PASSED: 'The pre-flight gate is closed: run it first',
  THREAD_FULL: 'The thread has 200 messages and is read-only',
}

export interface ThreadMockState {
  threads: Map<string, Thread>
  jobs: Map<string, { job: JobDetail; reads: number; finding: string; replyTo: string }>
  /** Every mutating request, with the session header it carried. */
  requests: { method: string; path: string; token: string | null; body: unknown }[]
}

const HEAD = 'a3b79471234567890abcdef1234567890abcdef1'
const TEXT_MAX = 4000
const CONTEXT_MAX = 16000
const THREAD_MAX = 200
/** The app's thread takes a user's message only with room left for its answer: read-only from 199 messages. */
const THREAD_FULL_AT = THREAD_MAX - 1

/** The main thread finding's stored text, which the app keeps for a closed finding and a reopen writes back. */
const STORED_TEXT = {
  title: 'Missing org scope on save',
  where: '`ExperimentService.java:204`',
  what: "`save` writes without checking the caller's org.",
  failure: 'A user of one org overwrites another org’s experiment.',
  rule: 'Security - tenancy',
}

/** A finding the review closed, as the app serves it: the review file has no block for it, so it has no body. */
function close(finding: Finding) {
  finding.status = 'FIXED'
  delete finding.body
}

function problem(status: number, title: string, detail: string, code?: string, errors?: string[]) {
  const body: Problem = { type: 'about:blank', title, status, detail }
  if (code) body.code = code
  if (errors) body.errors = errors
  return HttpResponse.json(body, {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  })
}

function codePoints(text: string): number {
  return [...text].length
}

let serial = 0
/** A ULID-shaped id, 26 Crockford characters, unique in the mock. */
function newId(prefix: string): string {
  serial += 1
  return (prefix + String(serial).padStart(26 - prefix.length, '0')).slice(0, 26)
}

function now(): string {
  return new Date().toISOString()
}

/** The agent's answer to a message, and the proposal it makes with it. */
function reply(
  finding: Finding,
  replyTo: string,
  job: string,
): {
  message: ThreadMessage
  proposal: PendingEdit
} {
  const message: ThreadMessage = {
    id: newId('01JF5Q7AMS'),
    finding: finding.key,
    author: 'AGENT',
    text: 'The other callers reach `save` through `OrgFilter` too (`OrgFilter.java:41-47`). I propose adding that as evidence and saying so in What.',
    job,
    head: HEAD,
    replyTo,
    costUsd: 0.11,
    createdAt: now(),
  }
  const proposal: PendingEdit = {
    id: newId('01JF5Q7AED'),
    kind: 'text',
    payload: {
      what: '`save` writes without checking the org, though every current caller passes `OrgFilter` first.',
      anchors: [
        {
          commit: HEAD,
          path: 'polymon/web/OrgFilter.java',
          side: 'HEAD',
          lines: { start: 41, end: 47 },
        },
      ],
    },
    createdAt: message.createdAt,
    state: 'PROPOSED',
    origin: 'AGENT_PROPOSAL',
    rationale:
      'Every caller of `save` goes through `OrgFilter#doFilter`, which rejects requests without an org.',
    message: message.id,
    proposedBy: job,
    stale: false,
  }
  message.proposals = [proposal.id]
  return { message, proposal }
}

function events(job: JobDetail, turns: number): JobEvent[] {
  const list: JobEvent[] = []
  for (let turn = 1; turn <= turns; turn++) {
    list.push({
      job: job.id,
      sequence: turn,
      at: now(),
      type: 'usage',
      summary: `turn ${turn}`,
      detail: { kind: 'USAGE', turn, costUsd: 0.03 * turn, estimated: true },
    })
  }
  return list
}

function sse(job: JobDetail, ended: boolean): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      for (const event of job.recentEvents ?? []) {
        controller.enqueue(
          encoder.encode(
            `event: job-event\nid: ${event.sequence}\ndata: ${JSON.stringify(event)}\n\n`,
          ),
        )
      }
      if (ended) {
        // As the app's JobEventsController: the ending event above, then the job's status, then `end`
        const status = JSON.stringify(jobOf(job))
        controller.enqueue(encoder.encode(`event: job\ndata: ${status}\n\n`))
        controller.enqueue(encoder.encode(`event: end\ndata: ${status}\n\n`))
        controller.close()
      }
    },
  })
}

/** The job's ending, as the app stores it among its events: `succeeded`, `cancelled`... */
function ending(job: JobDetail): JobEvent {
  const events = job.recentEvents ?? []
  return {
    job: job.id,
    sequence: (events[events.length - 1]?.sequence ?? 0) + 1,
    at: job.finishedAt ?? now(),
    type: job.status.toLowerCase().replace(/_/g, '-'),
    summary: `Job ${job.status.toLowerCase().replace(/_/g, ' ')}`,
  }
}

function jobOf(detail: JobDetail): Job {
  const { recentEvents: _events, stages: _stages, params: _params, ...job } = detail
  return job
}

/** Seeds the state: the contract's thread, the hostile stale one, and what the options add. */
function seed(options: ThreadMockOptions): ThreadMockState {
  resetLiveFindings()
  const state: ThreadMockState = { threads: new Map(), jobs: new Map(), requests: [] }
  for (const thread of [MOCK_THREAD, STALE_THREAD]) {
    const copy = structuredClone(thread)
    if (options.remainingUsd !== undefined) copy.remainingUsd = options.remainingUsd
    state.threads.set(copy.finding, copy)
  }
  const main = state.threads.get(THREAD_FINDING_KEY)!
  const finding = liveFinding(THREAD_FINDING_KEY)!
  if (options.full) main.readOnly = true
  if (options.pendingSeverity) {
    finding.pendingEdits.push({
      id: '01JF5Q7A000000000000000ED9',
      kind: 'severity',
      payload: { from: 'WARNING', severity: 'SUGGESTION' },
      by: 'user',
      createdAt: '2026-12-11T10:30:00Z',
      state: 'PENDING',
      origin: 'USER',
    })
  }
  if (options.reopen) {
    close(finding)
    finding.pendingEdits.push({
      id: '01JF5Q7A000000000000000ED8',
      kind: 'reopen',
      // As the app writes an accepted reopen: the stored text it writes back, the reason and how it is exported
      payload: { ...STORED_TEXT, reason: 'The fix only covers one caller', reopenAs: 'SAME_ID' },
      by: 'user',
      createdAt: '2026-12-11T10:45:00Z',
      state: 'PENDING',
      origin: 'AGENT_PROPOSAL',
      rationale: 'The second caller still saves without the org.',
      message: '01JF5Q7A000000000000000MS2',
      proposedBy: '01JF5Q7A00000000000000ASK1',
    })
  }
  if (options.reopenProposal) {
    close(finding)
    const proposal: PendingEdit = {
      id: '01JF5Q7A000000000000000ED7',
      kind: 'reopen',
      payload: { ...STORED_TEXT, reason: 'The fix only covers one caller', reopenAs: 'NEW_ID' },
      by: 'agent',
      createdAt: '2026-12-11T10:45:00Z',
      state: 'PROPOSED',
      origin: 'AGENT_PROPOSAL',
      rationale: 'The second caller still saves without the org.',
      message: '01JF5Q7A000000000000000MS2',
      proposedBy: '01JF5Q7A00000000000000ASK1',
      stale: false,
    }
    main.proposals = [proposal]
    finding.proposals = [proposal]
  }
  if (options.running) {
    const last = main.messages.findLast((m) => m.author === 'USER')!
    start(state, finding, last.id, options)
  }
  return state
}

/** Starts the agent's reply to `replyTo`: a running ASK job on the thread. */
function start(
  state: ThreadMockState,
  finding: Finding,
  replyTo: string,
  options: ThreadMockOptions,
): JobDetail {
  const id = newId('01JF5Q7AJOB')
  const job: JobDetail = {
    id,
    type: 'ASK',
    pr: finding.pr,
    head: HEAD,
    status: 'RUNNING',
    priority: 'user',
    attempt: 1,
    createdAt: now(),
    startedAt: now(),
    model: 'claude-opus-5-5',
    effort: 'medium',
    stages: [],
    params: { target: 'FINDING', finding: finding.key, message: replyTo },
  }
  job.recentEvents = events(job, 2)
  state.jobs.set(id, { job, reads: options.runningReads ?? 2, finding: finding.key, replyTo })
  state.threads.get(finding.key)!.running = jobOf(job)
  return job
}

/** Ends a running reply: the agent's message and its proposal land, the job succeeds. */
function finish(state: ThreadMockState, id: string) {
  const entry = state.jobs.get(id)
  if (!entry || entry.job.status !== 'RUNNING') return
  const thread = state.threads.get(entry.finding)!
  const finding = liveFinding(entry.finding)!
  const { message, proposal } = reply(finding, entry.replyTo, id)
  thread.messages.push(message)
  thread.proposals.push(proposal)
  finding.proposals = [...(finding.proposals ?? []), proposal]
  finding.threadSize = thread.messages.length
  delete thread.running
  entry.job.status = 'SUCCEEDED'
  entry.job.finishedAt = now()
  entry.job.costUsd = message.costUsd
  entry.job.recentEvents = events(entry.job, 3)
  entry.job.recentEvents.push(ending(entry.job))
}

/** The proposal with this id, its thread and its finding, whatever its state. */
function findEdit(state: ThreadMockState, id: string) {
  for (const thread of state.threads.values()) {
    const finding = liveFinding(thread.finding)
    if (!finding) continue
    const proposal = thread.proposals.find((p) => p.id === id)
    if (proposal) return { thread, finding, proposal }
    if (
      finding.pendingEdits.some((e) => e.id === id) ||
      finding.closedEdits?.some((e) => e.id === id)
    ) {
      return { thread, finding, proposal: undefined }
    }
  }
  return undefined
}

function withoutProposal(thread: Thread, finding: Finding, id: string) {
  thread.proposals = thread.proposals.filter((p) => p.id !== id)
  finding.proposals = (finding.proposals ?? []).filter((p) => p.id !== id)
}

function closed(edit: PendingEdit, finding: Finding, state: ClosedEdit['state']): ClosedEdit {
  const { stale: _stale, staleChanges: _changes, state: _state, ...rest } = edit
  return {
    ...rest,
    finding: finding.key,
    state,
    lapsed: false,
    closedBy: 'user',
    closedAt: now(),
  }
}

export function createThreadHandlers(options: ThreadMockOptions = {}) {
  const state = seed(options)

  /** The session mock's tokens. A request without one is refused as the app's SessionTokenFilter does. */
  const authorised = async (request: Request, path: string) => {
    const token = request.headers.get('X-Skeptic-Session')
    let body: unknown = null
    try {
      body = await request.clone().json()
    } catch {
      // No body
    }
    state.requests.push({ method: request.method, path, token, body })
    return token !== null && token.startsWith('mock-session-token-')
  }
  const forbidden = () => problem(403, 'Forbidden', 'A session token is required')

  // With two MSW servers in one process (the global test server and a test's own), a request can reach a resolver
  // twice under one request id, its body read the first time. Answer each request once and replay the answer
  const answered = new Map<string, Promise<Response | undefined>>()
  type Resolver = Parameters<typeof http.get>[1]
  const once =
    (resolver: Resolver): Resolver =>
    (info) => {
      let answer = answered.get(info.requestId)
      if (!answer) {
        answer = Promise.resolve(resolver(info) as Response | undefined)
        answered.set(info.requestId, answer)
      }
      return answer.then((response) => response?.clone())
    }
  const get = (path: string, resolver: Resolver) => http.get(path, once(resolver))
  const post = (path: string, resolver: Resolver) => http.post(path, once(resolver))

  const handlers: HttpHandler[] = [
    get('/api/findings/:key/thread', ({ params }) => {
      const thread = state.threads.get(String(params.key))
      if (!thread) return undefined
      if (thread.running) {
        const entry = state.jobs.get(thread.running.id)
        if (entry && entry.job.status === 'RUNNING') {
          entry.reads -= 1
          entry.job.recentEvents = events(entry.job, Math.max(2, 4 - entry.reads))
          if (entry.reads < 0) finish(state, entry.job.id)
        }
      }
      const finding = liveFinding(thread.finding)
      if (finding) finding.threadSize = thread.messages.length
      if (thread.messages.length >= THREAD_FULL_AT) thread.readOnly = true
      return HttpResponse.json(thread)
    }),

    post('/api/findings/:key/thread/messages', async ({ params, request }) => {
      const key = String(params.key)
      const thread = state.threads.get(key)
      if (!thread) return undefined
      if (!(await authorised(request, `/api/findings/${key}/thread/messages`))) return forbidden()
      const body = (await request.json()) as Partial<NewThreadMessage> & Record<string, unknown>
      const extra = Object.keys(body).filter((k) => !['text', 'context', 'ask'].includes(k))
      if (
        typeof body.text !== 'string' ||
        typeof body.ask !== 'boolean' ||
        extra.length > 0 ||
        body.text.trim() === '' ||
        codePoints(body.text) > TEXT_MAX ||
        (body.context !== undefined &&
          (typeof body.context !== 'string' ||
            body.context === '' ||
            codePoints(body.context) > CONTEXT_MAX))
      ) {
        return problem(400, 'Bad Request', 'The message is not valid', undefined, [
          `text 1 to ${TEXT_MAX} code points, context at most ${CONTEXT_MAX}, ask required`,
        ])
      }
      if (thread.readOnly || thread.messages.length >= THREAD_FULL_AT) {
        return problem(409, 'Conflict', REFUSALS.THREAD_FULL, 'THREAD_FULL')
      }
      if (body.ask) {
        const asked = /^\/refuse ([A-Z_]+)/.exec(body.text)?.[1] as AskRefusal | undefined
        const code: AskRefusal | undefined =
          options.refuse ??
          (asked && asked in REFUSALS ? asked : undefined) ??
          (thread.running ? 'ASK_RUNNING' : undefined) ??
          (thread.remainingUsd <= 0 ? 'BUDGET_EXHAUSTED' : undefined)
        if (code) return problem(409, 'Conflict', REFUSALS[code], code)
      }
      const finding = liveFinding(key)!
      const message: ThreadMessage = {
        id: newId('01JF5Q7AMSG'),
        finding: key,
        author: 'USER',
        by: 'user',
        text: body.text,
        head: HEAD,
        createdAt: now(),
      }
      if (body.context !== undefined) message.context = body.context
      let job: JobDetail | undefined
      if (body.ask) {
        job = start(state, finding, message.id, options)
        message.job = job.id
      }
      thread.messages.push(message)
      finding.threadSize = thread.messages.length
      return HttpResponse.json(job ? { message, job: jobOf(job) } : { message }, { status: 202 })
    }),

    post('/api/edits/:id/accept', async ({ params, request }) => {
      const id = String(params.id)
      const found = findEdit(state, id)
      if (!found) return undefined
      if (!(await authorised(request, `/api/edits/${id}/accept`))) return forbidden()
      const { thread, finding, proposal } = found
      if (!proposal) {
        return problem(
          409,
          'Conflict',
          'The edit is not a proposal waiting for you',
          'PROPOSAL_DECIDED',
        )
      }
      let confirmStale = false
      try {
        confirmStale = ((await request.json()) as { confirmStale?: boolean })?.confirmStale === true
      } catch {
        // No body: not confirmed
      }
      if (proposal.stale && !confirmStale) {
        return problem(
          409,
          'Conflict',
          'The finding changed since the proposal was made',
          'PROPOSAL_STALE',
          proposal.staleChanges ?? [],
        )
      }
      const reopenAs = (proposal.payload as { reopenAs?: string }).reopenAs
      if (proposal.kind === 'reopen' && reopenAs === 'NEW_ID') {
        const fileId = finding.fileId ?? finding.key
        return problem(
          409,
          'Conflict',
          "The skill's linter does not accept a closed finding's id coming back",
          'REOPEN_NEEDS_NEW_ID',
          [`${fileId}: add the finding again with "Reopens ${fileId}." leading its What`],
        )
      }
      withoutProposal(thread, finding, id)
      const { stale: _stale, staleChanges: _changes, ...rest } = proposal
      const accepted: PendingEdit = { ...rest, state: 'PENDING', by: 'user' }
      const same = finding.pendingEdits.find((e) => e.kind === proposal.kind)
      if (same && proposal.kind === 'text') {
        // A text proposal is applied over the pending text edit
        accepted.payload = { ...same.payload, ...proposal.payload }
      }
      if (same) {
        finding.pendingEdits = finding.pendingEdits.filter((e) => e !== same)
        finding.closedEdits = [closed(same, finding, 'REPLACED'), ...(finding.closedEdits ?? [])]
      }
      finding.pendingEdits.push(accepted)
      if (proposal.kind === 'severity') {
        const to = (proposal.payload as { severity?: Finding['severity'] }).severity
        if (to) finding.severity = to
      }
      return HttpResponse.json(accepted)
    }),

    post('/api/edits/:id/reject', async ({ params, request }) => {
      const id = String(params.id)
      const found = findEdit(state, id)
      if (!found) return undefined
      if (!(await authorised(request, `/api/edits/${id}/reject`))) return forbidden()
      const { thread, finding, proposal } = found
      if (!proposal) {
        return problem(
          409,
          'Conflict',
          'The edit is not a proposal waiting for you',
          'PROPOSAL_DECIDED',
        )
      }
      let reason: string | undefined
      try {
        reason = ((await request.json()) as { reason?: string })?.reason
      } catch {
        // No body: no reason
      }
      withoutProposal(thread, finding, id)
      const rejected = closed(proposal, finding, 'REJECTED')
      if (reason) rejected.rejectReason = reason
      finding.closedEdits = [rejected, ...(finding.closedEdits ?? [])]
      return HttpResponse.json(rejected)
    }),

    // The ASK jobs a Send started. Any other job falls through to the jobs mocks
    get('/api/jobs/:id', ({ params }) => {
      const entry = state.jobs.get(String(params.id))
      return entry ? HttpResponse.json(entry.job) : undefined
    }),
    get('/api/jobs/:id/events', ({ params }) => {
      const entry = state.jobs.get(String(params.id))
      if (!entry) return undefined
      return new HttpResponse(sse(entry.job, entry.job.status !== 'RUNNING'), {
        headers: { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache' },
      })
    }),
    post('/api/jobs/:id/cancel', async ({ params, request }) => {
      const id = String(params.id)
      const entry = state.jobs.get(id)
      if (!entry) return undefined
      if (!(await authorised(request, `/api/jobs/${id}/cancel`))) return forbidden()
      if (entry.job.status === 'RUNNING') {
        entry.job.status = 'CANCELLED'
        entry.job.finishedAt = now()
        entry.job.costUsd = 0.03
        entry.job.recentEvents = [...(entry.job.recentEvents ?? []), ending(entry.job)]
        const thread = state.threads.get(entry.finding)!
        delete thread.running
        thread.messages.push({
          id: newId('01JF5Q7AMSY'),
          finding: entry.finding,
          author: 'SYSTEM',
          text: 'The reply was cancelled (ASK_CANCELLED).',
          job: id,
          head: HEAD,
          replyTo: entry.replyTo,
          costUsd: 0.03,
          createdAt: now(),
        })
      }
      return HttpResponse.json(jobOf(entry.job), { status: 202 })
    }),

    // A reopen the linter cannot take back with its id: the export says so, and the finding is added again
    post('/api/prs/:n/export', async ({ params, request }) => {
      const reopened = [...state.threads.keys()]
        .map((key) => liveFinding(key)!)
        .filter((f) => f.pr === Number(params.n) && f.pendingEdits.some((e) => e.kind === 'reopen'))
      if (reopened.length === 0) return undefined
      if (!(await authorised(request, `/api/prs/${params.n}/export`))) return forbidden()
      return problem(
        409,
        'Conflict',
        "The skill's linter does not accept a closed finding id coming back",
        'REOPEN_NEEDS_NEW_ID',
        reopened.map((f) => f.fileId ?? f.key),
      )
    }),
    post('/api/edits/:id/undo', async ({ params, request }) => {
      const id = String(params.id)
      const finding = [...state.threads.keys()]
        .map((key) => liveFinding(key)!)
        .find((f) => f.pendingEdits.some((e) => e.id === id))
      if (!finding) return undefined
      if (!(await authorised(request, `/api/edits/${id}/undo`))) return forbidden()
      const edit = finding.pendingEdits.find((e) => e.id === id)!
      finding.pendingEdits = finding.pendingEdits.filter((e) => e.id !== id)
      finding.closedEdits = [closed(edit, finding, 'UNDONE'), ...(finding.closedEdits ?? [])]
      return HttpResponse.json(edit)
    }),
    post('/api/prs/:n/findings', async ({ params, request }) => {
      if (!options.reopen && !options.reopenProposal) return undefined
      if (!(await authorised(request, `/api/prs/${params.n}/findings`))) return forbidden()
      const body = (await request.json()) as NewFinding
      const key = newId('01JF5Q7AADD')
      const finding: Finding = {
        key,
        pr: Number(params.n),
        severity: body.severity,
        title: body.title,
        origin: 'HUMAN',
        status: 'DRAFT',
        introduced: body.introduced ?? 'INTRODUCED',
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
          {
            id: newId('01JF5Q7AEDA'),
            kind: 'add',
            payload: {
              ...body,
              anchor: {
                commit: body.anchor.head ?? HEAD,
                path: body.anchor.path,
                side: body.anchor.side,
                lines: body.anchor.lines,
              },
            },
            by: 'user',
            createdAt: now(),
            state: 'PENDING',
            origin: 'USER',
          },
        ],
        proposals: [],
        threadSize: 0,
      }
      addMockFinding(finding)
      return HttpResponse.json(finding, { status: 201 })
    }),
  ]

  return { state, handlers }
}

/** The thread mocks of `yarn dev:mock` and the e2e build: a reply runs for three reads of the thread. */
export const threadsHandlers: HttpHandler[] = createThreadHandlers({ runningReads: 3 }).handlers
