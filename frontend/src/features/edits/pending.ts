import type { Finding, PendingEdit } from './api'

/** The number of pending edits across the findings, which an export would write. */
export function pendingCount(findings: readonly Finding[]): number {
  return findings.reduce((sum, f) => sum + f.pendingEdits.length, 0)
}

/** The findings that have at least one pending edit. */
export function findingsWithPending(findings: readonly Finding[]): Finding[] {
  return findings.filter((f) => f.pendingEdits.length > 0)
}

export function hasPending(finding: Finding, kind: PendingEdit['kind']): boolean {
  return finding.pendingEdits.some((e) => e.kind === kind)
}

// The contract types the payload as an empty object. Its fields depend on the kind and are checked here.
function field(payload: PendingEdit['payload'], name: string): string | undefined {
  const value = (payload as Record<string, unknown> | undefined)?.[name]
  return typeof value === 'string' ? value : undefined
}

/**
 * A short plain-text label for a pending edit. The payload comes from the app and is untrusted, so the label
 * is only ever rendered as a text node.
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
    // THR contract: kinds an agent's proposal or a rollback makes. THR-6 words them with the edit's origin
    case 'anchor':
      return 'Moved'
    case 'reopen':
      return 'Reopened'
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
