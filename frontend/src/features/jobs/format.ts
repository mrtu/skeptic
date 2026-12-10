import type { components } from '../../api/schema'
import type { IconName } from '../../ui'

type JobType = components['schemas']['JobType']

/** "850 ms", "2.0 s", "14m 05s", "1h 02m". */
export function formatDuration(ms: number): string {
  if (!Number.isFinite(ms) || ms < 0) return '-'
  if (ms < 1000) return `${Math.round(ms)} ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`
  const minutes = Math.floor(ms / 60_000)
  if (ms < 3_600_000) {
    return `${minutes}m ${String(Math.floor((ms % 60_000) / 1000)).padStart(2, '0')}s`
  }
  return `${Math.floor(ms / 3_600_000)}h ${String(minutes % 60).padStart(2, '0')}m`
}

/** The time between two instants, or until `now` while the second is absent. */
export function elapsedMs(start: string | undefined, end: string | undefined, now: number): number {
  if (!start) return Number.NaN
  const from = Date.parse(start)
  const to = end ? Date.parse(end) : now
  return to - from
}

/** "950", "12.3k", "1.25M": tokens in tight cells. */
export function formatTokens(n: number): string {
  if (n < 1000) return String(n)
  if (n < 1_000_000) return `${(n / 1000).toFixed(n < 10_000 ? 1 : 0)}k`
  return `${(n / 1_000_000).toFixed(2)}M`
}

/** "1,234,567": the exact count, for tooltips. */
export function formatCount(n: number): string {
  return n.toLocaleString('en-GB')
}

const TYPES: Record<JobType, { label: string; icon: IconName; meaning: string }> = {
  REVIEW: { label: 'Review', icon: 'eye', meaning: 'An AI review of the PR with /code-review' },
  CARRY_FORWARD: {
    label: 'Carry forward',
    icon: 'arrow-right',
    meaning: 'Moves the review to a rebase-only head, with no AI',
  },
  SYNC: { label: 'Sync', icon: 'sync', meaning: 'Fetches the PR and records its head' },
  ANALYSE: { label: 'Analyse', icon: 'cpu', meaning: 'Builds the PR’s plan and review units' },
  EXPORT: {
    label: 'Export',
    icon: 'file',
    meaning: 'Writes your pending edits into the review file',
  },
  VERIFY: { label: 'Verify', icon: 'shield', meaning: 'Checks the review file against the code' },
  ASK: { label: 'Ask', icon: 'comment-discussion', meaning: 'A question to the agent' },
  OVERLAY_APPLY: { label: 'Overlay', icon: 'workflow', meaning: 'Applies overlay proposals' },
  INDEX: { label: 'Index', icon: 'search', meaning: 'Indexes a commit for code navigation' },
}

export const JOB_TYPES = Object.keys(TYPES) as JobType[]

export function jobTypeLabel(type: JobType): string {
  return TYPES[type]?.label ?? type
}

export function jobTypeIcon(type: JobType): IconName {
  return TYPES[type]?.icon ?? 'gear'
}

export function jobTypeMeaning(type: JobType): string {
  return TYPES[type]?.meaning ?? type
}

/** "opus · high", "opus", or undefined for a job that ran no model. */
export function modelAndEffort(model?: string, effort?: string): string | undefined {
  const parts = [model, effort].filter((p): p is string => !!p)
  return parts.length > 0 ? parts.join(' · ') : undefined
}
