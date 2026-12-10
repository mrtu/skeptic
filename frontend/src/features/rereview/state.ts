import type { components } from '../../api/schema'
import type { BadgeTone, IconName } from '../../ui'

type ReviewStatus = components['schemas']['ReviewStatus']

/**
 * Where the PR page stands (UX §3.2), from the PR's `ReviewStatus` and the job this page follows. `next` is the
 * server's primary action, and VIEW means one of three things, each named here: a job is running, a stopped review
 * can be resumed or dismissed, or a rebased review's file fails the linter, so it can't be carried forward.
 */
export type Situation =
  | { kind: 'running'; job?: string }
  | { kind: 'stopped'; job: string }
  | { kind: 'lint' }
  | { kind: 'none' }
  | { kind: 'current' }
  | { kind: 'stale' }
  | { kind: 'rebased' }
  | { kind: 'unknown'; sync: boolean }

/** What a click does. `view` shows the Agent tab, `changes` the "Since review" tab. */
export type Action = 'review' | 'rereview' | 'carry' | 'sync' | 'view' | 'resume' | 'dismiss'

export interface Primary {
  action: Action
  label: string
  icon: IconName
  tooltip: string
  /** A primary button: something needs doing. A current review's re-review is a plain one. */
  emphasis: boolean
}

/** A job this page started or resumed, and whether it still runs. */
export interface FollowedJob {
  id: string
  live: boolean
}

export function situationOf(review: ReviewStatus | undefined, followed?: FollowedJob): Situation {
  if (followed?.live) return { kind: 'running', job: followed.id }
  if (!review) return { kind: 'none' }
  if (review.running) return { kind: 'running', job: review.lastRun?.job }
  if (review.resumeJob) return { kind: 'stopped', job: review.resumeJob }
  if (review.next === 'VIEW' && review.failsLint) return { kind: 'lint' }
  switch (review.freshness) {
    case 'none':
      return { kind: 'none' }
    case 'current':
      return { kind: 'current' }
    case 'stale':
      return { kind: 'stale' }
    case 'rebased':
      return { kind: 'rebased' }
    case 'unknown':
      return { kind: 'unknown', sync: review.next === 'SYNC' }
  }
}

/** The one action that comes next, as the header's split button and the bar offer it. */
export function primaryOf(situation: Situation): Primary {
  switch (situation.kind) {
    case 'running':
      return {
        action: 'view',
        label: 'View agent',
        icon: 'eye',
        tooltip: 'Watch the running review in the Agent tab',
        emphasis: false,
      }
    case 'stopped':
      return {
        action: 'resume',
        label: 'Resume',
        icon: 'play',
        tooltip: 'Resume the stopped review where it stopped, keeping its drafts',
        emphasis: true,
      }
    case 'none':
      return {
        action: 'review',
        label: 'Review',
        icon: 'play',
        tooltip: 'Start the first review, with context if you like',
        emphasis: true,
      }
    case 'rebased':
      return {
        action: 'carry',
        label: 'Carry forward',
        icon: 'arrow-right',
        tooltip: 'Rebase only: move the review to the new head with no AI and no cost',
        emphasis: true,
      }
    case 'unknown':
      if (situation.sync) {
        return {
          action: 'sync',
          label: 'Sync',
          icon: 'sync',
          tooltip: 'Sync the PR, so the rebase check can say whether to re-review',
          emphasis: true,
        }
      }
      return rereview(true)
    case 'lint':
      return {
        ...rereview(true),
        tooltip: 'A re-review rewrites the review file, so it passes the linter again',
      }
    case 'stale':
      return rereview(true)
    case 'current':
      return rereview(false)
  }
}

function rereview(emphasis: boolean): Primary {
  return {
    action: 'rereview',
    label: 'Re-review',
    icon: 'sync',
    tooltip: emphasis
      ? 'Review again, told what changed since the last review'
      : 'The review is current: review again anyway, with context if you like',
    emphasis,
  }
}

/** The freshness bar's look: hidden for a current review. */
export const BAR_TONES: Record<Situation['kind'], BadgeTone | undefined> = {
  running: 'accent',
  stopped: 'severe',
  lint: 'severe',
  none: 'neutral',
  current: undefined,
  stale: 'attention',
  rebased: 'accent',
  unknown: 'neutral',
}

/** Whether the review shown is of an older head than the latest synced one. */
export function reviewIsBehind(review: ReviewStatus | undefined): boolean {
  return (
    review?.freshness === 'stale' ||
    review?.freshness === 'rebased' ||
    review?.freshness === 'unknown'
  )
}

/** "3 new commits", "1 new commit", "50+ new commits" when the list was cut. */
/** Whether the commit list was cut at its limit: files cut alone leave the count exact (U9-4). */
export function commitsCut(since: { truncated: boolean; commitsListed?: string }): boolean {
  return since.commitsListed !== undefined ? since.commitsListed === 'CUT' : since.truncated
}

export function newCommits(count: number, truncated: boolean): string {
  return `${count}${truncated ? '+' : ''} new ${count === 1 && !truncated ? 'commit' : 'commits'}`
}

/** A SHA as the page shows it: 7 characters. */
export function short(sha: string | undefined): string {
  return sha ? sha.slice(0, 7) : 'an unknown head'
}
