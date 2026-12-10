import type { components } from '../../api/schema'

type Finding = components['schemas']['Finding']
type Severity = components['schemas']['Severity']

export const SEVERITIES: readonly Severity[] = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']

/** Findings still to act on: open, or fixed once and back. Drafts, fixed, voided and not relevant ones are not. */
const OPEN: ReadonlySet<Finding['status']> = new Set(['OPEN', 'REGRESSED'])

/** Open findings per severity, as `PrSummary.findingCounts` says them. */
export function openCounts(findings: readonly Finding[]): Partial<Record<Severity, number>> {
  const counts: Partial<Record<Severity, number>> = {}
  for (const f of findings) {
    if (OPEN.has(f.status)) counts[f.severity] = (counts[f.severity] ?? 0) + 1
  }
  return counts
}

const NAMES: Record<Severity, [string, string]> = {
  BLOCKER: ['blocker', 'blockers'],
  WARNING: ['warning', 'warnings'],
  SUGGESTION: ['suggestion', 'suggestions'],
  NIT: ['nit', 'nits'],
}

/** "7 open findings: 1 blocker, 3 warnings", or "No open findings". */
export function countsTitle(counts: Partial<Record<string, number>>): string {
  const parts = SEVERITIES.flatMap((s) => {
    const n = counts[s] ?? 0
    return n > 0 ? [`${n} ${NAMES[s][n === 1 ? 0 : 1]}`] : []
  })
  const total = SEVERITIES.reduce((sum, s) => sum + (counts[s] ?? 0), 0)
  if (total === 0) return 'No open findings'
  return `${total} open ${total === 1 ? 'finding' : 'findings'}: ${parts.join(', ')}`
}
