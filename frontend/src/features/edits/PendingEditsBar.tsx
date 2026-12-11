import { Button, SkepticMark, useShortcut } from '../../ui'
import type { ClosedEdit, Finding, Job } from './api'
import { ErrorMessage } from './ErrorMessage'
import {
  exportEnded,
  useLapsedEdits,
  useDismissStoppedReview,
  useExport,
  type ReadOnlyReason,
  type Refusal,
} from './hooks'
import {
  describePendingEdit,
  findingsWithPending,
  ORIGIN_LABELS,
  originCounts,
  pendingCount,
} from './pending'
import { refusedReopens, useReaddAsNew } from './readd'
import './edits.css'

interface PendingEditsBarProps {
  pr: number
  findings: readonly Finding[]
  /** Set when the review file is known to fail the linter. Export is off until it passes. */
  readOnly?: ReadOnlyReason
  /** Set when the app takes no edits and no export (the linter can't check a human pass yet). */
  blocked?: string
  /** How often to poll the export job, in milliseconds. */
  pollMs?: number
  /** The shortcut scope of the page: `e` exports there, as the button does (UX §1.7). */
  shortcutScope?: string
}

function plural(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`
}

function jobLine(job: Job): string {
  switch (job.status) {
    case 'QUEUED':
      return 'Export queued'
    case 'RUNNING':
      return 'Exporting'
    case 'SUCCEEDED':
      return 'Exported to the review file'
    case 'CANCELLED':
      return 'Export cancelled'
    case 'INTERRUPTED':
      return 'Export interrupted by a restart, it runs again'
    default:
      return `Export ended ${job.status.toLowerCase().replace(/_/g, ' ')}`
  }
}

/** What the bar says about a refusal, by its code. The app's own detail and reasons follow as text. */
function refusalLine(refusal: Refusal): string {
  switch (refusal.code) {
    case 'PR_BUSY':
      return 'A review or an export of this PR is queued or running. Export again once it ends.'
    case 'NOTHING_PENDING':
      return 'Nothing to export: the edits were written or undone meanwhile.'
    case 'REVIEW_RESUMABLE':
      return 'A review of this PR can still be resumed. Resuming it after an export would conflict, so resume it, start a new review, or dismiss it. A stopped review cannot be cancelled.'
    case 'HUMAN_PASS_UNSUPPORTED':
      return 'The linter does not accept a human pass yet.'
    case 'EXPORT_REFUSED':
      return 'The export could not be built.'
    case 'REOPEN_NEEDS_NEW_ID':
      return 'The linter does not take a closed finding back with its id. Add it again as a new finding, which says what it reopens, then export.'
    default:
      return 'The export was refused.'
  }
}

/** When an edit was closed, in the reader's time zone, or the app's own value when it is not a date. */
function closedAtLabel(at: string): string {
  const date = new Date(at)
  if (Number.isNaN(date.getTime())) return at
  return date.toLocaleString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  })
}

/** How many lapsed edits the bar lists. The finding panel lists each finding's own. */
const LAPSED_SHOWN = 10

/**
 * The edits an export closed because the review file had closed their finding (wave M2c review, F13-2), newest
 * first: most often a review's own export, which leaves no export job on the page. The reason quotes the review
 * file, so every value is a text node.
 */
export function LapsedEdits({
  edits,
  findings,
  label = 'Lapsed edits',
}: {
  edits: readonly ClosedEdit[]
  findings?: readonly Finding[]
  label?: string
}) {
  const lapsed = edits.filter((e) => e.lapsed).slice(0, LAPSED_SHOWN)
  if (lapsed.length === 0) return null
  const name = (key: string) => {
    const finding = findings?.find((f) => f.key === key)
    return finding ? (finding.fileId ?? finding.title) : undefined
  }
  return (
    <details className="lapsed-edits">
      <summary>
        <strong>Lapsed: the review file had closed the finding</strong>{' '}
        <span className="sk-counter">{lapsed.length}</span>
      </summary>
      <ul aria-label={label}>
        {lapsed.map((e) => (
          <li key={e.id}>
            {findings && <span className="lapsed-finding">{name(e.finding) ?? 'A finding'}: </span>}
            <span className="lapsed-edit">{describePendingEdit(e)}</span>
            {e.reason && <span className="lapsed-reason"> - {e.reason}</span>}{' '}
            <time className="lapsed-when" dateTime={e.closedAt}>
              {closedAtLabel(e.closedAt)}
            </time>{' '}
            <a href={`/jobs/${encodeURIComponent(e.closedBy)}`}>job {e.closedBy}</a>
          </li>
        ))}
      </ul>
    </details>
  )
}

/**
 * Where the pending edits came from, when not all are the user's own (THR §3.1): "2 accepted from the agent, 1
 * rollback". Proposals still waiting are never counted: they are not pending edits until accepted.
 */
function OriginSummary({ findings }: { findings: readonly Finding[] }) {
  const counts = originCounts(findings)
  const others = (['AGENT_PROPOSAL', 'ROLLBACK'] as const).filter((o) => counts[o] > 0)
  if (others.length === 0) return null
  const parts = others.map((o) => `${counts[o]} ${ORIGIN_LABELS[o]}`)
  return (
    <span className="pending-origins" data-origins={others.join(' ')}>
      {others.includes('AGENT_PROPOSAL') && <SkepticMark size={12} tooltip={false} />}
      {parts.join(', ')}
    </span>
  )
}

/** "Re-add as a new finding" for each finding whose reopen the linter refused (REOPEN_NEEDS_NEW_ID). */
function ReaddButtons({
  findings,
  pr,
  onDone,
}: {
  findings: readonly Finding[]
  pr: number
  onDone: () => void
}) {
  const readd = useReaddAsNew(pr)
  return (
    <div className="readd">
      {findings.map((f) => (
        <Button
          key={f.key}
          size="sm"
          disabled={readd.isPending || f.anchors.length === 0}
          onClick={() => readd.mutate(f, { onSuccess: onDone })}
        >
          Re-add {f.fileId ?? f.title} as a new finding
        </Button>
      ))}
      <ErrorMessage error={readd.error} />
    </div>
  )
}

function Reasons({ label, errors }: { label: string; errors: string[] }) {
  if (errors.length === 0) return null
  return (
    <ul aria-label={label}>
      {errors.map((e, i) => (
        <li key={i}>{e}</li>
      ))}
    </ul>
  )
}

/**
 * The pending-edits bar (DESIGN §7.8): how many edits wait for export, the export button, the export job's
 * progress and result, and why export is off or was refused. A refusal sits beside the button, which stays
 * enabled so the export can be tried again once the cause is gone (U6-1). Only a review file the app reports
 * read-only, or an app that takes no export, holds the button.
 */
export function PendingEditsBar({
  pr,
  findings,
  readOnly,
  blocked,
  pollMs,
  shortcutScope,
}: PendingEditsBarProps) {
  const { mutation, job, jobError, refusal } = useExport(pr, pollMs)
  const lapsed = useLapsedEdits(pr)
  const dismiss = useDismissStoppedReview(pr)
  const exportNow = () => {
    dismiss.reset()
    mutation.mutate()
  }
  const count = pendingCount(findings)
  const touched = findingsWithPending(findings).length
  const lintFailure: ReadOnlyReason | undefined =
    readOnly ?? (refusal?.code === 'LINT_FAILED' ? refusal : undefined)
  const otherRefusal = refusal && refusal.code !== 'LINT_FAILED' ? refusal : undefined
  // A job that can't be read any more doesn't hold the button: the error says why
  const running = job !== undefined && !exportEnded(job) && !jobError
  const disabled =
    count === 0 || readOnly !== undefined || blocked !== undefined || running || mutation.isPending
  useShortcut(
    'e',
    () => {
      if (!disabled) exportNow()
    },
    {
      scope: shortcutScope ?? 'pending edits',
      description: 'Export the pending edits',
      enabled: shortcutScope !== undefined,
    },
  )

  return (
    <section className="pending-edits-bar" aria-label="Pending edits">
      <span className="pending-count">
        {count === 0
          ? 'No pending edits'
          : `${plural(count, 'pending edit', 'pending edits')} on ${plural(touched, 'finding', 'findings')}`}
      </span>
      <OriginSummary findings={findings} />

      <Button
        size="sm"
        variant={count > 0 ? 'primary' : 'default'}
        disabled={disabled}
        onClick={exportNow}
      >
        Export
      </Button>

      {/* Everything else the bar says, on a line of its own under the header: empty when there is nothing */}
      <div className="pending-edits-notes">
        {blocked !== undefined && (
          <div role="status" className="edits-blocked">
            {blocked}
          </div>
        )}

        {lintFailure && (
          <div role="status" className="read-only-notice">
            <strong>Read-only review file.</strong> It fails the linter, so export is disabled until
            a review job or you fix it. Your edits stay pending and reach the agent at the next
            review.
            {lintFailure.reason && <div className="read-only-reason">{lintFailure.reason}</div>}
            <Reasons label="Lint errors" errors={lintFailure.errors} />
          </div>
        )}

        {otherRefusal && (
          <div
            role="status"
            className={`export-refusal export-refusal-${otherRefusal.code ?? 'other'}`}
          >
            <strong>{refusalLine(otherRefusal)}</strong>
            {otherRefusal.reason && (
              <div className="export-refusal-reason">{otherRefusal.reason}</div>
            )}
            <Reasons label="Reasons" errors={otherRefusal.errors} />
            {otherRefusal.code === 'REOPEN_NEEDS_NEW_ID' && (
              <ReaddButtons
                findings={refusedReopens(findings, otherRefusal.errors)}
                pr={pr}
                onDone={() => mutation.reset()}
              />
            )}
            {otherRefusal.code === 'REVIEW_RESUMABLE' && (
              <Button
                size="sm"
                disabled={dismiss.isPending}
                onClick={() =>
                  dismiss.mutate(otherRefusal.job, {
                    // The refusal is answered: the next export is checked afresh
                    onSuccess: () => mutation.reset(),
                  })
                }
              >
                Dismiss the stopped review
              </Button>
            )}
          </div>
        )}

        {dismiss.data && (
          <div role="status" className="review-dismissed">
            <span>
              Review {dismiss.data.id} dismissed: it can no longer be resumed, so the edits can be
              exported.
            </span>{' '}
            <a href={`/jobs/${encodeURIComponent(dismiss.data.id)}`}>Open the job</a>
          </div>
        )}
        <ErrorMessage error={dismiss.error} />

        <LapsedEdits edits={lapsed.data ?? []} findings={findings} />

        {job && (
          <div role="status" className={`export-job export-job-${job.status.toLowerCase()}`}>
            <span>{jobLine(job)}</span>{' '}
            <a href={`/jobs/${encodeURIComponent(job.id)}`}>job {job.id}</a>
            {job.error && <div className="export-job-error">{job.error}</div>}
            {/* What the export wrote, and which edits lapsed because the file had closed their finding */}
            {exportEnded(job) && job.outcome && (
              <div className="export-job-outcome">{job.outcome}</div>
            )}
          </div>
        )}

        {/* A refusal is shown above, by its code */}
        {!refusal && <ErrorMessage error={mutation.error} />}
        <ErrorMessage error={jobError} />
      </div>
    </section>
  )
}
