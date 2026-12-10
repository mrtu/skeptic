import type { components } from '../../api/schema'
import {
  Badge,
  EmptyState,
  formatCost,
  Icon,
  OriginMark,
  RelativeTime,
  SEVERITY_TONES,
  Sha,
  VerdictBadge,
  type BadgeTone,
} from '../../ui'
import { ReviewHistoryList } from '../jobs'
import { runKindLabel } from '../jobs/ReviewHistory'
import { modelAndEffort } from '../jobs/format'
import { SEVERITY_ORDER, STATUS } from '../review/components'
import { revealBidi } from '../review/markdown'
import type { AnchorState, SinceFile, SinceFinding, SinceLastReview, SinceResult } from './api'

type ReviewStatus = components['schemas']['ReviewStatus']
type Finding = components['schemas']['Finding']
type Severity = components['schemas']['Severity']

export interface SincePanelProps {
  pr: number
  review?: ReviewStatus
  since?: SinceResult
  loading: boolean
  error?: string
  /** The PR's findings, for the mark of who wrote each one. */
  findings: readonly Finding[]
  githubUrl?: string
  /** Shows a finding in the Findings tab and the diff. */
  onFinding: (key: string) => void
  /** Shows a file in the diff. */
  onFile: (path: string) => void
}

const ANCHORS: Record<AnchorState, { label: string; tone: BadgeTone; meaning: string }> = {
  UNCHANGED: {
    label: 'unchanged',
    tone: 'success',
    meaning: 'The lines it points at are the same at the new head',
  },
  CODE_CHANGED: {
    label: 'code changed',
    tone: 'attention',
    meaning: 'The code it points at changed since the review: check whether it still holds',
  },
  MOVED: {
    label: 'moved',
    tone: 'accent',
    meaning: 'The same lines moved: the finding was re-mapped to where they are now',
  },
  LOST: {
    label: 'lost',
    tone: 'danger',
    meaning: 'Its lines could not be found at the new head: the code was removed or rewritten',
  },
  NO_ANCHOR: { label: 'no anchor', tone: 'neutral', meaning: 'The finding points at no lines' },
}

const REBASE: Record<
  NonNullable<SinceLastReview['rebase']>['result'],
  { label: string; tone: BadgeTone; meaning: string }
> = {
  REBASE_ONLY: {
    label: 'Rebase only',
    tone: 'accent',
    meaning: 'rebase_check.sh found the same changes at both heads',
  },
  SUBSTANTIVE: {
    label: 'Changes differ',
    tone: 'attention',
    meaning: 'rebase_check.sh found changes beyond a rebase',
  },
  UNREACHABLE: {
    label: 'Could not decide',
    tone: 'neutral',
    meaning: 'rebase_check.sh could not compare the heads',
  },
}

const CHANGE: Record<SinceFile['change'], { letter: string; word: string }> = {
  ADDED: { letter: 'A', word: 'added' },
  MODIFIED: { letter: 'M', word: 'modified' },
  DELETED: { letter: 'D', word: 'deleted' },
  RENAMED: { letter: 'R', word: 'renamed' },
  COPIED: { letter: 'C', word: 'copied' },
}

const SEVERITY_ICONS = {
  BLOCKER: 'x-circle',
  WARNING: 'alert',
  SUGGESTION: 'light-bulb',
  NIT: 'dot',
} as const

/**
 * "Since the last review" (UX §3.4, R3): what the previous review said on one side, what changed on the other, each
 * prior finding with its anchor state at the new head, and the review history under them. Commit subjects, authors,
 * paths, finding titles and the users' context are untrusted text.
 */
export function SincePanel(props: SincePanelProps) {
  const { pr, since, loading, error } = props
  const found = since?.kind === 'found' ? since.since : undefined
  return (
    <div className="rr-since">
      {loading ? (
        <p className="rr-note">Loading what changed...</p>
      ) : error ? (
        <p role="alert" className="rr-error">
          {error}
        </p>
      ) : !found ? (
        <EmptyState compact icon="history" title="No previous review">
          {props.review && props.review.freshness !== 'none'
            ? 'Skeptic has no synced head for the review to compare with. Sync the PR, then look again.'
            : 'This PR has not been reviewed yet, so there is nothing to compare. A first review reads the whole PR.'}
        </EmptyState>
      ) : (
        <div className="rr-since-grid">
          <PreviousReview {...props} data={found} />
          <WhatChanged {...props} data={found} />
        </div>
      )}
      <section className="rr-since-history" aria-label="Review history">
        <ReviewHistoryList pr={pr} />
      </section>
    </div>
  )
}

function PreviousReview({
  review,
  data: since,
  findings,
  githubUrl,
  onFinding,
}: SincePanelProps & { data: SinceLastReview }) {
  const run = review?.lastRun
  const byKey = new Map(findings.map((f) => [f.key, f]))
  // In display order: by severity, then as listed
  const ordered: SinceFinding[] = SEVERITY_ORDER.flatMap((severity) =>
    since.findings.filter((f) => f.severity === severity),
  )
  return (
    <section className="rr-col" aria-labelledby="rr-previous">
      <h3 id="rr-previous" className="rr-col-title">
        Previous review
      </h3>
      <div className="rr-facts">
        {review?.verdict && (
          <VerdictBadge kind={review.verdict.kind} text={revealBidi(review.verdict.text)} />
        )}
        <span className="rr-meta">
          at <Sha sha={since.from} githubUrl={githubUrl} />
        </span>
        {run && run.head?.startsWith(since.from.slice(0, 7)) && (
          <span className="rr-meta">
            {runKindLabel(run.kind)}
            {modelAndEffort(run.model, run.effort)
              ? ` · ${modelAndEffort(run.model, run.effort)}`
              : ''}
            {run.costUsd !== undefined ? ` · ${formatCost(run.costUsd)}` : ''}
          </span>
        )}
      </div>
      {ordered.length === 0 ? (
        <p className="rr-note">The review raised no findings.</p>
      ) : (
        <ul className="rr-findings" aria-label="Findings of the previous review">
          {ordered.map((f) => {
            const full = byKey.get(f.key)
            return (
              <li key={f.key} className="rr-finding" data-anchor={f.anchorState}>
                <button type="button" className="rr-row-button" onClick={() => onFinding(f.key)}>
                  <span className={`rr-sev sk-tone-${SEVERITY_TONES[f.severity as Severity]}`}>
                    <Icon name={SEVERITY_ICONS[f.severity as Severity]} size={12} />
                  </span>
                  {f.fileId && <span className="rr-finding-id">{revealBidi(f.fileId)}</span>}
                  <span className="rr-finding-title">{revealBidi(f.title)}</span>
                </button>
                <span className="rr-finding-status" data-status={f.status}>
                  {STATUS[f.status]}
                </span>
                <AnchorChip state={f.anchorState} />
                {full && (
                  <OriginMark
                    origin={full.origin}
                    edited={full.pendingEdits.length > 0}
                    size={14}
                  />
                )}
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}

export function AnchorChip({ state }: { state: AnchorState }) {
  const look = ANCHORS[state]
  return (
    <Badge tone={look.tone} tooltip={look.meaning} className="rr-anchor">
      {look.label}
    </Badge>
  )
}

function WhatChanged({
  data: since,
  githubUrl,
  onFile,
}: SincePanelProps & { data: SinceLastReview }) {
  const rebase = since.rebase ? REBASE[since.rebase.result] : undefined
  const same = since.from === since.to
  return (
    <section className="rr-col" aria-labelledby="rr-changed">
      <h3 id="rr-changed" className="rr-col-title">
        What changed
      </h3>
      <div className="rr-facts">
        <span className="rr-meta rr-range">
          <Sha sha={since.from} githubUrl={githubUrl} />
          <Icon name="arrow-right" size={12} label="to" />
          <Sha sha={since.to} githubUrl={githubUrl} />
        </span>
        {rebase && (
          <Badge tone={rebase.tone} tooltip={rebase.meaning}>
            {rebase.label}
          </Badge>
        )}
      </div>
      {same ? (
        <p className="rr-note">Nothing: the review is of the latest head.</p>
      ) : (
        <>
          <h4 className="rr-sub-title">
            Commits <span className="sk-counter">{since.commits.length}</span>
          </h4>
          {since.commitsListed === 'UNREAD' ? (
            <p className="rr-note" data-listed="UNREAD">
              Git could not list the commits, so none are shown. That does not mean there are none.
            </p>
          ) : since.commits.length === 0 ? (
            <p className="rr-note">
              No new commits of the PR&apos;s own: the base moved or the branch was rebased.
            </p>
          ) : (
            <ol className="rr-commits" aria-label="Commits since the review">
              {since.commits.map((c) => (
                <li key={c.sha} className="rr-commit">
                  <Sha sha={c.sha} githubUrl={githubUrl} date={c.committedAt} />
                  <span className="rr-commit-subject">{revealBidi(c.subject)}</span>
                  <span className="rr-commit-meta">
                    {revealBidi(c.author)} · <RelativeTime date={c.committedAt} />
                  </span>
                </li>
              ))}
            </ol>
          )}
          <h4 className="rr-sub-title">
            Files <span className="sk-counter">{since.files.length}</span>
          </h4>
          {since.filesListed === 'UNREAD' ? (
            <p className="rr-note" data-listed="UNREAD">
              Git could not list the files, so none are shown. That does not mean there are none.
            </p>
          ) : since.files.length === 0 ? (
            <p className="rr-note">No file differs between the two heads.</p>
          ) : (
            <ul className="rr-files" aria-label="Files changed since the review">
              {since.files.map((f) => (
                <li key={f.path} className="rr-file">
                  <span
                    className={`rr-change rr-change-${f.change.toLowerCase()}`}
                    aria-label={CHANGE[f.change].word}
                  >
                    {CHANGE[f.change].letter}
                  </span>
                  <button
                    type="button"
                    className="rr-row-button rr-file-path"
                    disabled={f.change === 'DELETED'}
                    onClick={() => onFile(f.path)}
                  >
                    {revealBidi(f.path)}
                  </button>
                  <span className="rr-counts sk-num">
                    <span className="rr-add">+{f.additions}</span>{' '}
                    <span className="rr-del">−{f.deletions}</span>
                  </span>
                </li>
              ))}
            </ul>
          )}
          {since.truncated &&
            (since.commitsListed === 'CUT' ||
              since.filesListed === 'CUT' ||
              (since.commitsListed === undefined && since.filesListed === undefined)) && (
              <p className="rr-note">
                The lists stop at 50 commits and 200 files. The diff has the rest.
              </p>
            )}
        </>
      )}
    </section>
  )
}
