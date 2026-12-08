import type { Finding, Job } from './api'
import { ErrorMessage } from './ErrorMessage'
import { exportEnded, useExport, type ReadOnlyReason, type Refusal } from './hooks'
import { findingsWithPending, pendingCount } from './pending'

interface PendingEditsBarProps {
  pr: number
  findings: readonly Finding[]
  /** Set when the review file is known to fail the linter. Export is off until it passes. */
  readOnly?: ReadOnlyReason
  /** Set when the app takes no edits and no export (the linter can't check a human pass yet). */
  blocked?: string
  /** How often to poll the export job, in milliseconds. */
  pollMs?: number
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
      return 'A review of this PR can still be resumed. Resuming it after an export would conflict, so finish or cancel it first.'
    case 'HUMAN_PASS_UNSUPPORTED':
      return 'The linter does not accept a human pass yet.'
    case 'EXPORT_REFUSED':
      return 'The export could not be built.'
    default:
      return 'The export was refused.'
  }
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
export function PendingEditsBar({ pr, findings, readOnly, blocked, pollMs }: PendingEditsBarProps) {
  const { mutation, job, jobError, refusal } = useExport(pr, pollMs)
  const count = pendingCount(findings)
  const touched = findingsWithPending(findings).length
  const lintFailure: ReadOnlyReason | undefined =
    readOnly ?? (refusal?.code === 'LINT_FAILED' ? refusal : undefined)
  const otherRefusal = refusal && refusal.code !== 'LINT_FAILED' ? refusal : undefined
  // A job that can't be read any more doesn't hold the button: the error says why
  const running = job !== undefined && !exportEnded(job) && !jobError
  const disabled =
    count === 0 || readOnly !== undefined || blocked !== undefined || running || mutation.isPending

  return (
    <section className="pending-edits-bar" aria-label="Pending edits">
      <span className="pending-count">
        {count === 0
          ? 'No pending edits'
          : `${plural(count, 'pending edit', 'pending edits')} on ${plural(touched, 'finding', 'findings')}`}
      </span>

      <button type="button" disabled={disabled} onClick={() => mutation.mutate()}>
        Export
      </button>

      {blocked !== undefined && (
        <div role="status" className="edits-blocked">
          {blocked}
        </div>
      )}

      {lintFailure && (
        <div role="status" className="read-only-notice">
          <strong>Read-only review file.</strong> It fails the linter, so export is disabled until a
          review job or you fix it. Your edits stay pending and reach the agent at the next review.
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
        </div>
      )}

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
    </section>
  )
}
