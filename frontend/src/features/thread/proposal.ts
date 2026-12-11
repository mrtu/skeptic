import { severityLabel, type Severity } from '../../ui'
import { checkText, type CheckItem } from '../draft/check'
import { FIELD_LABELS, FIELD_NAMES, fieldsOf, type FieldName } from '../edits/fields'
import type { ClosedEdit, Finding, PendingEdit } from './api'

/**
 * An agent's proposal (THR §3): a pending edit with origin AGENT_PROPOSAL. Its payload is the agent's text, untrusted:
 * everything here is read as plain strings, and rendered as text nodes or through `SafeMarkdown`.
 */

export type EditKind = PendingEdit['kind']

export const KIND_LABELS: Record<EditKind, string> = {
  severity: 'severity',
  text: 'text',
  anchor: 'move',
  void: 'void',
  reopen: 'reopen',
  add: 'add',
  accept: 'accept',
}

export interface EvidenceAnchor {
  commit: string
  path: string
  side: 'BASE' | 'HEAD'
  lines: { start: number; end: number }
}

function record(payload: PendingEdit['payload']): Record<string, unknown> {
  return payload !== null && typeof payload === 'object' ? (payload as Record<string, unknown>) : {}
}

function str(payload: PendingEdit['payload'], name: string): string | undefined {
  const value = record(payload)[name]
  return typeof value === 'string' ? value : undefined
}

function isSeverity(value: unknown): value is Severity {
  return value === 'BLOCKER' || value === 'WARNING' || value === 'SUGGESTION' || value === 'NIT'
}

function isAnchor(value: unknown): value is EvidenceAnchor {
  if (value === null || typeof value !== 'object') return false
  const a = value as Record<string, unknown>
  const lines = a.lines as Record<string, unknown> | undefined
  return (
    typeof a.path === 'string' &&
    typeof a.commit === 'string' &&
    (a.side === 'BASE' || a.side === 'HEAD') &&
    typeof lines?.start === 'number' &&
    typeof lines?.end === 'number'
  )
}

export function severityChange(edit: Pick<PendingEdit, 'payload'>): {
  from?: Severity
  to?: Severity
} {
  const p = record(edit.payload)
  return {
    ...(isSeverity(p.from) ? { from: p.from } : {}),
    ...(isSeverity(p.severity) ? { to: p.severity } : {}),
  }
}

/** The RELATED anchors a text proposal adds (the agent's evidence). Malformed ones are left out. */
export function evidenceOf(edit: Pick<PendingEdit, 'payload'>): EvidenceAnchor[] {
  const anchors = record(edit.payload).anchors
  return Array.isArray(anchors) ? anchors.filter(isAnchor) : []
}

/** The new primary anchor of a move. */
export function movedTo(edit: Pick<PendingEdit, 'payload'>): EvidenceAnchor | undefined {
  const anchor = record(edit.payload).anchor
  return isAnchor(anchor) ? anchor : undefined
}

export interface FieldChange {
  name: FieldName
  label: string
  before: string
  after: string
}

/** The skill's fields a text or move proposal changes, each with the finding's current value. */
export function fieldChanges(edit: Pick<PendingEdit, 'payload'>, finding: Finding): FieldChange[] {
  const before = fieldsOf(finding.title, finding.body)
  return FIELD_NAMES.flatMap((name) => {
    const after = str(edit.payload, name)
    return after === undefined
      ? []
      : [{ name, label: FIELD_LABELS[name], before: before[name], after }]
  })
}

/** "severity Warning → Nit", "text: What", "void": the one line a card is titled with. */
export function summary(edit: Pick<PendingEdit, 'kind' | 'payload'>): string {
  switch (edit.kind) {
    case 'severity': {
      const { from, to } = severityChange(edit)
      return `severity ${from ? severityLabel(from) : '?'} → ${to ? severityLabel(to) : '?'}`
    }
    case 'text': {
      const names = FIELD_NAMES.filter((n) => str(edit.payload, n) !== undefined).map(
        (n) => FIELD_LABELS[n],
      )
      const evidence = evidenceOf(edit).length
      const parts = [
        ...(names.length > 0 ? [names.join(', ')] : []),
        ...(evidence > 0 ? [`${evidence} evidence ${evidence === 1 ? 'anchor' : 'anchors'}`] : []),
      ]
      return `text: ${parts.join(' and ') || 'no change'}`
    }
    case 'anchor':
      return 'move to another anchor'
    case 'void':
      return 'void the finding'
    case 'reopen':
      return 'reopen the finding'
    default:
      return KIND_LABELS[edit.kind]
  }
}

export interface CheckedField {
  name: string
  text: string
  items: CheckItem[]
}

/**
 * The pre-post check's flags (UX-10) over the text the proposal would write into the review file: raw HTML and
 * comments, mentions, links with their targets, images and invisible characters, per field.
 */
export function checkProposal(edit: Pick<PendingEdit, 'payload'>): CheckedField[] {
  const names: [string, string][] = [
    ...FIELD_NAMES.map((n): [string, string] => [n, FIELD_LABELS[n]]),
    ['reason', 'Reason'],
  ]
  return names.flatMap(([key, label]) => {
    const text = str(edit.payload, key)
    if (text === undefined) return []
    const items = checkText(text)
    return items.length > 0 ? [{ name: label, text, items }] : []
  })
}

/** The void or reopen reason a proposal gives. */
export function reasonOf(edit: Pick<PendingEdit, 'payload'>): string | undefined {
  return str(edit.payload, 'reason')
}

export type Decision =
  | { state: 'proposed'; edit: PendingEdit }
  | { state: 'accepted'; edit: PendingEdit }
  | { state: 'closed'; edit: ClosedEdit }
  | { state: 'unknown' }

/** Where a proposal the agent made stands now: waiting, accepted (pending export), or closed. */
export function decisionOf(
  id: string,
  proposals: readonly PendingEdit[],
  finding: Finding,
): Decision {
  const waiting = proposals.find((p) => p.id === id)
  if (waiting) return { state: 'proposed', edit: waiting }
  const pending = finding.pendingEdits.find((e) => e.id === id)
  if (pending) return { state: 'accepted', edit: pending }
  const closed = finding.closedEdits?.find((e) => e.id === id)
  if (closed) return { state: 'closed', edit: closed }
  return { state: 'unknown' }
}

/** The closed state of an agent's proposal in words. */
export function closedLabel(edit: ClosedEdit): string {
  switch (edit.state) {
    case 'REJECTED':
      return 'Rejected'
    case 'EXPORTED':
      return 'Accepted and exported'
    case 'UNDONE':
      return 'Accepted, then undone'
    case 'REPLACED':
      return edit.lapsed ? 'Lapsed: the finding closed' : 'Accepted, then replaced'
  }
}

/** The user's pending edit of the same kind that accepting would replace (or, for text, be applied over). */
export function replacedBy(proposal: PendingEdit, finding: Finding): PendingEdit | undefined {
  return finding.pendingEdits.find((e) => e.kind === proposal.kind && e.state !== 'PROPOSED')
}
