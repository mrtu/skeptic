import type { components } from '../../api/schema'
import type { IconName } from '../../ui'

type JobType = components['schemas']['JobType']
type Job = components['schemas']['Job']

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

/** "less than a minute", "47 min", "1h 02m": how long the Mac slept. */
export function formatSlept(ms: number): string {
  const minutes = Math.round(ms / 60_000)
  if (ms < 60_000) return 'less than a minute'
  if (minutes < 60) return `${minutes} min`
  return formatDuration(ms)
}

/** "paused while the Mac slept for 47 min" when the Mac slept during the job (JOB-2), else undefined. */
export function sleptNote(sleptMs: number | undefined): string | undefined {
  return sleptMs !== undefined && sleptMs > 0
    ? `paused while the Mac slept for ${formatSlept(sleptMs)}`
    : undefined
}

/** A job's duration: its run time when the app sent one (JOB-2), else its wall time as before. */
export interface JobTime {
  /** What the screen shows: `runMs`, else the wall time. NaN when the job has not started. */
  ms: number
  /** From the last attempt's start to its end, or to now. NaN when it has not started. */
  wallMs: number
  sleptMs: number
  /** True when `ms` is the app's run time, false for a job from before JOB-2. */
  run: boolean
}

/**
 * The run time of a job, with `sinceMs` added to an unfinished job's `runMs`: the time since the page received it,
 * so a live counter keeps ticking between fetches. A job from before JOB-2 has its wall time.
 */
export function jobTime(
  job: Pick<Job, 'startedAt' | 'finishedAt' | 'runMs' | 'sleptMs'>,
  now: number,
  sinceMs = 0,
): JobTime {
  const wallMs = elapsedMs(job.startedAt, job.finishedAt, now)
  const sleptMs = job.sleptMs ?? 0
  if (job.runMs === undefined) return { ms: wallMs, wallMs, sleptMs, run: false }
  const extra = job.finishedAt === undefined ? Math.max(0, sinceMs) : 0
  return { ms: job.runMs + extra, wallMs, sleptMs, run: true }
}

/** What a job's duration means: run time with the wall time beside it, or the wall time of a job from before JOB-2. */
export function durationTooltip(time: JobTime, finished: boolean): string {
  if (!time.run) return finished ? 'From start to end' : 'So far: the job is still running'
  const parts = [
    finished
      ? 'Run time: how long the job ran, the Mac awake'
      : 'Run time so far: how long the job has run, the Mac awake',
  ]
  if (!Number.isNaN(time.wallMs)) {
    parts.push(
      `Wall time ${formatDuration(time.wallMs)}, ${finished ? 'from start to end' : 'since it started'}`,
    )
  }
  const slept = sleptNote(time.sleptMs)
  if (slept) parts.push(`P${slept.slice(1)}`)
  return parts.join('. ')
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
  EXPLAIN: {
    label: 'Explain',
    icon: 'workflow',
    meaning: 'The agent explains the PR’s impacted flows, stage by stage',
  },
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
