import { Link, useNavigate } from '@tanstack/react-router'
import { useCallback, useMemo, useRef, useState } from 'react'
import {
  CountChips,
  EmptyState,
  ExternalLink,
  formatAbsolute,
  formatCost,
  formatRelative,
  FreshnessBadge,
  Icon,
  Kbd,
  pullUrl,
  RelativeTime,
  SplitButton,
  Tabs,
  Tooltip,
  useGithubUrl,
  useShortcut,
  VerdictBadge,
  type IconName,
  type SeverityCounts,
  type SplitButtonItem,
} from '../../ui'
import {
  useEnqueue,
  usePrs,
  useRunningFigures,
  useStoppedJob,
  type Job,
  type PrSummary,
  type ReviewRun,
  type ReviewStatus,
} from './api'
import { AddPrBox } from './AddPrBox'
import { CarryForwardDialog } from './CarryForwardDialog'
import { JobDuration } from './JobDuration'
import './jobs.css'
import { pausedReason } from './labels'
import { describeRun, ReviewHistoryPopover } from './ReviewHistory'
import { StartReviewDialog } from './StartReviewDialog'

export type QueueFilter = 'needs-review' | 'stale' | 'reviewed' | 'all'

export const QUEUE_FILTERS: readonly QueueFilter[] = ['needs-review', 'stale', 'reviewed', 'all']

const FILTER_LABELS: Record<QueueFilter, string> = {
  'needs-review': 'Needs review',
  stale: 'Stale',
  reviewed: 'Reviewed',
  all: 'All',
}

type Next = ReviewStatus['next']

/** A PR the app sent before it had review statuses: never reviewed, as far as the queue can tell. */
const NO_REVIEW: ReviewStatus = { freshness: 'none', running: false, runs: 0, next: 'REVIEW' }

export function reviewOf(pr: PrSummary): ReviewStatus {
  return pr.review ?? NO_REVIEW
}

/** Which filter tab a PR falls under: never reviewed, behind its head, or current. */
export function filterOf(pr: PrSummary): Exclude<QueueFilter, 'all'> {
  switch (reviewOf(pr).freshness) {
    case 'none':
      return 'needs-review'
    case 'current':
      return 'reviewed'
    default:
      return 'stale'
  }
}

export function filterCounts(prs: readonly PrSummary[]): Record<QueueFilter, number> {
  const counts: Record<QueueFilter, number> = {
    'needs-review': 0,
    stale: 0,
    reviewed: 0,
    all: prs.length,
  }
  for (const pr of prs) counts[filterOf(pr)]++
  return counts
}

interface Primary {
  label: string
  icon: IconName
  tooltip: string
}

/**
 * The primary action of a PR's status: `VIEW` also stands for a review stopped at its budget (`resumeJob`) and a
 * rebased review whose file fails the linter (`failsLint`), which the PR page resolves (wave UXb review, U7-4).
 */
export function primaryOf(review: ReviewStatus): Primary {
  if (review.next === 'VIEW' && !review.running) {
    if (review.resumeJob) {
      return {
        label: 'Resume',
        icon: 'play',
        tooltip: 'The last review stopped before it ended: resume or dismiss it on the PR page',
      }
    }
    if (review.failsLint) {
      return {
        label: 'Fix lint',
        icon: 'alert',
        tooltip:
          'The review file fails the skill’s linter, so it cannot be carried forward: open the PR',
      }
    }
  }
  return primaryFor(review.next)
}

/** The split button's primary action: what will happen, from `review.next` (UX §1.1, §3.2). */
export function primaryFor(next: Next): Primary {
  switch (next) {
    case 'REVIEW':
      return {
        label: 'Review',
        icon: 'play',
        tooltip: 'Start the first review, with the app’s defaults',
      }
    case 'RE_REVIEW':
      return {
        label: 'Re-review',
        icon: 'sync',
        tooltip: 'New commits changed the code: review again, with the last run’s model and effort',
      }
    case 'CARRY_FORWARD':
      return {
        label: 'Carry forward',
        icon: 'arrow-right',
        tooltip: 'Rebase only: move the review to the new head with no AI',
      }
    case 'SYNC':
      return {
        label: 'Sync',
        icon: 'sync',
        tooltip: 'Sync the PR so the rebase check can say whether to re-review',
      }
    case 'VIEW':
      return { label: 'View', icon: 'eye', tooltip: 'Watch the running review' }
    case 'NONE':
      return { label: 'Open', icon: 'pull-request', tooltip: 'The review is current: open the PR' }
  }
}

const REBASE_WORDS = {
  REBASE_ONLY: 'rebase only',
  SUBSTANTIVE: 'substantive changes',
  UNREACHABLE: 'could not decide',
} as const

/** The Status badge's tooltip: the reviewed head, the current head and the rebase verdict. */
export function statusTooltip(pr: PrSummary): string {
  const review = reviewOf(pr)
  const parts: string[] = []
  if (review.running) parts.push('A review is running for this PR.')
  if (review.reviewedHead) parts.push(`Reviewed at ${review.reviewedHead.slice(0, 7)}.`)
  else parts.push('Not reviewed yet.')
  if (pr.head) parts.push(`Head now ${pr.head.slice(0, 7)}.`)
  if (review.rebase) {
    parts.push(
      `Rebase check: ${REBASE_WORDS[review.rebase.result]}, ${formatAbsolute(review.rebase.recordedAt)}.`,
    )
  } else if (review.freshness === 'unknown') {
    parts.push('No rebase check for this head yet.')
  }
  return parts.join(' ')
}

/** "2h · $4.10 · 2 runs". */
export function lastRunSummary(run: ReviewRun, runs: number, now: Date): string {
  const when = /^\d{4}-\d{2}-\d{2}$/.test(run.date)
    ? run.date
    : formatRelative(run.date, now, false)
  return [
    when,
    run.costUsd !== undefined ? formatCost(run.costUsd) : undefined,
    runs > 1 ? `${runs} runs` : undefined,
  ]
    .filter(Boolean)
    .join(' · ')
}

type DialogState =
  | { kind: 'review'; pr: PrSummary; rereview: boolean }
  | { kind: 'carry'; pr: PrSummary }
  | undefined

interface Notice {
  text: string
  job?: Job
  error?: boolean
}

export interface QueueScreenProps {
  /** The filter tab, from the URL. Kept in the screen without it. */
  filter?: QueueFilter
  onFilterChange?: (filter: QueueFilter) => void
}

/**
 * The queue (UX §1.1): every PR with where its review stands, what the last run found and cost, and the one action
 * that comes next. Dense, 32 px rows, `j` and `k` to move, `Enter` to open, `r` for the row's action. PR text is
 * untrusted: text nodes only.
 */
export function QueueScreen({ filter: controlled, onFilterChange }: QueueScreenProps = {}) {
  const prs = usePrs()
  const navigate = useNavigate()
  const enqueue = useEnqueue()
  const githubUrl = useGithubUrl()
  const [own, setOwn] = useState<QueueFilter>('all')
  // The URL may hold anything: an unknown filter is All
  const filter = QUEUE_FILTERS.includes(controlled as QueueFilter)
    ? (controlled as QueueFilter)
    : controlled === undefined
      ? own
      : 'all'
  // No row is selected until j, k or a click picks one, so r never acts on a row the user did not choose. The
  // selection is the PR's number, never its position: a refetch that reorders the list keeps it (U7-1)
  const [selected, setSelected] = useState<number>()
  const [dialog, setDialog] = useState<DialogState>(undefined)
  const [notice, setNotice] = useState<Notice | undefined>(undefined)
  const rows = useRef(new Map<number, HTMLTableRowElement>())
  const addRef = useRef<HTMLInputElement>(null)

  const all = useMemo(() => prs.data ?? [], [prs.data])
  const counts = useMemo(() => filterCounts(all), [all])
  const shown = useMemo(
    () => (filter === 'all' ? all : all.filter((pr) => filterOf(pr) === filter)),
    [all, filter],
  )
  const current = selected === undefined ? undefined : shown.find((pr) => pr.number === selected)

  const changeFilter = (next: string) => {
    const value = next as QueueFilter
    setSelected(undefined)
    if (controlled === undefined) setOwn(value)
    onFilterChange?.(value)
  }

  const queued = useCallback((text: string) => (job: Job) => setNotice({ text, job }), [])
  const failed = useCallback((error: Error) => setNotice({ text: error.message, error: true }), [])

  const startReview = useCallback(
    (pr: PrSummary, rereview: boolean) => {
      const last = reviewOf(pr).lastRun
      const params: Record<string, string> = {}
      if (rereview && last?.model) params.model = last.model
      if (rereview && last?.effort) params.effort = last.effort
      enqueue.mutate(
        { type: 'REVIEW', pr: pr.number, params },
        {
          onSuccess: queued(`${rereview ? 'Re-review' : 'Review'} of #${pr.number} queued`),
          onError: failed,
        },
      )
    },
    [enqueue, queued, failed],
  )

  const sync = useCallback(
    (pr: PrSummary) =>
      enqueue.mutate(
        { type: 'SYNC', pr: pr.number },
        { onSuccess: queued(`Sync of #${pr.number} queued`), onError: failed },
      ),
    [enqueue, queued, failed],
  )

  const openNumber = useCallback(
    (n: number) => void navigate({ to: '/prs/$number', params: { number: String(n) } }),
    [navigate],
  )

  const openPr = useCallback(
    (pr: PrSummary) => void navigate({ to: '/prs/$number', params: { number: String(pr.number) } }),
    [navigate],
  )

  const view = useCallback(
    (pr: PrSummary) => {
      const review = reviewOf(pr)
      const job = review.lastRun?.job
      // A stopped review or a file that fails lint is resolved on the PR page, not the job page
      if (review.running && job) void navigate({ to: '/jobs/$id', params: { id: job } })
      else openPr(pr)
    },
    [navigate, openPr],
  )

  const runPrimary = useCallback(
    (pr: PrSummary) => {
      switch (reviewOf(pr).next) {
        case 'REVIEW':
          return startReview(pr, false)
        case 'RE_REVIEW':
          return startReview(pr, true)
        case 'CARRY_FORWARD':
          return setDialog({ kind: 'carry', pr })
        case 'SYNC':
          return sync(pr)
        case 'VIEW':
          return view(pr)
        case 'NONE':
          return openPr(pr)
      }
    },
    [startReview, sync, view, openPr],
  )

  const menuFor = (pr: PrSummary): SplitButtonItem[] => {
    const review = reviewOf(pr)
    const items: SplitButtonItem[] = []
    const reviewed = review.freshness !== 'none'
    // A stopped review is resumed or dismissed first: a new review would discard its drafts, a carry is refused
    if (!review.running && !review.resumeJob) {
      items.push({
        label: 'Review with options...',
        icon: 'gear',
        description: 'Model, effort and context for this review',
        onSelect: () => setDialog({ kind: 'review', pr, rereview: reviewed }),
      })
      if (review.next !== 'REVIEW' && review.next !== 'RE_REVIEW') {
        items.push({
          label: reviewed ? 'Review again' : 'Review',
          icon: 'play',
          description: reviewed ? 'A new AI review of the latest head' : 'The first AI review',
          onSelect: () => startReview(pr, reviewed),
        })
      }
      if (
        review.next !== 'CARRY_FORWARD' &&
        review.rebase?.result === 'REBASE_ONLY' &&
        !review.failsLint
      ) {
        items.push({
          label: 'Carry forward...',
          icon: 'arrow-right',
          description: 'Rebase only: no AI, no cost',
          onSelect: () => setDialog({ kind: 'carry', pr }),
        })
      }
    }
    if (review.next !== 'SYNC') {
      items.push({
        label: 'Sync',
        icon: 'sync',
        description: 'Fetch the PR and check its new commits',
        onSelect: () => sync(pr),
      })
    }
    if (review.running && review.next !== 'VIEW' && review.lastRun?.job) {
      items.push({ label: 'View job', icon: 'eye', onSelect: () => view(pr) })
    }
    if (review.next !== 'NONE') {
      items.push({ label: 'Open PR', icon: 'pull-request', onSelect: () => openPr(pr) })
    }
    return items
  }

  const focusRow = (index: number) => {
    const pr = shown[index]
    if (pr) rows.current.get(pr.number)?.focus()
  }

  const move = (delta: number) => {
    if (shown.length === 0) return
    const next = current
      ? Math.max(0, Math.min(shown.length - 1, shown.indexOf(current) + delta))
      : 0
    setSelected(shown[next].number)
    focusRow(next)
  }

  useShortcut('j', () => move(1), { scope: 'queue', description: 'Next PR' })
  useShortcut('k', () => move(-1), { scope: 'queue', description: 'Previous PR' })
  useShortcut(
    'enter',
    (event) => {
      const target = event.target
      // Enter on a link or button does what it does: the shortcut took the key, so pass the press on
      if (
        target instanceof HTMLElement &&
        target.closest('a, button, [role="menuitem"], summary')
      ) {
        target.click()
        return
      }
      if (current) openPr(current)
    },
    { scope: 'queue', description: 'Open the selected PR' },
  )
  useShortcut('r', () => current && runPrimary(current), {
    scope: 'queue',
    description: 'Primary action of the selected PR',
  })
  useShortcut('a', () => addRef.current?.focus(), {
    scope: 'queue',
    description: 'Add a PR: sync it, then review it',
  })

  const table = (
    <QueueTable
      prs={shown}
      selected={current?.number}
      githubUrl={githubUrl}
      rowRef={(n, node) => {
        if (node) rows.current.set(n, node)
        else rows.current.delete(n)
      }}
      onSelect={(pr) => setSelected(pr.number)}
      onPrimary={runPrimary}
      menuFor={menuFor}
      busy={enqueue.isPending}
      emptyFilter={filter !== 'all'}
    />
  )

  return (
    <div className="sk-queue">
      <div className="sk-page-head">
        <h1 className="sk-page-title">Queue</h1>
        <AddPrBox inputRef={addRef} onSynced={openNumber} />
        {notice && (
          <p
            role={notice.error ? 'alert' : 'status'}
            className="sk-notice"
            data-error={notice.error || undefined}
          >
            <Icon name={notice.error ? 'alert' : 'check'} size={12} />
            <span>{notice.text}</span>
            {notice.job && (
              <Link to="/jobs/$id" params={{ id: notice.job.id }}>
                View job
              </Link>
            )}
          </p>
        )}
      </div>
      {prs.isLoading ? (
        <p className="sk-loading">Loading the queue...</p>
      ) : prs.isError ? (
        <p role="alert" className="sk-form-error">
          {prs.error.message}
        </p>
      ) : all.length === 0 ? (
        <EmptyState icon="pull-request" title="No PRs yet">
          Add a PR by its number or URL above (press <Kbd keys="a" />
          ). Skeptic syncs it, reviews it when you confirm, and lists it here.
        </EmptyState>
      ) : (
        <Tabs
          label="Filter PRs by review freshness"
          selected={filter}
          onSelect={changeFilter}
          className="sk-queue-tabs"
          tabs={QUEUE_FILTERS.map((f) => ({
            id: f,
            label: FILTER_LABELS[f],
            count: counts[f],
            content: f === filter ? table : null,
          }))}
        />
      )}
      {dialog?.kind === 'review' && (
        <StartReviewDialog
          open
          onClose={() => setDialog(undefined)}
          pr={dialog.pr.number}
          head={dialog.pr.head}
          rereview={dialog.rereview}
          lastRun={reviewOf(dialog.pr).lastRun}
          onStarted={queued(
            `${dialog.rereview ? 'Re-review' : 'Review'} of #${dialog.pr.number} queued`,
          )}
        />
      )}
      {dialog?.kind === 'carry' && (
        <CarryForwardDialog
          open
          onClose={() => setDialog(undefined)}
          pr={dialog.pr.number}
          rebase={reviewOf(dialog.pr).rebase}
          onQueued={queued(`Carry forward of #${dialog.pr.number} queued`)}
        />
      )}
    </div>
  )
}

function HeaderCell({
  label,
  tooltip,
  className,
}: {
  label: string
  tooltip?: string
  className?: string
}) {
  return (
    <th scope="col" className={className}>
      {tooltip ? (
        <Tooltip content={tooltip}>
          <span tabIndex={0} className="sk-th-help">
            {label}
          </span>
        </Tooltip>
      ) : (
        label
      )}
    </th>
  )
}

interface QueueTableProps {
  prs: readonly PrSummary[]
  selected?: number
  githubUrl?: string
  rowRef: (n: number, node: HTMLTableRowElement | null) => void
  onSelect: (pr: PrSummary) => void
  onPrimary: (pr: PrSummary) => void
  menuFor: (pr: PrSummary) => SplitButtonItem[]
  busy: boolean
  emptyFilter: boolean
}

function QueueTable({
  prs,
  selected,
  githubUrl,
  rowRef,
  onSelect,
  onPrimary,
  menuFor,
  busy,
  emptyFilter,
}: QueueTableProps) {
  const now = new Date()
  if (prs.length === 0 && emptyFilter) {
    return (
      <EmptyState compact icon="filter" title="No PRs in this filter">
        Pick another tab, or All, to see every PR.
      </EmptyState>
    )
  }
  return (
    <div className="sk-table-wrap">
      <table className="sk-table sk-queue-table">
        <thead>
          <tr>
            <HeaderCell label="PR" className="sk-col-pr" />
            <HeaderCell
              label="Status"
              tooltip="Review freshness: the reviewed head against the PR's current head and the rebase check"
            />
            <HeaderCell label="Verdict" tooltip="The last review's verdict" />
            <HeaderCell
              label="Findings"
              tooltip="Open findings per severity: blockers, warnings, suggestions, nits"
            />
            <HeaderCell
              label="Last run"
              tooltip="When the last review ran, its cost and the number of runs. Click for the history"
            />
            <HeaderCell label="Action" className="sk-col-action" />
          </tr>
        </thead>
        <tbody>
          {prs.map((pr) => (
            <QueueRow
              key={pr.number}
              pr={pr}
              now={now}
              selected={pr.number === selected}
              githubUrl={githubUrl}
              rowRef={(node) => rowRef(pr.number, node)}
              onSelect={() => onSelect(pr)}
              onPrimary={() => onPrimary(pr)}
              menu={menuFor(pr)}
              busy={busy}
            />
          ))}
        </tbody>
      </table>
    </div>
  )
}

function QueueRow({
  pr,
  now,
  selected,
  githubUrl,
  rowRef,
  onSelect,
  onPrimary,
  menu,
  busy,
}: {
  pr: PrSummary
  now: Date
  selected: boolean
  githubUrl?: string
  rowRef: (node: HTMLTableRowElement | null) => void
  onSelect: () => void
  onPrimary: () => void
  menu: SplitButtonItem[]
  busy: boolean
}) {
  const review = reviewOf(pr)
  const last = review.lastRun
  const figures = useRunningFigures(review.running ? last?.job : undefined)
  // JOB-2: a review the Mac's sleep or a lost network stopped says so
  const stopped = useStoppedJob(review.running ? undefined : review.resumeJob)
  const paused =
    stopped?.status === 'INTERRUPTED' && stopped.id === review.resumeJob
      ? pausedReason(stopped.error)
      : undefined
  const primary = paused
    ? {
        ...primaryOf(review),
        tooltip: `The last review ${paused}: resume or dismiss it on the PR page`,
      }
    : primaryOf(review)
  const behind =
    review.freshness === 'stale' || review.freshness === 'rebased' || review.freshness === 'unknown'
  const counts = (pr.findingCounts ?? last?.findings) as SeverityCounts | undefined
  const github = pullUrl(githubUrl, pr.number)
  const running = review.running
    ? { turns: figures.turns ?? last?.turns, costUsd: figures.costUsd ?? last?.costUsd }
    : undefined

  return (
    <tr
      ref={rowRef}
      tabIndex={-1}
      data-pr={pr.number}
      data-selected={selected || undefined}
      className="sk-queue-row"
      onClick={onSelect}
    >
      <td className="sk-col-pr">
        <div className="sk-pr-cell">
          <Link
            to="/prs/$number"
            params={{ number: String(pr.number) }}
            className="sk-pr-number sk-num"
          >
            #{pr.number}
          </Link>
          <Tooltip content={pr.title}>
            <Link
              to="/prs/$number"
              params={{ number: String(pr.number) }}
              className="sk-pr-title"
              tabIndex={-1}
            >
              {pr.title}
            </Link>
          </Tooltip>
          <span className="sk-pr-meta">
            <span className="sk-pr-author">{pr.author}</span>
            {pr.updatedAt && (
              <>
                {' · '}
                <RelativeTime date={pr.updatedAt} suffix={false} />
              </>
            )}
          </span>
          {github && (
            <ExternalLink
              href={github}
              className="sk-pr-github"
              tooltip={`#${pr.number} on GitHub`}
            >
              <span className="sk-visually-hidden">#{pr.number} on GitHub</span>
            </ExternalLink>
          )}
        </div>
      </td>
      <td>
        <span className="sk-queue-status">
          <FreshnessBadge
            freshness={review.freshness}
            running={running}
            tooltip={statusTooltip(pr)}
          />
          {running && figures.runMs !== undefined && (
            <span className="sk-queue-runtime">
              <JobDuration
                job={{
                  runMs: figures.runMs,
                  ...(figures.sleptMs !== undefined ? { sleptMs: figures.sleptMs } : {}),
                }}
                now={now.getTime()}
              />
            </span>
          )}
          {paused && <span className="sk-job-paused">{paused}</span>}
        </span>
      </td>
      <td>
        {review.verdict ? (
          <VerdictBadge
            kind={review.verdict.kind}
            text={review.verdict.text}
            at={behind ? review.reviewedHead : undefined}
          />
        ) : (
          <span className="sk-muted">-</span>
        )}
      </td>
      <td>{counts ? <CountChips counts={counts} /> : <span className="sk-muted">-</span>}</td>
      <td className="sk-num">
        {last ? (
          <ReviewHistoryPopover
            pr={pr.number}
            tooltip={`${describeRun(last)} · ${/^\d{4}-\d{2}-\d{2}$/.test(last.date) ? last.date : formatAbsolute(last.date)}`}
            label={`Last run ${lastRunSummary(last, review.runs, now)}, show the review history`}
          >
            {lastRunSummary(last, review.runs, now)}
          </ReviewHistoryPopover>
        ) : (
          <span className="sk-muted">-</span>
        )}
      </td>
      <td className="sk-col-action">
        <SplitButton
          size="sm"
          label={primary.label}
          icon={primary.icon}
          tooltip={primary.tooltip}
          onClick={onPrimary}
          items={menu}
          menuLabel={`More actions for #${pr.number}`}
          disabled={busy && review.next !== 'VIEW' && review.next !== 'NONE'}
        />
      </td>
    </tr>
  )
}
