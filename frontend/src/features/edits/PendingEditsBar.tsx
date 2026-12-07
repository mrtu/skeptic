import { EditError, type Finding, type Job } from './api'
import { ErrorMessage } from './ErrorMessage'
import { isTerminal, useExport, type ReadOnlyReason } from './hooks'
import { findingsWithPending, pendingCount } from './pending'

interface PendingEditsBarProps {
  pr: number
  findings: readonly Finding[]
  /** Set when the review file is known to fail the linter. A 409 refusal of an export sets it too. */
  readOnly?: ReadOnlyReason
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
    default:
      return `Export ended ${job.status.toLowerCase().replace(/_/g, ' ')}`
  }
}

/**
 * The pending-edits bar (DESIGN §7.8): how many edits wait for export, the export button, the export job's
 * progress and result, and why export is disabled for a lint-failing review file.
 */
export function PendingEditsBar({ pr, findings, readOnly, pollMs }: PendingEditsBarProps) {
  const { mutation, job, jobError, refusal } = useExport(pr, pollMs)
  const count = pendingCount(findings)
  const touched = findingsWithPending(findings).length
  const blocked = readOnly ?? refusal
  // A job that can't be read any more doesn't hold the button: the error says why
  const running = job !== undefined && !isTerminal(job.status) && !jobError
  const disabled = count === 0 || blocked !== undefined || running || mutation.isPending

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

      {blocked && (
        <div role="status" className="read-only-notice">
          <strong>Read-only review file.</strong> It fails the linter, so export is disabled until a
          review job or you fix it. Your edits stay pending and reach the agent at the next review.
          {blocked.reason && <div className="read-only-reason">{blocked.reason}</div>}
          {blocked.errors.length > 0 && (
            <ul aria-label="Lint errors">
              {blocked.errors.map((e, i) => (
                <li key={i}>{e}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      {job && (
        <div role="status" className={`export-job export-job-${job.status.toLowerCase()}`}>
          <span>{jobLine(job)}</span>{' '}
          <a href={`/jobs/${encodeURIComponent(job.id)}`}>job {job.id}</a>
          {job.error && <div className="export-job-error">{job.error}</div>}
        </div>
      )}

      {/* A refusal is shown in the read-only notice above */}
      {!(mutation.error instanceof EditError && mutation.error.conflict) && (
        <ErrorMessage error={mutation.error} />
      )}
      <ErrorMessage error={jobError} />
    </section>
  )
}
