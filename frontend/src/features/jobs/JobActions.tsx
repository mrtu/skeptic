import { useMutation, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { reasonLabel } from './labels'

type Job = components['schemas']['Job']
type Problem = components['schemas']['Problem']

const STOPPED: readonly Job['status'][] = ['INTERRUPTED', 'BUDGET_EXCEEDED']

const button = (background: string): React.CSSProperties => ({
  padding: '0.5rem 1rem',
  background,
  color: 'white',
  border: 'none',
  borderRadius: '4px',
  cursor: 'pointer',
})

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
  // FIX-19: a commit whose index failed is indexed again only on request
  const reindex = useMutation({
    mutationFn: async () => {
      const { data, error } = await apiClient.POST('/api/jobs', {
        body: { type: 'INDEX', head: job.head, params: { reindex: true } },
      })
      if (error || !data) throw failure(error, 'Failed to index the commit again')
      return data
    },
    onSuccess: () => void client.invalidateQueries({ queryKey: ['jobs'] }),
  })
  const stopped = STOPPED.includes(job.status)
  const reindexable = job.type === 'INDEX' && job.status === 'FAILED' && job.head !== undefined
  const busy = cancel.isPending || resume.isPending || dismiss.isPending || reindex.isPending
  const error = cancel.error ?? resume.error ?? dismiss.error ?? reindex.error

  return (
    <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'end', gap: '0.5rem' }}>
      <div style={{ display: 'flex', gap: '0.5rem' }}>
        {job.status === 'RUNNING' && (
          <button onClick={() => cancel.mutate()} disabled={busy} style={button('#dc3545')}>
            Cancel
          </button>
        )}
        {stopped && (
          <button onClick={() => resume.mutate()} disabled={busy} style={button('#007bff')}>
            Resume
          </button>
        )}
        {stopped && (
          <button
            onClick={() => dismiss.mutate()}
            disabled={busy}
            title="End it for good, so it can no longer be resumed"
            style={button('#6c757d')}
          >
            Dismiss
          </button>
        )}
        {reindexable && (
          <button
            onClick={() => reindex.mutate()}
            disabled={busy}
            title="Index this commit again, from the start"
            style={button('#007bff')}
          >
            Index again
          </button>
        )}
      </div>
      {reindex.data && (
        <div role="status">
          Indexing queued:{' '}
          <a href={`/jobs/${encodeURIComponent(reindex.data.id)}`}>job {reindex.data.id}</a>
        </div>
      )}
      {dismiss.isSuccess && (
        <div role="status">Job dismissed: it ended cancelled and can no longer be resumed.</div>
      )}
      {error && <div role="alert">{error.message}</div>}
    </div>
  )
}

/** How the job ended: its error, what the error's code means, and the handler's outcome. All text. */
export function JobEnding({ error, outcome }: { error?: string; outcome?: string }) {
  if (!error && !outcome) return null
  const label = reasonLabel(error)
  return (
    <div className="job-ending" style={{ marginBottom: '1rem' }}>
      {error && (
        <p style={{ margin: '0 0 0.25rem', color: '#dc3545' }}>
          <strong>Error: </strong>
          <span>{error}</span>
        </p>
      )}
      {label && <p style={{ margin: '0 0 0.25rem' }}>{label}</p>}
      {outcome && (
        <p style={{ margin: 0 }}>
          <strong>Outcome: </strong>
          <span>{outcome}</span>
        </p>
      )}
    </div>
  )
}
