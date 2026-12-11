import { Link } from '@tanstack/react-router'
import type { ReactNode } from 'react'
import type { components } from '../../api/schema'
import { Badge, Button, formatCost, Icon, jobStatusLabel, Sha, type IconName } from '../../ui'
import { formatDuration, pausedNote, pausedReason, sleptNote } from '../jobs'
import { revealBidi } from '../review/markdown'
import type { JobDetail, SinceResult } from './api'
import { BAR_TONES, commitsCut, newCommits, primaryOf, type Action, type Situation } from './state'

type PrDetail = components['schemas']['PrDetail']

/** The followed job's numbers so far, from its trace (UX §1.4: never a spinner without numbers). */
export interface RunProgress {
  turns: number
  costUsd?: number
  estimated: boolean
  /** A carry forward runs no agent: it has stages, not turns. */
  carry: boolean
  /** The job's run time so far, the Mac awake, and how long the Mac slept during it (JOB-2). Absent before JOB-2. */
  runMs?: number
  sleptMs?: number
}

export interface FreshnessBarProps {
  pr: PrDetail
  situation: Situation
  since?: SinceResult
  /** The stopped review, for its status and error. */
  stopped?: JobDetail | null
  progress?: RunProgress
  /** True while the page still shows the previous run's findings, dimmed. */
  previousShown: boolean
  busy: boolean
  error?: string
  onAction: (action: Action | 'changes') => void
}

const ICONS: Record<Situation['kind'], IconName> = {
  running: 'hourglass',
  stopped: 'stop',
  lint: 'alert',
  none: 'circle',
  current: 'check',
  stale: 'commit',
  rebased: 'branch',
  unknown: 'question',
}

/**
 * The freshness bar under the PR header (UX §1.4, §3.2, R1, R2): one line that says whether the review is current,
 * what changed, and the one action that comes next, with "What changed" beside it. Hidden for a current review.
 * Branch names and job errors are untrusted text.
 */
export function FreshnessBar(props: FreshnessBarProps) {
  const { situation, busy, error, onAction } = props
  const tone = BAR_TONES[situation.kind]
  if (!tone) return null
  const primary = primaryOf(situation)
  const { headline, detail } = words(props)
  const changes =
    situation.kind === 'stale' ||
    situation.kind === 'rebased' ||
    situation.kind === 'unknown' ||
    situation.kind === 'lint'
  return (
    <section
      className={`rr-bar sk-tone-${tone}`}
      aria-label="Review freshness"
      data-situation={situation.kind}
    >
      <Icon name={ICONS[situation.kind] ?? 'info'} size={16} className="rr-bar-icon" />
      <p className="rr-bar-text">
        <strong className="rr-bar-headline">{headline}</strong>
        {detail && <span className="rr-bar-detail">{detail}</span>}
      </p>
      {error && (
        <span role="alert" className="rr-bar-error">
          {error}
        </span>
      )}
      <span className="rr-bar-actions">
        {changes && (
          <Button size="sm" variant="invisible" icon="history" onClick={() => onAction('changes')}>
            What changed
          </Button>
        )}
        {situation.kind === 'stopped' && (
          <Button size="sm" icon="x" disabled={busy} onClick={() => onAction('dismiss')}>
            Dismiss
          </Button>
        )}
        {(situation.kind === 'running' || situation.kind === 'stopped') && situation.job && (
          <Link to="/jobs/$id" params={{ id: situation.job }} className="rr-bar-link">
            Job page
          </Link>
        )}
        <Button
          size="sm"
          variant={primary.emphasis ? 'primary' : 'default'}
          icon={primary.icon}
          disabled={busy && primary.action !== 'view'}
          onClick={() => onAction(primary.action)}
        >
          {primary.label}
        </Button>
      </span>
    </section>
  )
}

function words({ pr, situation, since, stopped, progress, previousShown }: FreshnessBarProps): {
  headline: ReactNode
  detail?: ReactNode
} {
  const review = pr.review
  const reviewed = review?.reviewedHead
  const at = reviewed ? (
    <>
      {' '}
      at <Sha sha={reviewed} />
    </>
  ) : null
  const base = revealBidi(pr.baseRef)
  switch (situation.kind) {
    case 'none':
      return {
        headline: 'Not reviewed yet',
        detail: `A review runs /code-review ${pr.number} in a sandbox. Add context to steer it.`,
      }
    case 'current':
      return { headline: 'The review is current' }
    case 'stale': {
      const found = since?.kind === 'found' ? since.since : undefined
      return {
        headline: (
          <>
            {found && found.commits.length > 0
              ? newCommits(found.commits.length, commitsCut(found))
              : 'New commits'}{' '}
            since the review{at}
          </>
        ),
        detail: 'The findings and verdict are from that head. A re-review is told what changed.',
      }
    }
    case 'rebased':
      return {
        headline: `Rebased onto ${base}, same changes`,
        detail: (
          <>
            The rebase check found the same changes as{at ? <>{at}</> : ' the reviewed head'}.
            Carrying the review forward runs no AI and costs nothing.
          </>
        ),
      }
    case 'lint':
      return {
        headline: `Rebased onto ${base}, but the review file fails the linter`,
        detail:
          'A carry forward needs a file that passes. A re-review rewrites it, or fix it by hand and sync.',
      }
    case 'unknown':
      return situation.sync
        ? {
            headline: "Can't tell what changed: sync again",
            detail: (
              <>The head moved since the review{at} and no rebase check is recorded for it yet.</>
            ),
          }
        : {
            headline: "Can't tell what changed",
            detail:
              review?.rebase?.result === 'UNREACHABLE'
                ? 'The rebase check could not compare the heads. Re-review to be sure.'
                : "The review's head is not a full SHA, so no check can compare it. Re-review to be sure.",
          }
    case 'stopped': {
      // JOB-2: sleep or a lost network paused it, and a review the user started resumes by itself
      const paused = stopped?.status === 'INTERRUPTED' ? pausedReason(stopped.error) : undefined
      if (stopped && paused) {
        const ran =
          stopped.runMs !== undefined ? `It ran ${formatDuration(stopped.runMs)}` : undefined
        const slept = sleptNote(stopped.sleptMs)
        const figures = [ran, slept].filter(Boolean).join(', ')
        return {
          headline: `The last review ${paused}`,
          detail: (
            <>
              {figures ? `${figures.charAt(0).toUpperCase()}${figures.slice(1)}. ` : null}
              {pausedNote(stopped.priority)} Resume keeps its drafts, dismiss starts over.
            </>
          ),
        }
      }
      return {
        headline: stopped
          ? `The last review stopped: ${jobStatusLabel(stopped.status).toLowerCase()}`
          : 'The last review stopped',
        detail: (
          <>
            {stopped?.error ? <span className="rr-bar-quote">{stopped.error}</span> : null} Resume
            it to keep its drafts, or dismiss it to start over.
          </>
        ),
      }
    }
    case 'running': {
      const numbers = progress
        ? [
            progress.carry ? undefined : `turn ${progress.turns}`,
            !progress.carry && progress.costUsd !== undefined
              ? `${formatCost(progress.costUsd)}${progress.estimated ? ' est.' : ''}`
              : undefined,
            progress.runMs !== undefined ? formatDuration(progress.runMs) : undefined,
          ]
            .filter(Boolean)
            .join(' · ') || undefined
        : undefined
      const slept = sleptNote(progress?.sleptMs)
      return {
        headline: (
          <>
            {progress?.carry ? 'Carrying the review forward' : 'Review running'}
            {numbers && (
              <Badge tone="accent" glyph="ring" appearance="plain" className="rr-bar-progress">
                {numbers}
              </Badge>
            )}
          </>
        ),
        detail: (
          <>
            {slept && (
              <span className="rr-bar-slept">
                <Icon name="moon" size={12} />
                {`${slept.charAt(0).toUpperCase()}${slept.slice(1)}.`}
              </span>
            )}{' '}
            {previousShown ? (
              <>The findings and verdict below are the previous run&apos;s{at}, until it ends.</>
            ) : (
              'Findings appear as the agent submits them.'
            )}
          </>
        ),
      }
    }
  }
}
