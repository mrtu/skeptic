import { useMutation, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { Button, Icon, Tooltip } from '../../ui'
import { IndexAgain } from './IndexAgain'
import { pausedNote, pausedReason, reasonLabel } from './labels'

type Job = components['schemas']['Job']
type Problem = components['schemas']['Problem']

const STOPPED: readonly Job['status'][] = ['INTERRUPTED', 'BUDGET_EXCEEDED']
/** How an index job ends without an index: its commit is offered "Index again". */
const ENDED_WITHOUT_INDEX: readonly Job['status'][] = ['FAILED', 'CANCELLED', 'INTERRUPTED']

/** The app's own words for a refused call: its problem detail, untrusted, shown as text. */
function failure(error: unknown, fallback: string): Error {
  const detail = (error as Problem | undefined)?.detail
  return new Error(typeof detail === 'string' && detail !== '' ? detail : fallback)
}

/**
 * Cancel a running job, and resume or dismiss a stopped one (wave M2c review, F13-5): a dismissed job ends
 * CANCELLED for good, so a review that held its PR's export no longer does.
 */
export function JobActions({ job }: { job: Job }) {
  const client = useQueryClient()
  const refresh = () => {
    void client.invalidateQueries({ queryKey: ['jobs', job.id] })
    void client.invalidateQueries({ queryKey: ['jobs'] })
  }
  const path = { params: { path: { id: job.id } } }

  const cancel = useMutation({
    mutationFn: async () => {
      const { data, error } = await apiClient.POST('/api/jobs/{id}/cancel', path)
      if (error || !data) throw failure(error, 'Failed to cancel job')
      return data
    },
    onSuccess: refresh,
  })
  const resume = useMutation({
    mutationFn: async () => {
      const { data, error } = await apiClient.POST('/api/jobs/{id}/resume', path)
      if (error || !data) throw failure(error, 'Failed to resume job')
      return data
    },
    onSuccess: refresh,
  })
  const dismiss = useMutation({
    mutationFn: async () => {
      const { data, error } = await apiClient.POST('/api/jobs/{id}/dismiss', path)
      if (error || !data) throw failure(error, 'Failed to dismiss job')
      return data
    },
    onSuccess: refresh,
  })
  // Index jobs are not resumed by hand (the app answers 409): Index again replaces resume for them
  const stopped = STOPPED.includes(job.status) && job.type !== 'INDEX'
  // FIX-19, FIX-22: a failed, cancelled or interrupted index is indexed again on request
  const reindexable = job.type === 'INDEX' && ENDED_WITHOUT_INDEX.includes(job.status)
  const busy = cancel.isPending || resume.isPending || dismiss.isPending
  const error = cancel.error ?? resume.error ?? dismiss.error

  return (
    <div className="sk-job-actions">
      <div className="sk-job-actions-buttons">
        {job.status === 'RUNNING' && (
          <Button variant="danger" icon="stop" onClick={() => cancel.mutate()} disabled={busy}>
            Cancel
          </Button>
        )}
        {stopped && (
          <Button variant="primary" icon="play" onClick={() => resume.mutate()} disabled={busy}>
            Resume
          </Button>
        )}
        {stopped && (
          <Tooltip content="End it for good, so it can no longer be resumed">
            <Button icon="x" onClick={() => dismiss.mutate()} disabled={busy}>
              Dismiss
            </Button>
          </Tooltip>
        )}
        {reindexable && job.head !== undefined && <IndexAgain head={job.head} disabled={busy} />}
      </div>
      {dismiss.isSuccess && (
        <p role="status" className="sk-notice">
          Job dismissed: it ended cancelled and can no longer be resumed.
        </p>
      )}
      {error && (
        <p role="alert" className="sk-form-error">
          {error.message}
        </p>
      )}
    </div>
  )
}

/**
 * How the job ended: its error, what the error's code means, and the handler's outcome. All text. An interrupted job
 * that paused for sleep or the network says whether it resumes by itself (JOB-2).
 */
export function JobEnding({
  error,
  outcome,
  status,
  priority,
}: {
  error?: string
  outcome?: string
  status?: Job['status']
  priority?: Job['priority']
}) {
  if (!error && !outcome) return null
  const label = reasonLabel(error)
  const paused = status === 'INTERRUPTED' && pausedReason(error) !== undefined
  return (
    <div className="sk-job-ending" data-error={error ? true : undefined}>
      {error && (
        <p className="sk-job-error">
          <Icon name="alert" size={14} />
          <strong>Error </strong>
          <span>{error}</span>
        </p>
      )}
      {label && <p className="sk-job-reason">{label}</p>}
      {paused && (
        <p className="sk-job-reason" data-testid="paused-note">
          <Icon name="sync" size={14} />
          <span>{pausedNote(priority)}</span>
        </p>
      )}
      {outcome && (
        <p className="sk-job-outcome">
          <strong>Outcome </strong>
          <span>{outcome}</span>
        </p>
      )}
    </div>
  )
}
