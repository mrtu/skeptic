import { revealInvisible } from '../review/markdown/text'
import type { Finding, PendingEdit } from './api'

/**
 * A finding's edits an export would write: its pending edits, never an agent's proposal still waiting (THR §3.1).
 * The app serves proposals apart, in `Finding.proposals`, and an edit `PROPOSED` is left out here too.
 */
export function pendingOf(finding: Finding): PendingEdit[] {
  return finding.pendingEdits.filter((e) => e.state !== 'PROPOSED')
}

/** The number of pending edits across the findings, which an export would write. */
export function pendingCount(findings: readonly Finding[]): number {
  return findings.reduce((sum, f) => sum + pendingOf(f).length, 0)
}

/** The findings that have at least one pending edit. */
export function findingsWithPending(findings: readonly Finding[]): Finding[] {
  return findings.filter((f) => pendingOf(f).length > 0)
}

export function hasPending(finding: Finding, kind: PendingEdit['kind']): boolean {
  return pendingOf(finding).some((e) => e.kind === kind)
}

export type EditOrigin = NonNullable<PendingEdit['origin']>

/** Who started an edit (THR §3.1): absent means the user. */
export function originOf(edit: Pick<PendingEdit, 'origin'>): EditOrigin {
  return edit.origin ?? 'USER'
}

export const ORIGIN_LABELS: Record<EditOrigin, string> = {
  USER: 'yours',
  AGENT_PROPOSAL: 'accepted from the agent',
  ROLLBACK: 'rollback',
}

/** How many of the pending edits each origin started, for the pending bar. */
export function originCounts(findings: readonly Finding[]): Record<EditOrigin, number> {
  const counts: Record<EditOrigin, number> = { USER: 0, AGENT_PROPOSAL: 0, ROLLBACK: 0 }
  for (const f of findings) for (const e of pendingOf(f)) counts[originOf(e)]++
  return counts
}

// The contract types the payload as an empty object. Its fields depend on the kind and are checked here. Its text is
// untrusted: every invisible character is shown as a marker, so a reason with U+202E cannot reorder its line (T6-8)
function field(payload: PendingEdit['payload'], name: string): string | undefined {
  const value = (payload as Record<string, unknown> | undefined)?.[name]
  return typeof value === 'string' ? revealInvisible(value) : undefined
}

/**
 * A short plain-text label for a pending edit. The payload comes from the app and is untrusted, so its text has
 * every invisible character shown as a marker, and the label is only ever rendered as a text node.
 */
export function describePendingEdit(edit: Pick<PendingEdit, 'kind' | 'payload'>): string {
  switch (edit.kind) {
    case 'add':
      return 'Added by you'
    case 'accept':
      return 'Accepted'
    case 'void': {
      const reason = field(edit.payload, 'reason')
      return reason ? `Voided - ${reason}` : 'Voided'
    }
    case 'severity': {
      const severity = field(edit.payload, 'severity')
      return severity ? `Severity to ${severity}` : 'Severity changed'
    }
    case 'text':
      return 'Title or text edited'
    // Kinds an agent's proposal or a rollback makes: the origin is said beside them (THR §3.1)
    case 'anchor': {
      const where = field(edit.payload, 'where')
      return where ? `Moved - ${where}` : 'Moved to another anchor'
    }
    case 'reopen': {
      const reason = field(edit.payload, 'reason')
      return reason ? `Reopened - ${reason}` : 'Reopened'
    }
  }
}

/** Whether the finding can still be voided: not already voided, and no void pending. */
export function canVoid(finding: Finding): boolean {
  return finding.status !== 'VOIDED' && !hasPending(finding, 'void')
}

/** Whether the finding can be accepted: a draft with no accept pending. */
export function canAccept(finding: Finding): boolean {
  return finding.status === 'DRAFT' && !hasPending(finding, 'accept')
}
