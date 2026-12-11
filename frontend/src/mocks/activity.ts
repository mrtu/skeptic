import { http, HttpResponse, type HttpHandler } from 'msw'
import type { components } from '../api/schema'
import { fieldsOf } from '../features/edits/fields'
import { liveFinding, MOCK_FINDING_EVENTS, STALE_FINDING_KEY, THREAD_FINDING_KEY } from './findings'

type Schemas = components['schemas']
type Finding = Schemas['Finding']
type PendingEditOrigin = NonNullable<Schemas['PendingEdit']['origin']>
/**
 * The contract's event with the edit `refs.edit` names, as the app's HistoryJson serves it (wave THR review, T7-2): a
 * pending edit changes no stored field, so an edit event's `before` and `after` are equal, and only `edit` says what
 * it did.
 */
type FindingEvent = Schemas['FindingEvent'] & {
  edit?: {
    id: string
    kind: Schemas['PendingEdit']['kind']
    payload: Schemas['PendingEdit']['payload']
    origin: PendingEditOrigin
  }
}
type FindingSnapshot = Schemas['FindingSnapshot']
type ActivityItem = Schemas['ActivityItem']
type ReviewRun = Schemas['ReviewRun']
type RollbackPlan = Schemas['RollbackPlan']
type RollbackStep = Schemas['RollbackStep']
type PendingEdit = Schemas['PendingEdit']
type ClosedEdit = Schemas['ClosedEdit']
type Problem = Schemas['Problem']

/*
 * A finding's history, the PR's activity and rollback (THR §4-5), as the app's HistoryController sends them:
 * `/api/findings/{key}/events` (newest first, paged by event id), `/api/prs/{n}/activity` (events and review runs,
 * newest first, a `next` cursor, repeatable `actor` and `operation` filters that leave the runs out) and
 * `/api/findings/{key}/rollback` (a preview with 200, the edits with 201, 409 ROLLBACK_PLAN_CHANGED with the new plan).
 *
 * PR 18287's history has every operation and every actor kind. The thread finding was Fixed once, so reverting to
 * that event plans a void the preview calls approximate. The hostile finding (18287-S1) changes under its first
 * rollback, as a review merging meanwhile would, so its first Confirm is refused with the new plan.
 */

const PR = 18287
const HEAD = 'a3b79471234567890abcdef1234567890abcdef1'
const OLD_HEAD = '9f8e7d6c5b4a39281706f5e4d3c2b1a098765432'
const FIX_HEAD = '5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d'

export const REVIEW_1 = '01JD0REV1EW000000000000001'
export const REVIEW_2 = '01JDZREV1EW000000000000001'
export const REVIEW_3 = '01JE0REV1EW000000000000001'
export const EXPORT_JOB = '01JDE0EXP0RT00000000000001'
export const CARRY_JOB = '01JEA0CARRY000000000000001'
const STALE_ASK_JOB = '01JF5Q7A00000000000000ASK3'

/** The findings of the mock PR the history is about, by key (`findings.ts`). */
export const W1_KEY = '01JDABCDEF1234567890ABCDEFG'
export const B1_KEY = '01JDABCDEF1234567890ABCDEFI'
/** A draft a review discarded: no longer in the PR's findings, its history kept. */
export const DRAFT_KEY = '01JF5Q7A000000000000DRAFT1'

/** An event id: 26 Crockford characters, the tag at the end. */
function id(tag: string): string {
  return `01JF5Q7A${tag.padStart(18, '0')}`
}

/** The thread finding's Fixed event: reverting to it voids the finding, approximately. */
export const FIXED_EVENT = id('EV1F')
/** B1's creation, which a rollback reverted the finding to. */
export const B1_CREATED = id('B1E01')
export const B1_ROLLBACK = id('B1E08')
/** The hostile finding's creation: its first rollback is refused with a new plan. */
export const S1_CREATED = id('S1E01')

export const HOSTILE_REASON =
  'Not needed <img src="https://evil.example/r.gif" onerror="window.__histXss=1"> ask @netspringio/security ' +
  '[why](javascript:window.__histXss=1) \u202Eesrever\u202C hidden\u200Djoiner'
export const HOSTILE_LOG = '2026-12-11 re-review <script>window.__histXss=1</script> <b>bold</b>'
export const HOSTILE_TITLE =
  'Name the constant <img src=x onerror="window.__histXss=1"> \u202Eevil\u202C'

function snap(fields: Partial<FindingSnapshot> & Pick<FindingSnapshot, 'status' | 'severity'>) {
  return { origin: 'FILE' as const, ...fields }
}

const T = THREAD_FINDING_KEY
const S = STALE_FINDING_KEY
const W1 = { fileId: '18287-W1', title: 'Incomplete validation' }
const B1 = { fileId: '18287-B1', title: 'Potential SQL injection' }
const B1_ANCHOR = {
  commit: HEAD,
  path: 'polymon/db/QueryBuilder.java',
  side: 'HEAD' as const,
  lines: { start: 45, end: 48 },
}

/** The edit an event names, as the app serves it beside `refs.edit`. */
function edit(
  tag: string,
  kind: Schemas['PendingEdit']['kind'],
  payload: Record<string, unknown>,
  origin: PendingEditOrigin = 'USER',
) {
  return { refs: { edit: id(tag) }, edit: { id: id(tag), kind, payload, origin } }
}

function ev(
  finding: string,
  tag: string,
  at: string,
  fields: Omit<FindingEvent, 'id' | 'finding' | 'pr' | 'at' | 'refs' | 'backfilled'> &
    Partial<Pick<FindingEvent, 'refs' | 'backfilled'>>,
): FindingEvent {
  return { id: id(tag), finding, pr: PR, at, refs: {}, backfilled: false, ...fields }
}

/** The history of PR 18287 beyond the contract commit's six events of the thread finding. */
const MORE_EVENTS: FindingEvent[] = [
  // The thread finding: fixed by a re-review, regressed in the next
  ev(T, 'EV1F', '2026-12-10T15:00:00Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_2 },
    operation: 'MERGED',
    reason: 'Fixed at 5c6d7e8: save checks the org',
    head: FIX_HEAD,
    before: snap({
      status: 'OPEN',
      severity: 'WARNING',
      fileId: '18287-W3',
      title: 'Missing scope',
    }),
    after: snap({
      status: 'FIXED',
      severity: 'WARNING',
      fileId: '18287-W3',
      title: 'Missing scope',
    }),
    refs: { job: REVIEW_2, logEntry: '2026-12-10 re-review' },
    revertible: true,
  }),
  ev(T, 'EV1R', '2026-12-11T09:14:59Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_3 },
    operation: 'MERGED',
    reason: 'Regressed: the org check was removed again',
    head: HEAD,
    before: snap({
      status: 'FIXED',
      severity: 'WARNING',
      fileId: '18287-W3',
      title: 'Missing scope',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'WARNING',
      fileId: '18287-W3',
      title: 'Missing scope',
    }),
    refs: { job: REVIEW_3 },
    revertible: true,
  }),

  // 18287-W1: a draft from before history was kept, accepted, exported and numbered, an edit that lapsed, carried
  ev(W1_KEY, 'W1E01', '2026-12-04T08:00:00Z', {
    actor: { kind: 'SYSTEM' },
    operation: 'CREATED',
    after: snap({ status: 'DRAFT', severity: 'WARNING', origin: 'SUBMISSION', title: W1.title }),
    backfilled: true,
    revertible: true,
  }),
  ev(W1_KEY, 'W1E02', '2026-12-04T08:30:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'EDIT_MADE',
    ...edit('W1ED1', 'accept', {
      title: W1.title,
      where: '`ExperimentHandler.java:98`',
      what: 'The handler validates the name but not the variants.',
      failure: 'An experiment without variants is saved.',
      rule: 'Correctness - validation',
    }),
    before: snap({ status: 'DRAFT', severity: 'WARNING', origin: 'SUBMISSION', title: W1.title }),
    after: snap({ status: 'DRAFT', severity: 'WARNING', origin: 'SUBMISSION', title: W1.title }),
    revertible: true,
  }),
  ev(W1_KEY, 'W1E03', '2026-12-04T09:00:00Z', {
    actor: { kind: 'EXPORT_JOB', id: EXPORT_JOB },
    operation: 'EXPORTED',
    head: OLD_HEAD,
    before: snap({ status: 'DRAFT', severity: 'WARNING', origin: 'SUBMISSION', title: W1.title }),
    after: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', title: W1.title }),
    refs: { job: EXPORT_JOB, edit: id('W1ED1'), logEntry: '2026-12-04 human pass' },
    edit: edit('W1ED1', 'accept', { title: W1.title }).edit,
    revertible: true,
  }),
  ev(W1_KEY, 'W1E04', '2026-12-04T09:00:00Z', {
    actor: { kind: 'EXPORT_JOB', id: EXPORT_JOB },
    operation: 'ID_ASSIGNED',
    head: OLD_HEAD,
    before: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', title: W1.title }),
    after: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    refs: { job: EXPORT_JOB },
    revertible: true,
  }),
  ev(W1_KEY, 'W1E05', '2026-12-04T09:00:30Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'EDIT_MADE',
    ...edit('W1ED2', 'severity', { from: 'WARNING', severity: 'NIT' }),
    before: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    after: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    revertible: true,
  }),
  ev(W1_KEY, 'W1E06', '2026-12-04T10:01:00Z', {
    actor: { kind: 'EXPORT_JOB', id: EXPORT_JOB },
    operation: 'LAPSED',
    reason: '18287-W1 is no longer in the Findings section and the log closes it',
    refs: { job: EXPORT_JOB, edit: id('W1ED2') },
    edit: edit('W1ED2', 'severity', { from: 'WARNING', severity: 'NIT' }).edit,
    before: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    after: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    revertible: true,
  }),
  ev(W1_KEY, 'W1E07', '2026-12-09T12:00:00Z', {
    actor: { kind: 'CARRY_JOB', id: CARRY_JOB },
    operation: 'CARRIED_FORWARD',
    reason: 'Carried forward: rebase only, rebase_check.sh found the same changes',
    head: HEAD,
    before: snap({
      status: 'OPEN',
      severity: 'WARNING',
      origin: 'SUBMISSION',
      ...W1,
      anchor: {
        ...B1_ANCHOR,
        commit: OLD_HEAD,
        path: 'polymon/handlers/ExperimentHandler.java',
        lines: { start: 98, end: 101 },
      },
    }),
    after: snap({
      status: 'OPEN',
      severity: 'WARNING',
      origin: 'SUBMISSION',
      ...W1,
      anchor: {
        ...B1_ANCHOR,
        path: 'polymon/handlers/ExperimentHandler.java',
        lines: { start: 102, end: 105 },
        state: 'MOVED',
      },
    }),
    refs: { job: CARRY_JOB },
    revertible: true,
  }),
  ev(W1_KEY, 'W1E08', '2026-12-09T13:00:00Z', {
    actor: { kind: 'SYSTEM' },
    operation: 'FILE_RESTORED',
    reason: 'The review file was restored from the backup of 2026-12-09 12:00',
    before: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    after: snap({ status: 'OPEN', severity: 'WARNING', origin: 'SUBMISSION', ...W1 }),
    revertible: true,
  }),

  // 18287-B1: edits made, replaced and undone, an unattributed change, a void exported, then rolled back
  ev(B1_KEY, 'B1E01', '2026-12-10T08:02:00Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_1 },
    operation: 'CREATED',
    head: OLD_HEAD,
    after: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    refs: { job: REVIEW_1 },
    revertible: true,
  }),
  ev(B1_KEY, 'B1E02', '2026-12-10T10:00:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'EDIT_MADE',
    reason: 'Parameterised further down',
    ...edit('B1ED1', 'void', { reason: 'Parameterised further down' }),
    before: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    revertible: true,
  }),
  ev(B1_KEY, 'B1E03', '2026-12-10T10:05:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'EDIT_REPLACED',
    reason: 'Parameterised in QueryRunner',
    ...edit('B1ED2', 'void', { reason: 'Parameterised in QueryRunner' }),
    before: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    revertible: true,
  }),
  ev(B1_KEY, 'B1E04', '2026-12-10T10:10:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'EDIT_UNDONE',
    ...edit('B1ED2', 'void', { reason: 'Parameterised in QueryRunner' }),
    before: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    revertible: true,
  }),
  ev(B1_KEY, 'B1E05', '2026-12-10T11:00:00Z', {
    actor: { kind: 'UNATTRIBUTED' },
    operation: 'CHANGED',
    before: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated into the SQL.',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated directly into the SQL query.',
    }),
    revertible: true,
  }),
  ev(B1_KEY, 'B1E06', '2026-12-10T12:00:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'EDIT_MADE',
    reason: 'The input is validated in the handler',
    ...edit('B1ED3', 'void', { reason: 'The input is validated in the handler' }),
    before: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated directly into the SQL query.',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'BLOCKER',
      ...B1,
      what: 'User input is concatenated directly into the SQL query.',
    }),
    revertible: true,
  }),
  ev(B1_KEY, 'B1E07', '2026-12-10T12:30:00Z', {
    actor: { kind: 'EXPORT_JOB', id: EXPORT_JOB },
    operation: 'EXPORTED',
    head: HEAD,
    before: snap({ status: 'OPEN', severity: 'BLOCKER', ...B1 }),
    after: snap({ status: 'VOIDED', severity: 'BLOCKER', ...B1 }),
    refs: { job: EXPORT_JOB, edit: id('B1ED3') },
    edit: edit('B1ED3', 'void', { reason: 'The input is validated in the handler' }).edit,
    revertible: true,
  }),
  ev(B1_KEY, 'B1E08', '2026-12-10T13:00:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'ROLLBACK_REQUESTED',
    head: HEAD,
    before: snap({ status: 'VOIDED', severity: 'BLOCKER', ...B1 }),
    after: snap({ status: 'VOIDED', severity: 'BLOCKER', ...B1 }),
    refs: { rollbackOf: B1_CREATED, edit: id('B1ED4') },
    edit: edit(
      'B1ED4',
      'reopen',
      {
        title: B1.title,
        reason: 'Reverted to the state of event ' + id('B1E01'),
        reopenAs: 'SAME_ID',
      },
      'ROLLBACK',
    ).edit,
    revertible: true,
  }),
  ev(B1_KEY, 'B1E09', '2026-12-10T13:30:00Z', {
    actor: { kind: 'EXPORT_JOB', id: EXPORT_JOB },
    operation: 'EXPORTED',
    reason: 'Reopened by the reviewer',
    head: HEAD,
    before: snap({ status: 'VOIDED', severity: 'BLOCKER', ...B1 }),
    after: snap({ status: 'OPEN', severity: 'BLOCKER', ...B1 }),
    refs: { job: EXPORT_JOB, edit: id('B1ED4') },
    edit: edit(
      'B1ED4',
      'reopen',
      {
        title: B1.title,
        reason: 'Reverted to the state of event ' + id('B1E01'),
        reopenAs: 'SAME_ID',
      },
      'ROLLBACK',
    ).edit,
    revertible: true,
  }),

  // 18287-S1, the hostile finding: its thread, proposals decided and lapsed, a review's merge with hostile text
  ev(S, 'S1E01', '2026-12-10T08:02:00Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_1 },
    operation: 'CREATED',
    head: OLD_HEAD,
    after: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the constant',
    }),
    refs: { job: REVIEW_1 },
    revertible: true,
  }),
  ev(S, 'S1E02', '2026-12-11T09:00:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'MESSAGE_POSTED',
    head: OLD_HEAD,
    refs: { message: '01JF5Q7A000000000000000MS4', job: STALE_ASK_JOB },
  }),
  ev(S, 'S1E03', '2026-12-11T09:02:00Z', {
    actor: { kind: 'ASK_JOB', id: STALE_ASK_JOB },
    operation: 'MESSAGE_POSTED',
    head: OLD_HEAD,
    refs: { message: '01JF5Q7A000000000000000MS5', job: STALE_ASK_JOB },
  }),
  ev(S, 'S1E04', '2026-12-11T09:02:00Z', {
    actor: { kind: 'ASK_JOB', id: STALE_ASK_JOB },
    operation: 'PROPOSAL_MADE',
    head: OLD_HEAD,
    refs: {
      edit: '01JF5Q7A000000000000000ED2',
      message: '01JF5Q7A000000000000000MS5',
      job: STALE_ASK_JOB,
    },
  }),
  ev(S, 'S1E05', '2026-12-11T09:15:00Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_3 },
    operation: 'MERGED',
    head: HEAD,
    before: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: HOSTILE_TITLE,
    }),
    after: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
    refs: { job: REVIEW_3, logEntry: HOSTILE_LOG },
    revertible: true,
  }),
  ev(S, 'S1E06', '2026-12-11T09:20:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'PROPOSAL_REJECTED',
    reason: HOSTILE_REASON,
    ...edit('S1ED1', 'severity', { from: 'SUGGESTION', severity: 'NIT' }, 'AGENT_PROPOSAL'),
    before: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
  }),
  ev(S, 'S1E07', '2026-12-11T09:21:00Z', {
    actor: { kind: 'SYSTEM' },
    operation: 'PROPOSAL_LAPSED',
    reason: 'The review file was replaced',
    ...edit('S1ED2', 'text', { title: 'Name the retry limit' }, 'AGENT_PROPOSAL'),
    before: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
  }),
  ev(S, 'S1E08', '2026-12-11T09:22:00Z', {
    actor: { kind: 'USER', id: 'user' },
    operation: 'PROPOSAL_ACCEPTED',
    ...edit('S1ED3', 'severity', { from: 'SUGGESTION', severity: 'NIT' }, 'AGENT_PROPOSAL'),
    before: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
    after: snap({
      status: 'OPEN',
      severity: 'SUGGESTION',
      fileId: '18287-S1',
      title: 'Name the retry constant',
    }),
    revertible: true,
  }),
  ev(S, 'S1E09', '2026-12-11T09:25:00Z', {
    actor: { kind: 'SYSTEM' },
    operation: 'MESSAGE_POSTED',
    reason: 'The agent gave no reply',
    refs: { message: id('S1MS9') },
  }),

  // A draft a re-review wrote and discarded
  ev(DRAFT_KEY, 'D01', '2026-12-11T09:15:00Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_3 },
    operation: 'CREATED',
    head: HEAD,
    after: snap({ status: 'DRAFT', severity: 'NIT', origin: 'SUBMISSION', title: 'Unused import' }),
    refs: { job: REVIEW_3 },
    revertible: true,
  }),
  ev(DRAFT_KEY, 'D02', '2026-12-11T09:40:00Z', {
    actor: { kind: 'REVIEW_JOB', id: REVIEW_3 },
    operation: 'DRAFT_DISCARDED',
    reason: 'The review ended without submitting it',
    head: HEAD,
    before: snap({
      status: 'DRAFT',
      severity: 'NIT',
      origin: 'SUBMISSION',
      title: 'Unused import',
    }),
    refs: { job: REVIEW_3 },
  }),
]

/** PR 18287's review runs, as `/api/prs/{n}/reviews` lists them. */
const RUNS: ReviewRun[] = [
  {
    kind: 'RE_REVIEW',
    source: 'SKEPTIC',
    date: '2026-12-11T09:14:00Z',
    head: HEAD,
    job: REVIEW_3,
    status: 'SUCCEEDED',
    model: 'claude-opus-5-5',
    effort: 'high',
    costUsd: 4.1,
    turns: 38,
    verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
    findings: { BLOCKER: 1, WARNING: 3, SUGGESTION: 1 },
  },
  {
    kind: 'RE_REVIEW',
    source: 'SKEPTIC',
    date: '2026-12-10T14:55:00Z',
    head: FIX_HEAD,
    job: REVIEW_2,
    status: 'SUCCEEDED',
    model: 'claude-opus-5-5',
    effort: 'high',
    costUsd: 3.2,
    turns: 31,
    verdict: { text: 'Comment', kind: 'COMMENT' },
    findings: { BLOCKER: 1, WARNING: 2, SUGGESTION: 1 },
  },
  { kind: 'HUMAN_PASS', source: 'FILE_LOG', date: '2026-12-10', head: 'e1f2c8b' },
  {
    kind: 'INITIAL',
    source: 'SKEPTIC',
    date: '2026-12-10T08:00:00Z',
    head: OLD_HEAD,
    job: REVIEW_1,
    status: 'SUCCEEDED',
    model: 'claude-opus-5-5',
    effort: 'high',
    costUsd: 5.4,
    turns: 47,
    verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
    findings: { BLOCKER: 1, WARNING: 3, SUGGESTION: 1 },
  },
]

/** Every event of the mock PR, the contract commit's and these. */
export const MOCK_PR_EVENTS: readonly FindingEvent[] = [...MOCK_FINDING_EVENTS, ...MORE_EVENTS]

export interface ActivityMockOptions {
  /** Findings whose first Confirm finds the plan moved: a review merges meanwhile. The hostile finding's by default. */
  planChangesOnce?: string[]
}

export interface ActivityMockState {
  events: FindingEvent[]
  /** Findings whose plan moves at their next Confirm. */
  planChangesOnce: Set<string>
  /** Every rollback request, with the session header it carried. */
  requests: { path: string; token: string | null; body: unknown }[]
}

/** Newest first: by time, then by id, as the app orders them. */
function newestFirst(a: { at: string; id: string }, b: { at: string; id: string }): number {
  if (a.at !== b.at) return a.at < b.at ? 1 : -1
  return a.id < b.id ? 1 : a.id > b.id ? -1 : 0
}

function problem(status: number, detail: string, extra: Record<string, unknown> = {}) {
  const body: Problem & Record<string, unknown> = {
    type: 'about:blank',
    title:
      status === 409
        ? 'Conflict'
        : status === 404
          ? 'Not Found'
          : status === 403
            ? 'Forbidden'
            : 'Bad Request',
    status,
    detail,
    ...extra,
  }
  return HttpResponse.json(body, {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  })
}

function limitOf(url: URL, fallback: number): number | undefined {
  const raw = url.searchParams.get('limit')
  if (raw === null) return fallback
  const n = Number(raw)
  return Number.isInteger(n) && n >= 1 && n <= 500 ? n : undefined
}

const CLOSED = new Set(['FIXED', 'NOT_RELEVANT', 'VOIDED'])
const STATUS_WORDS: Record<string, string> = {
  FIXED: 'Fixed',
  NOT_RELEVANT: 'Not relevant',
  VOIDED: 'Voided',
}

async function sha256(text: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text))
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('')
}

/**
 * The inverse edits that bring the finding back to the target's state (THR §5.1), as the app's planner makes them:
 * pending edits made since are undone, then each difference of the store gets its edit.
 */
async function planOf(target: FindingEvent, finding: Finding): Promise<RollbackPlan> {
  const edits: RollbackStep[] = []
  const approximations: string[] = []
  for (const edit of finding.pendingEdits) {
    if (edit.state !== 'PROPOSED' && edit.createdAt > target.at) {
      edits.push({ action: 'UNDO', kind: edit.kind, edit: edit.id })
    }
  }
  const after = target.after
  if (after) {
    if (after.severity !== finding.severity) {
      edits.push({
        action: 'CREATE',
        kind: 'severity',
        payload: { from: finding.severity, severity: after.severity },
      })
    }
    const now = fieldsOf(finding.title, finding.body)
    const text: Record<string, string> = {}
    for (const name of ['title', 'where', 'what', 'failure', 'rule'] as const) {
      const value = after[name]
      if (value !== undefined && value !== now[name]) text[name] = value
    }
    if (Object.keys(text).length > 0) edits.push({ action: 'CREATE', kind: 'text', payload: text })
    const primary = finding.anchors.find((a) => a.role === 'PRIMARY')
    if (
      after.anchor &&
      primary &&
      (after.anchor.path !== primary.path || after.anchor.lines.start !== primary.lines.start)
    ) {
      const { start, end } = after.anchor.lines
      edits.push({
        action: 'CREATE',
        kind: 'anchor',
        payload: {
          where: `${after.anchor.path}:${start === end ? start : `${start}-${end}`}`,
          anchor: { ...after.anchor, commit: HEAD, state: undefined },
        },
      })
    }
    const wasClosed = CLOSED.has(after.status)
    const isClosed = CLOSED.has(finding.status)
    if (wasClosed && !isClosed) {
      const word = STATUS_WORDS[after.status]
      edits.push({
        action: 'CREATE',
        kind: 'void',
        payload: { reason: `Reverted to its state of ${target.at.slice(0, 10)}: ${word}` },
      })
      if (after.status !== 'VOIDED') {
        approximations.push(
          `The finding was ${word} then. A human pass can only void a finding, so it is voided with a reason that names ${word}.`,
        )
      }
    } else if (!wasClosed && isClosed) {
      edits.push({
        action: 'CREATE',
        kind: 'reopen',
        // As the app's: the stored text written back, the reason, and how it is exported
        payload: {
          ...fieldsOf(finding.title, finding.body),
          reason: `Reverted to its state of ${target.at.slice(0, 10)}`,
          reopenAs: 'SAME_ID',
        },
      })
    }
  }
  const planSha256 = await sha256(JSON.stringify({ to: target.id, edits }))
  return { to: target.id, edits, approximations, planSha256 }
}

let serial = 0
function newId(tag: string): string {
  serial += 1
  return id(`${tag}${String(serial).padStart(4, '0')}`)
}

function snapshotOf(finding: Finding): FindingSnapshot {
  const fields = fieldsOf(finding.title, finding.body)
  return {
    status: finding.status,
    severity: finding.severity,
    origin: finding.origin,
    ...(finding.fileId ? { fileId: finding.fileId } : {}),
    ...fields,
  }
}

/** A review that merges while the preview is open: the severity moves, and the plan with it. */
function mergeMeanwhile(state: ActivityMockState, finding: Finding) {
  const before = snapshotOf(finding)
  finding.severity = finding.severity === 'NIT' ? 'SUGGESTION' : 'NIT'
  state.events.push({
    id: newId('MRG'),
    finding: finding.key,
    pr: PR,
    at: new Date().toISOString(),
    actor: { kind: 'REVIEW_JOB', id: REVIEW_3 },
    operation: 'MERGED',
    reason: 'A re-review lowered the severity',
    head: HEAD,
    before,
    after: snapshotOf(finding),
    refs: { job: REVIEW_3 },
    backfilled: false,
    revertible: true,
  })
}

/** Applies the plan: undoes the edits made since and creates the rest, origin ROLLBACK and pending. */
function applyPlan(
  state: ActivityMockState,
  finding: Finding,
  target: FindingEvent,
  plan: RollbackPlan,
) {
  const before = snapshotOf(finding)
  const created: PendingEdit[] = []
  const closed: ClosedEdit[] = []
  for (const step of plan.edits) {
    if (step.action === 'UNDO') {
      const edit = finding.pendingEdits.find((e) => e.id === step.edit)
      if (!edit) continue
      finding.pendingEdits = finding.pendingEdits.filter((e) => e !== edit)
      const { stale: _stale, staleChanges: _changes, state: _state, ...rest } = edit
      closed.push({
        ...rest,
        finding: finding.key,
        state: 'UNDONE',
        lapsed: false,
        closedBy: 'user',
        closedAt: new Date().toISOString(),
      })
      continue
    }
    // One pending edit per kind: a rollback's replaces the one there
    finding.pendingEdits = finding.pendingEdits.filter((e) => e.kind !== step.kind)
    const edit: PendingEdit = {
      id: newId('RB'),
      kind: step.kind,
      payload: step.payload ?? {},
      by: 'user',
      createdAt: new Date().toISOString(),
      state: 'PENDING',
      origin: 'ROLLBACK',
    }
    finding.pendingEdits.push(edit)
    created.push(edit)
  }
  finding.closedEdits = [...closed, ...(finding.closedEdits ?? [])]
  const event: FindingEvent = {
    id: newId('RBE'),
    finding: finding.key,
    pr: PR,
    at: new Date().toISOString(),
    actor: { kind: 'USER', id: 'user' },
    operation: 'ROLLBACK_REQUESTED',
    reason: `Reverted to its state of ${target.at.slice(0, 16).replace('T', ' ')}`,
    head: HEAD,
    before,
    after: snapshotOf(finding),
    refs: { rollbackOf: target.id, ...(created[0] ? { edit: created[0].id } : {}) },
    ...(created[0]
      ? {
          edit: {
            id: created[0].id,
            kind: created[0].kind,
            payload: created[0].payload,
            origin: 'ROLLBACK' as const,
          },
        }
      : {}),
    backfilled: false,
    revertible: true,
  }
  state.events.push(event)
  return { event: event.id, edits: created }
}

export function createActivityHandlers(options: ActivityMockOptions = {}) {
  const state: ActivityMockState = {
    events: structuredClone([...MOCK_PR_EVENTS]),
    planChangesOnce: new Set(options.planChangesOnce ?? [STALE_FINDING_KEY]),
    requests: [],
  }

  // With two MSW servers in one process (the global test server and a test's own), a request can reach a resolver
  // twice under one request id. Answer each request once and replay the answer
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

  const handlers: HttpHandler[] = [
    http.get(
      '/api/findings/:key/events',
      once(({ params, request }) => {
        const key = String(params.key)
        const url = new URL(request.url)
        const limit = limitOf(url, 50)
        if (limit === undefined) return problem(400, 'limit must be between 1 and 500')
        const all = state.events.filter((e) => e.finding === key).sort(newestFirst)
        const known = all.length > 0 || liveFinding(key) !== undefined
        if (!known) return problem(404, `No finding ${key}`)
        const before = url.searchParams.get('before')
        const from = before ? all.findIndex((e) => e.id === before) + 1 : 0
        if (before && from === 0) return HttpResponse.json([])
        return HttpResponse.json(all.slice(from, from + limit))
      }),
    ),

    http.get(
      '/api/prs/:n/activity',
      once(({ params, request }) => {
        const n = Number(params.n)
        if (n !== PR) return HttpResponse.json({ items: [] })
        const url = new URL(request.url)
        const limit = limitOf(url, 100)
        if (limit === undefined) return problem(400, 'limit must be between 1 and 500')
        const actors = url.searchParams.getAll('actor').flatMap((a) => a.split(','))
        const operations = url.searchParams.getAll('operation').flatMap((o) => o.split(','))
        const events = state.events.filter(
          (e) =>
            (actors.length === 0 || actors.includes(e.actor.kind)) &&
            (operations.length === 0 || operations.includes(e.operation)),
        )
        const items: (ActivityItem & { key: string })[] = [
          ...events.map((event) => ({
            type: 'EVENT' as const,
            at: event.at,
            event,
            key: event.id,
          })),
          ...(actors.length === 0 && operations.length === 0
            ? RUNS.map((run) => ({
                type: 'REVIEW_RUN' as const,
                at: run.date.length === 10 ? `${run.date}T00:00:00Z` : run.date,
                run,
                key: `run-${run.job ?? run.date}`,
              }))
            : []),
        ].sort((a, b) => newestFirst({ at: a.at, id: a.key }, { at: b.at, id: b.key }))
        const before = url.searchParams.get('before')
        const from = before ? items.findIndex((i) => i.key === before) + 1 : 0
        if (before && from === 0) return problem(400, 'before must be the next of an earlier page')
        const page = items.slice(from, from + limit)
        const more = from + limit < items.length
        return HttpResponse.json({
          items: page.map(({ key: _key, ...item }) => item),
          ...(more ? { next: page[page.length - 1].key } : {}),
        })
      }),
    ),

    http.post(
      '/api/findings/:key/rollback',
      once(async ({ params, request }) => {
        const key = String(params.key)
        const token = request.headers.get('X-Skeptic-Session')
        let body: { to?: unknown; preview?: unknown; planSha256?: unknown } = {}
        try {
          body = (await request.json()) as typeof body
        } catch {
          return problem(400, 'A rollback is {to, preview} or {to, planSha256}')
        }
        state.requests.push({ path: `/api/findings/${key}/rollback`, token, body })
        if (!token?.startsWith('mock-session-token-'))
          return problem(403, 'A session token is required')
        // Only the thread findings change in the mocks, so only they can be rolled back here
        const finding = liveFinding(key)
        if (!finding) return problem(404, `No finding ${key} the mocks can change`)
        const previewing = body.preview === true
        if (typeof body.to !== 'string' || previewing === (body.planSha256 !== undefined)) {
          return problem(
            400,
            'Give preview: true to plan, or planSha256 to apply the plan previewed',
          )
        }
        const target = state.events.find((e) => e.id === body.to && e.finding === key)
        if (!target?.revertible) {
          return problem(400, 'to is not an event of this finding that changed state')
        }
        if (previewing) return HttpResponse.json(await planOf(target, finding))
        if (state.planChangesOnce.delete(key)) mergeMeanwhile(state, finding)
        const plan = await planOf(target, finding)
        if (plan.planSha256 !== body.planSha256) {
          return problem(409, 'The finding changed since the preview: here is the new plan', {
            code: 'ROLLBACK_PLAN_CHANGED',
            errors: ['A review merged since the preview and changed the severity'],
            plan,
          })
        }
        if (plan.edits.length === 0) {
          return problem(400, 'Nothing to revert: the finding is already as that event left it')
        }
        return HttpResponse.json(applyPlan(state, finding, target, plan), { status: 201 })
      }),
    ),
  ]

  return { state, handlers }
}

/** The history mocks of `yarn dev:mock` and the e2e build. */
export const activityHandlers: HttpHandler[] = createActivityHandlers().handlers
