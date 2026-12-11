import type { components } from '../../../api/schema'

type Finding = components['schemas']['Finding']
type Severity = components['schemas']['Severity']

/** A finding's status and origin in words, kept apart from its id (first look at the app, 2026-12-10). */
export const STATUS: Record<Finding['status'], string> = {
  DRAFT: 'draft',
  OPEN: 'open',
  FIXED: 'fixed',
  NOT_RELEVANT: 'not relevant',
  VOIDED: 'voided',
  REGRESSED: 'regressed',
}

export const ORIGIN: Record<Finding['origin'], string> = {
  FILE: 'from the review file',
  SUBMISSION: 'submitted by the agent',
  HUMAN: 'added by hand',
}

export const SEVERITY_ORDER: readonly Severity[] = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']

/** The findings in display order: by severity, then as listed. `n` and `p` walk this order. */
export function inDisplayOrder(findings: readonly Finding[]): Finding[] {
  return SEVERITY_ORDER.flatMap((severity) => findings.filter((f) => f.severity === severity))
}
