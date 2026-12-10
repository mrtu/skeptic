import type { ReactNode } from 'react'
import type { components } from '../api/schema'
import { Icon, type IconName } from './Icon'
import { Tooltip } from './Tooltip'

type Schemas = components['schemas']
export type Freshness = Schemas['ReviewStatus']['freshness']
export type VerdictKind = Schemas['ReviewVerdict']['kind']
export type JobStatus = Schemas['JobStatus']
export type Severity = Schemas['Severity']

/** Colour carries meaning only (UX §1): each tone is one of the semantic token families. */
export type BadgeTone =
  'neutral' | 'accent' | 'success' | 'attention' | 'severe' | 'danger' | 'done'

/** A leading dot (freshness), a hollow ring (not reviewed), an animated ring (running) or an Octicon. */
export type BadgeGlyph = IconName | 'dot' | 'hollow' | 'ring'

export interface BadgeProps {
  tone?: BadgeTone
  glyph?: BadgeGlyph
  /** What the badge means, with its timestamp where there is one (UX §1.6). Makes the badge focusable. */
  tooltip?: string
  /** `subtle` fills with the tone's subtle colour, `plain` is text and glyph only. */
  appearance?: 'subtle' | 'plain'
  className?: string
  children: ReactNode
}

function Glyph({ glyph }: { glyph: BadgeGlyph }) {
  if (glyph === 'dot' || glyph === 'hollow' || glyph === 'ring') {
    return <span className={`sk-badge-${glyph}`} aria-hidden="true" />
  }
  return <Icon name={glyph} size={12} />
}

/** A small label with a glyph, in one tone. The variants below fix the tone and glyph per state (UX §1.4). */
export function Badge({
  tone = 'neutral',
  glyph,
  tooltip,
  appearance = 'subtle',
  className,
  children,
}: BadgeProps) {
  const badge = (
    <span
      className={['sk-badge', `sk-tone-${tone}`, `sk-badge-${appearance}`, className]
        .filter(Boolean)
        .join(' ')}
      tabIndex={tooltip ? 0 : undefined}
    >
      {glyph && <Glyph glyph={glyph} />}
      <span className="sk-badge-label">{children}</span>
    </span>
  )
  return tooltip ? <Tooltip content={tooltip}>{badge}</Tooltip> : badge
}

interface FreshnessLook {
  tone: BadgeTone
  glyph: BadgeGlyph
  label: string
  meaning: string
}

const FRESHNESS: Record<Freshness, FreshnessLook> = {
  none: {
    tone: 'neutral',
    glyph: 'hollow',
    label: 'Not reviewed',
    meaning: 'No review of this PR yet',
  },
  current: {
    tone: 'success',
    glyph: 'dot',
    label: 'Current',
    meaning: 'The review is of the current head',
  },
  stale: {
    tone: 'attention',
    glyph: 'dot',
    label: 'Stale',
    meaning: 'New commits changed the code since the review',
  },
  rebased: {
    tone: 'accent',
    glyph: 'dot',
    label: 'Rebased',
    meaning: 'Rebase only: the changes are the same as at the reviewed head',
  },
  unknown: {
    tone: 'neutral',
    glyph: 'dot',
    label: 'Unknown',
    meaning:
      'The head moved and the rebase check could not decide whether the changes are the same',
  },
}

export interface RunningProgress {
  turns?: number
  costUsd?: number
}

export function formatCost(usd: number): string {
  return `$${usd.toFixed(2)}`
}

export interface FreshnessBadgeProps {
  freshness: Freshness
  /** A review or carry forward is queued or running: an animated ring with its numbers, never a bare spinner. */
  running?: RunningProgress | boolean
  /** Commits since the reviewed head, for Stale. */
  newCommits?: number
  /** Overrides the default meaning, for example with the reviewed and current heads. */
  tooltip?: string
}

/** Review freshness (UX §1.4, §3.2): dot and label. */
export function FreshnessBadge({ freshness, running, newCommits, tooltip }: FreshnessBadgeProps) {
  if (running) {
    const progress = typeof running === 'object' ? running : {}
    const numbers = [
      progress.turns !== undefined ? `${progress.turns} turns` : undefined,
      progress.costUsd !== undefined ? formatCost(progress.costUsd) : undefined,
    ].filter(Boolean)
    return (
      <Badge tone="accent" glyph="ring" tooltip={tooltip ?? 'A review is running for this PR'}>
        Running
        {numbers.length > 0 && <span className="sk-badge-detail">{numbers.join(' · ')}</span>}
      </Badge>
    )
  }
  const look = FRESHNESS[freshness]
  return (
    <Badge tone={look.tone} glyph={look.glyph} tooltip={tooltip ?? look.meaning}>
      {look.label}
      {freshness === 'stale' && newCommits !== undefined && newCommits > 0 && (
        <span className="sk-badge-detail">
          {newCommits} new {newCommits === 1 ? 'commit' : 'commits'}
        </span>
      )}
    </Badge>
  )
}

const VERDICTS: Record<Exclude<VerdictKind, 'OTHER'>, FreshnessLook> = {
  APPROVE: { tone: 'success', glyph: 'check', label: 'Approve', meaning: 'The review approves' },
  REQUEST_CHANGES: {
    tone: 'danger',
    glyph: 'x',
    label: 'Changes requested',
    meaning: 'The review requests changes',
  },
  COMMENT: {
    tone: 'neutral',
    glyph: 'comment',
    label: 'Comment',
    meaning: 'The review comments without a decision',
  },
}

export interface VerdictBadgeProps {
  kind: VerdictKind
  /** The verdict as the review file wrote it. Untrusted: rendered as text. */
  text: string
  /** Shown after the label when the verdict belongs to an older head, as "at a1b2c3d" (UX §1.4). */
  at?: string
  tooltip?: string
}

/** The last review's verdict (P8): icon and label. Anything unrecognised shows its own text in grey. */
export function VerdictBadge({ kind, text, at, tooltip }: VerdictBadgeProps) {
  const look = kind === 'OTHER' ? undefined : VERDICTS[kind]
  const detail = at ? <span className="sk-badge-detail">at {at.slice(0, 7)}</span> : null
  return (
    <Badge
      tone={look?.tone ?? 'neutral'}
      glyph={look?.glyph ?? 'comment'}
      appearance="plain"
      tooltip={tooltip ?? `Verdict: ${text}`}
    >
      {/* The review file's own words may run long: cut to the badge, whole in the tooltip */}
      {look ? look.label : <span className="sk-badge-text">{text}</span>}
      {detail}
    </Badge>
  )
}

const JOB_STATUSES: Record<JobStatus, FreshnessLook> = {
  QUEUED: { tone: 'neutral', glyph: 'clock', label: 'Queued', meaning: 'Waiting to start' },
  RUNNING: { tone: 'accent', glyph: 'ring', label: 'Running', meaning: 'Running now' },
  SUCCEEDED: {
    tone: 'success',
    glyph: 'check-circle',
    label: 'Succeeded',
    meaning: 'Finished without problems',
  },
  NEEDS_ATTENTION: {
    tone: 'severe',
    glyph: 'alert',
    label: 'Needs attention',
    meaning: 'Finished, with something to look at',
  },
  FAILED: { tone: 'danger', glyph: 'x-circle', label: 'Failed', meaning: 'Stopped on an error' },
  ABORTED: {
    tone: 'neutral',
    glyph: 'circle-slash',
    label: 'Aborted',
    meaning: 'Stopped by the app before it finished',
  },
  CANCELLED: {
    tone: 'neutral',
    glyph: 'circle-slash',
    label: 'Cancelled',
    meaning: 'Cancelled by you',
  },
  INTERRUPTED: {
    tone: 'attention',
    glyph: 'skip',
    label: 'Interrupted',
    meaning: 'Stopped when the app shut down',
  },
  BUDGET_EXCEEDED: {
    tone: 'danger',
    glyph: 'stop',
    label: 'Budget exceeded',
    meaning: 'Stopped at its cost budget',
  },
}

export function jobStatusLabel(status: JobStatus): string {
  return JOB_STATUSES[status].label
}

/** A job's status: icon and label, coloured by outcome (UX §1.4). */
export function JobStatusBadge({ status, tooltip }: { status: JobStatus; tooltip?: string }) {
  const look = JOB_STATUSES[status]
  return (
    <Badge tone={look.tone} glyph={look.glyph} appearance="plain" tooltip={tooltip ?? look.meaning}>
      {look.label}
    </Badge>
  )
}

export const SEVERITIES: readonly Severity[] = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']

/** Blocker danger, Warning attention, Suggestion accent, Nit muted (UX §1.3). */
export const SEVERITY_TONES: Record<Severity, BadgeTone> = {
  BLOCKER: 'danger',
  WARNING: 'attention',
  SUGGESTION: 'accent',
  NIT: 'neutral',
}

const SEVERITY_NAMES: Record<Severity, [string, string]> = {
  BLOCKER: ['blocker', 'blockers'],
  WARNING: ['warning', 'warnings'],
  SUGGESTION: ['suggestion', 'suggestions'],
  NIT: ['nit', 'nits'],
}

export function severityLabel(severity: Severity): string {
  const name = SEVERITY_NAMES[severity][0]
  return name[0].toUpperCase() + name.slice(1)
}

/** A finding's severity. */
export function SeverityBadge({ severity }: { severity: Severity }) {
  return <Badge tone={SEVERITY_TONES[severity]}>{severityLabel(severity)}</Badge>
}

export type SeverityCounts = Partial<Record<Severity, number>>

/** "1 blocker, 3 warnings", or "No open findings". */
export function describeCounts(counts: SeverityCounts, noun = 'open'): string {
  const parts = SEVERITIES.filter((s) => (counts[s] ?? 0) > 0).map((s) => {
    const n = counts[s] ?? 0
    return `${n} ${SEVERITY_NAMES[s][n === 1 ? 0 : 1]}`
  })
  return parts.length === 0 ? `No ${noun} findings` : parts.join(', ')
}

export interface CountChipsProps {
  counts: SeverityCounts
  /** A single total chip where space is short. */
  total?: boolean
  /** Overrides the default "1 blocker, 3 warnings" tooltip. */
  tooltip?: string
}

/** Open findings per severity as `B1 W3 S2` chips in severity colours, zero counts hidden (UX §1.4). */
export function CountChips({ counts, total = false, tooltip }: CountChipsProps) {
  const description = tooltip ?? describeCounts(counts)
  const shown = SEVERITIES.filter((s) => (counts[s] ?? 0) > 0)
  const sum = shown.reduce((acc, s) => acc + (counts[s] ?? 0), 0)
  const chips =
    shown.length === 0 ? (
      <span className="sk-count-none">-</span>
    ) : total ? (
      <span className={`sk-count-chip sk-tone-${SEVERITY_TONES[shown[0]]}`}>{sum}</span>
    ) : (
      shown.map((s) => (
        <span key={s} className={`sk-count-chip sk-tone-${SEVERITY_TONES[s]}`}>
          {s[0]}
          {counts[s]}
        </span>
      ))
    )
  return (
    <Tooltip content={description}>
      <span className="sk-count-chips" role="img" aria-label={description} tabIndex={0}>
        {chips}
      </span>
    </Tooltip>
  )
}
