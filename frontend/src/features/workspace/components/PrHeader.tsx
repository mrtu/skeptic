import type { ReactNode } from 'react'
import type { components } from '../../../api/schema'
import {
  CountChips,
  ExternalLink,
  formatCost,
  FreshnessBadge,
  Icon,
  pullUrl,
  Sha,
  Tooltip,
  VerdictBadge,
  type SeverityCounts,
} from '../../../ui'
import { revealBidi } from '../../review/markdown'

type PrDetail = components['schemas']['PrDetail']
type ReviewStatus = components['schemas']['ReviewStatus']

export interface PrHeaderProps {
  pr: PrDetail
  head?: string
  counts: SeverityCounts
  githubUrl?: string
  /** Buttons at the end of the line: the edits bar here, re-review and the GitHub draft later (UX-9, UX-10). */
  actions?: ReactNode
  /** Small tools before the actions: the description and review file toggles. */
  tools?: ReactNode
}

const RESULT_WORDS = {
  REBASE_ONLY: 'rebase only, same changes',
  SUBSTANTIVE: 'the changes differ',
  UNREACHABLE: 'could not be checked',
} as const

/** What the freshness badge's tooltip says: the reviewed head, the current one and the rebase verdict (UX §1.1). */
export function freshnessTooltip(
  review: ReviewStatus,
  head: string | undefined,
): string | undefined {
  if (review.running) return 'A review is running for this PR'
  if (review.freshness === 'none') return 'No review of this PR yet'
  const parts = [
    review.reviewedHead ? `Reviewed at ${review.reviewedHead.slice(0, 7)}` : undefined,
    head ? `head ${head.slice(0, 7)}` : undefined,
    review.rebase ? `rebase check: ${RESULT_WORDS[review.rebase.result]}` : undefined,
  ].filter(Boolean)
  return parts.length > 0 ? parts.join(', ') : undefined
}

/**
 * The workspace's one header line (UX §1.1): number and title, author, base and head, the head commit linked to
 * GitHub, freshness and verdict badges, open findings, cost, then the actions. The title, author and branch come
 * from the PR, so they are text.
 */
export function PrHeader({ pr, head, counts, githubUrl, actions, tools }: PrHeaderProps) {
  const review = pr.review
  const prLink = pullUrl(githubUrl, pr.number)
  const stale = review && review.freshness !== 'current' && review.freshness !== 'none'
  return (
    <header className="pr-header">
      <h1 className="pr-header-title">
        <span className="pr-number">PR #{pr.number}</span>{' '}
        <span className="pr-title">{revealBidi(pr.title)}</span>
      </h1>
      {prLink && (
        <ExternalLink href={prLink} className="pr-github" tooltip="Open the PR on GitHub" icon>
          <span className="sk-visually-hidden">Open the PR on GitHub</span>
        </ExternalLink>
      )}
      <span className="pr-meta">
        <span className="pr-author">
          <Icon name="person" size={12} />
          {revealBidi(pr.author)}
        </span>
        <span className="pr-branches">
          <Icon name="branch" size={12} />
          <code>{revealBidi(pr.baseRef)}</code>
          <span aria-label="from">←</span>
          {head ? <Sha sha={head} githubUrl={githubUrl} /> : <span>no synced head</span>}
        </span>
      </span>
      <span className="pr-badges">
        {review && (
          <FreshnessBadge
            freshness={review.freshness}
            running={
              review.running
                ? {
                    ...(review.lastRun?.turns !== undefined ? { turns: review.lastRun.turns } : {}),
                    ...(review.lastRun?.costUsd !== undefined
                      ? { costUsd: review.lastRun.costUsd }
                      : {}),
                  }
                : false
            }
            tooltip={freshnessTooltip(review, head)}
          />
        )}
        {review?.verdict && (
          <VerdictBadge
            kind={review.verdict.kind}
            text={revealBidi(review.verdict.text)}
            {...(stale && review.reviewedHead ? { at: review.reviewedHead } : {})}
          />
        )}
        <CountChips counts={counts} />
        {pr.costSpentUsd !== undefined && (
          <Tooltip
            content={`Spent on this PR${pr.costCapUsd !== undefined ? `, cap ${formatCost(pr.costCapUsd)}` : ''}`}
          >
            <span className="pr-cost sk-num" tabIndex={0}>
              {formatCost(pr.costSpentUsd)}
            </span>
          </Tooltip>
        )}
      </span>
      <span className="pr-header-spacer" />
      {tools && <span className="pr-tools">{tools}</span>}
      {actions && <span className="pr-actions">{actions}</span>}
    </header>
  )
}
