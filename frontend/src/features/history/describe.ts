import { severityLabel } from '../../ui'
import { anchorRef, linesText, refLabel, type CodeRef } from '../refs'
import { STATUS } from '../review/components'
import type {
  Actor,
  ActorKind,
  EventEdit,
  EventOperation,
  FindingEvent,
  FindingSnapshot,
  RollbackStep,
} from './api'

/**
 * A finding's history in words (THR §4). Every string an event carries (its reason, the snapshots' text, the log
 * entry) is untrusted: what is built here is plain strings, and callers render them as text nodes.
 */

export const OPERATION_LABELS: Record<EventOperation, string> = {
  CREATED: 'Created',
  MERGED: 'Changed by a review',
  REANCHORED: 'Anchor moved',
  CARRIED_FORWARD: 'Carried forward',
  EDIT_MADE: 'Edit made',
  EDIT_UNDONE: 'Edit undone',
  EDIT_REPLACED: 'Edit replaced',
  EXPORTED: 'Exported to the review file',
  LAPSED: 'Edit lapsed',
  ID_ASSIGNED: 'Id assigned',
  DRAFT_DISCARDED: 'Draft discarded',
  MESSAGE_POSTED: 'Message posted',
  PROPOSAL_MADE: 'Proposal made',
  PROPOSAL_ACCEPTED: 'Proposal accepted',
  PROPOSAL_REJECTED: 'Proposal rejected',
  PROPOSAL_LAPSED: 'Proposal lapsed',
  ROLLBACK_REQUESTED: 'Rollback requested',
  FILE_RESTORED: 'Review file restored',
  CHANGED: 'Changed outside any recorded operation',
}

/** The actor kinds in words, for the filters and the marks' names. */
export const ACTOR_LABELS: Record<ActorKind, string> = {
  USER: 'You',
  ASK_JOB: 'Agent replies',
  REVIEW_JOB: 'Reviews',
  EXPORT_JOB: 'Exports',
  CARRY_JOB: 'Carry forwards',
  SYSTEM: 'Skeptic',
  UNATTRIBUTED: 'Unattributed',
}

/** Who acted, by kind of mark (UX §1.5): the agent's jobs, the user, Skeptic itself, or nobody recorded. */
export type ActorMarkKind = 'agent' | 'user' | 'system' | 'unattributed'

export function markOf(kind: ActorKind): ActorMarkKind {
  switch (kind) {
    case 'ASK_JOB':
    case 'REVIEW_JOB':
      return 'agent'
    case 'USER':
      return 'user'
    case 'EXPORT_JOB':
    case 'CARRY_JOB':
    case 'SYSTEM':
      return 'system'
    case 'UNATTRIBUTED':
      return 'unattributed'
  }
}

const JOB_WORDS: Partial<Record<ActorKind, string>> = {
  ASK_JOB: 'reply',
  REVIEW_JOB: 'review',
  EXPORT_JOB: 'export',
  CARRY_JOB: 'carry forward',
}

/** Whether the actor is one of Skeptic's jobs, whose id is a job id. */
export function isJobActor(kind: ActorKind): boolean {
  return kind in JOB_WORDS
}

/** The job an event came from: its own reference, else the job that acted. */
export function jobOf(event: Pick<FindingEvent, 'actor' | 'refs'>): string | undefined {
  if (event.refs.job) return event.refs.job
  return isJobActor(event.actor.kind) ? event.actor.id : undefined
}

/** A short form of a job id, as the timeline names it: the first eight characters. */
export function shortId(id: string): string {
  return id.length > 8 ? `${id.slice(0, 8)}…` : id
}

/** "you", "review 01JE0REV…", "Skeptic", "unattributed change": who acted, in a few words. */
export function actorLabel(actor: Actor): string {
  switch (actor.kind) {
    // One user: the app names them `user`, so the id is no name to show (wave THR review, T7-3)
    case 'USER':
      return 'you'
    case 'SYSTEM':
      return 'Skeptic'
    case 'UNATTRIBUTED':
      return 'unattributed change'
    default: {
      const word = JOB_WORDS[actor.kind] ?? 'job'
      return actor.id ? `${word} ${shortId(actor.id)}` : word
    }
  }
}

/** What the actor's mark says in its tooltip and accessible name. */
export function actorTitle(actor: Actor): string {
  switch (actor.kind) {
    case 'USER':
      return 'Done by you'
    case 'ASK_JOB':
      return `The agent, in a reply${actor.id ? ` (job ${actor.id})` : ''}`
    case 'REVIEW_JOB':
      return `The agent, in a review${actor.id ? ` (job ${actor.id})` : ''}`
    case 'EXPORT_JOB':
      return `Skeptic, exporting edits${actor.id ? ` (job ${actor.id})` : ''}`
    case 'CARRY_JOB':
      return `Skeptic, carrying the review forward${actor.id ? ` (job ${actor.id})` : ''}`
    case 'SYSTEM':
      return 'Skeptic itself'
    case 'UNATTRIBUTED':
      return 'Changed outside any recorded operation: nobody is recorded as having made it'
  }
}

export interface FieldDelta {
  /** The field's key, for tests and styling. */
  field: string
  label: string
  before?: string
  after?: string
  /** The code a value names (an anchor): the value is then a code reference, opened as every other (REF-2). */
  beforeRef?: CodeRef
  afterRef?: CodeRef
  /** Text compared word by word, or a value shown before → after. */
  text: boolean
}

const TEXT_FIELDS = [
  ['title', 'Title'],
  ['where', 'Where'],
  ['what', 'What'],
  ['failure', 'Failure'],
  ['rule', 'Rule'],
] as const

type SnapshotAnchor = Pick<
  NonNullable<FindingSnapshot['anchor']>,
  'commit' | 'path' | 'side' | 'lines'
> & {
  state?: NonNullable<FindingSnapshot['anchor']>['state']
}

/**
 * `path:12-14 at a1b2c3d (moved)`: an anchor in one line, its place from the one ref label, with the code reference
 * it names (undefined when its fields make none).
 */
export function anchorValue(anchor: SnapshotAnchor): { text: string; ref?: CodeRef } {
  const ref = anchorRef(anchor)
  const state =
    anchor.state && anchor.state !== 'UNCHANGED' ? ` (${anchor.state.toLowerCase()})` : ''
  const place = ref ? refLabel(ref, { full: true }) : `${anchor.path}:${linesText(anchor.lines)}`
  return { text: `${place} at ${anchor.commit.slice(0, 7)}${state}`, ...(ref ? { ref } : {}) }
}

/** An anchor field's change, its values code references. */
export function anchorDelta(
  before: SnapshotAnchor | undefined,
  after: SnapshotAnchor | undefined,
): FieldDelta {
  const b = before && anchorValue(before)
  const a = after && anchorValue(after)
  return {
    field: 'anchor',
    label: 'Anchor',
    ...(b ? { before: b.text, ...(b.ref ? { beforeRef: b.ref } : {}) } : {}),
    ...(a ? { after: a.text, ...(a.ref ? { afterRef: a.ref } : {}) } : {}),
    text: false,
  }
}

function statusText(status: FindingSnapshot['status']): string {
  const words = STATUS[status] ?? status
  return words.charAt(0).toUpperCase() + words.slice(1)
}

/**
 * The fields an event changed, before against after. A side the event does not have (a creation, a backfilled
 * event, a discarded draft) leaves `before` or `after` out, and then every field the other side has is listed.
 */
export function snapshotDiff(
  before: FindingSnapshot | undefined,
  after: FindingSnapshot | undefined,
): FieldDelta[] {
  if (!before && !after) return []
  const out: FieldDelta[] = []
  const push = (
    field: string,
    label: string,
    b: string | undefined,
    a: string | undefined,
    text: boolean,
  ) => {
    if (before && after && b === a) return
    if (b === undefined && a === undefined) return
    out.push({
      field,
      label,
      ...(b !== undefined ? { before: b } : {}),
      ...(a !== undefined ? { after: a } : {}),
      text,
    })
  }
  push(
    'status',
    'Status',
    before && statusText(before.status),
    after && statusText(after.status),
    false,
  )
  push(
    'severity',
    'Severity',
    before && severityLabel(before.severity),
    after && severityLabel(after.severity),
    false,
  )
  push('fileId', 'Id', before?.fileId, after?.fileId, false)
  for (const [field, label] of TEXT_FIELDS)
    push(field, label, before?.[field], after?.[field], true)
  if (before?.anchor || after?.anchor) {
    const b = before?.anchor && anchorValue(before.anchor).text
    const a = after?.anchor && anchorValue(after.anchor).text
    if (!(before && after && b === a)) out.push(anchorDelta(before?.anchor, after?.anchor))
  }
  return out
}

function payloadOf(edit: Pick<EventEdit, 'payload'>): Record<string, unknown> {
  return (edit.payload ?? {}) as Record<string, unknown>
}

function isSeverity(value: unknown): value is FindingSnapshot['severity'] {
  return value === 'BLOCKER' || value === 'WARNING' || value === 'SUGGESTION' || value === 'NIT'
}

/**
 * What an edit does, as field changes against the finding as the event found it (wave THR review, T7-2): a pending
 * edit changes no stored field, so an edit event's snapshots are equal, and only its edit says "severity Warning →
 * Nit". Payload text is untrusted: plain strings, rendered as text nodes.
 */
export function editDeltas(
  edit: Pick<EventEdit, 'kind' | 'payload'>,
  before?: FindingSnapshot,
): FieldDelta[] {
  const payload = payloadOf(edit)
  const out: FieldDelta[] = []
  const text = (field: (typeof TEXT_FIELDS)[number][0], label: string) => {
    const after = payload[field]
    if (typeof after !== 'string' || after === before?.[field]) return
    out.push({
      field,
      label,
      ...(before?.[field] !== undefined ? { before: before[field] } : {}),
      after,
      text: true,
    })
  }
  const status = (after: FindingSnapshot['status']) => {
    out.push({
      field: 'status',
      label: 'Status',
      ...(before ? { before: statusText(before.status) } : {}),
      after: statusText(after),
      text: false,
    })
  }
  switch (edit.kind) {
    case 'severity': {
      const from = isSeverity(payload.from) ? payload.from : before?.severity
      if (isSeverity(payload.severity)) {
        out.push({
          field: 'severity',
          label: 'Severity',
          ...(from ? { before: severityLabel(from) } : {}),
          after: severityLabel(payload.severity),
          text: false,
        })
      }
      break
    }
    case 'void':
      status('VOIDED')
      break
    case 'reopen':
      status('OPEN')
      break
    case 'accept':
      status('OPEN')
      for (const [field, label] of TEXT_FIELDS) text(field, label)
      break
    case 'add':
      if (isSeverity(payload.severity)) {
        out.push({
          field: 'severity',
          label: 'Severity',
          after: severityLabel(payload.severity),
          text: false,
        })
      }
      for (const [field, label] of TEXT_FIELDS) text(field, label)
      break
    case 'text':
    case 'anchor': {
      for (const [field, label] of TEXT_FIELDS) text(field, label)
      const anchor = payload.anchor as SnapshotAnchor | undefined
      if (anchor && typeof anchor.path === 'string' && typeof anchor.lines?.start === 'number') {
        out.push(anchorDelta(before?.anchor, anchor))
      }
      break
    }
  }
  return out
}

/** What the event did with its edit, before the edit in words: "Undone: ", "Rejected: "... */
export const EDIT_VERBS: Partial<Record<EventOperation, string>> = {
  EDIT_UNDONE: 'Undone',
  LAPSED: 'Lapsed',
  PROPOSAL_MADE: 'Proposed',
  PROPOSAL_REJECTED: 'Rejected',
  PROPOSAL_LAPSED: 'Lapsed',
  EXPORTED: 'Exported',
}

/** Whether an event's snapshots say its text was cut to fit. */
export function truncated(event: Pick<FindingEvent, 'before' | 'after'>): boolean {
  return Boolean(event.before?.truncated || event.after?.truncated)
}

export interface EventGroup {
  /** The job the events came from, or undefined for events with none (the user's, Skeptic's). */
  job?: string
  actor: Actor
  events: FindingEvent[]
}

/**
 * Events grouped by job (THR §4.3): neighbours from one job and one actor share a group, in the order given (newest
 * first). An event with no job is a group of its own, so the time line keeps its order, and the user's message that
 * started a reply stays apart from the reply, each with its own actor.
 */
export function groupByJob(events: readonly FindingEvent[]): EventGroup[] {
  const groups: EventGroup[] = []
  for (const event of events) {
    const job = jobOf(event)
    const last = groups[groups.length - 1]
    const sameActor = last?.actor.kind === event.actor.kind && last?.actor.id === event.actor.id
    if (job !== undefined && last?.job === job && sameActor) last.events.push(event)
    else groups.push({ ...(job !== undefined ? { job } : {}), actor: event.actor, events: [event] })
  }
  return groups
}

/** The ROLLBACK_REQUESTED events among these, by the event each reverted to. */
export function rollbacksByTarget(events: readonly FindingEvent[]): Map<string, FindingEvent[]> {
  const out = new Map<string, FindingEvent[]>()
  for (const e of events) {
    const target = e.operation === 'ROLLBACK_REQUESTED' ? e.refs.rollbackOf : undefined
    if (target) out.set(target, [...(out.get(target) ?? []), e])
  }
  return out
}

function payloadString(step: Pick<RollbackStep, 'payload'>, name: string): string | undefined {
  const value = (step.payload as Record<string, unknown> | undefined)?.[name]
  return typeof value === 'string' ? value : undefined
}

/** A rollback step's payload string field, untrusted. */
export function stepField(step: Pick<RollbackStep, 'payload'>, name: string): string | undefined {
  return payloadString(step, name)
}

/** "a reopen under the same id", "a reopen with a new id": how a REOPEN step will be exported (THR §3.3). */
export function reopenText(step: Pick<RollbackStep, 'payload'>): string {
  const as = payloadString(step, 'reopenAs')
  return as === 'NEW_ID'
    ? 'Reopened as a new finding: the linter does not take a closed id back'
    : as === 'SAME_ID'
      ? 'Reopened under the same id'
      : 'Reopened'
}
