import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { apiClient } from '../../api/client'

export function JobListScreen() {
  const { data: jobs, isLoading } = useQuery({
    queryKey: ['jobs'],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs')
      if (error) throw new Error('Failed to load jobs')
      return data || []
    },
  })

  return (
    <div style={{ padding: '1rem' }}>
      <h1>Jobs</h1>

      {isLoading ? (
        <div>Loading...</div>
      ) : !jobs || jobs.length === 0 ? (
        <div>No jobs found</div>
      ) : (
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
              <th style={{ padding: '0.5rem' }}>ID</th>
              <th style={{ padding: '0.5rem' }}>Type</th>
              <th style={{ padding: '0.5rem' }}>PR</th>
              <th style={{ padding: '0.5rem' }}>Status</th>
              <th style={{ padding: '0.5rem' }}>Created</th>
              <th style={{ padding: '0.5rem' }}>Duration</th>
              <th style={{ padding: '0.5rem' }}>Cost</th>
            </tr>
          </thead>
          <tbody>
            {jobs.map((job) => (
              <tr key={job.id} style={{ borderBottom: '1px solid #eee' }}>
                <td style={{ padding: '0.5rem', fontFamily: 'monospace', fontSize: '0.875rem' }}>
                  <Link to="/jobs/$id" params={{ id: job.id }}>
                    {job.id.substring(0, 8)}
                  </Link>
                </td>
                <td style={{ padding: '0.5rem' }}>
                  <JobTypeBadge type={job.type} />
                </td>
                <td style={{ padding: '0.5rem' }}>
                  {job.pr ? (
                    <Link to="/prs/$number" params={{ number: String(job.pr) }}>
                      #{job.pr}
                    </Link>
                  ) : (
                    '-'
                  )}
                </td>
                <td style={{ padding: '0.5rem' }}>
                  <JobStatusBadge status={job.status} />
                </td>
                <td style={{ padding: '0.5rem', fontSize: '0.875rem' }}>
                  {formatTimestamp(job.createdAt)}
                </td>
                <td style={{ padding: '0.5rem', fontSize: '0.875rem' }}>
                  {formatDuration(job.startedAt, job.finishedAt)}
                </td>
                <td style={{ padding: '0.5rem', fontSize: '0.875rem' }}>
                  {job.costUsd ? `$${job.costUsd.toFixed(2)}` : '-'}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}

function JobTypeBadge({ type }: { type: string }) {
  const colors: Record<string, string> = {
    SYNC: '#6c757d',
    ANALYSE: '#17a2b8',
    REVIEW: '#007bff',
    EXPORT: '#28a745',
    VERIFY: '#ffc107',
    ASK: '#fd7e14',
    OVERLAY_APPLY: '#6610f2',
    INDEX: '#20c997',
  }

  return (
    <span
      style={{
        background: colors[type] || '#6c757d',
        color: 'white',
        padding: '0.25rem 0.5rem',
        borderRadius: '4px',
        fontSize: '0.75rem',
        fontWeight: 'bold',
      }}
    >
      {type}
    </span>
  )
}

function JobStatusBadge({ status }: { status: string }) {
  const colors: Record<string, { background: string; color: string }> = {
    QUEUED: { background: '#6c757d', color: 'white' },
    RUNNING: { background: '#ffc107', color: 'black' },
    SUCCEEDED: { background: '#28a745', color: 'white' },
    FAILED: { background: '#dc3545', color: 'white' },
    NEEDS_ATTENTION: { background: '#fd7e14', color: 'white' },
    ABORTED: { background: '#dc3545', color: 'white' },
    CANCELLED: { background: '#6c757d', color: 'white' },
    INTERRUPTED: { background: '#ffc107', color: 'black' },
    BUDGET_EXCEEDED: { background: '#fd7e14', color: 'white' },
  }

  const style = colors[status] || { background: '#6c757d', color: 'white' }

  return (
    <span
      style={{
        ...style,
        padding: '0.25rem 0.5rem',
        borderRadius: '4px',
        fontSize: '0.75rem',
        fontWeight: 'bold',
      }}
    >
      {status.replace(/_/g, ' ')}
    </span>
  )
}

function formatTimestamp(timestamp: string): string {
  const date = new Date(timestamp)
  const now = new Date()
  const diff = now.getTime() - date.getTime()

  if (diff < 60000) return 'just now'
  if (diff < 3600000) return `${Math.floor(diff / 60000)}m ago`
  if (diff < 86400000) return `${Math.floor(diff / 3600000)}h ago`

  return date.toLocaleString()
}

function formatDuration(startedAt?: string, finishedAt?: string): string {
  if (!startedAt) return '-'
  if (!finishedAt) {
    const duration = Date.now() - new Date(startedAt).getTime()
    return formatMs(duration)
  }

  const duration = new Date(finishedAt).getTime() - new Date(startedAt).getTime()
  return formatMs(duration)
}

function formatMs(ms: number): string {
  if (ms < 1000) return `${ms}ms`
  if (ms < 60000) return `${(ms / 1000).toFixed(1)}s`
  if (ms < 3600000) return `${Math.floor(ms / 60000)}m ${Math.floor((ms % 60000) / 1000)}s`
  return `${Math.floor(ms / 3600000)}h ${Math.floor((ms % 3600000) / 60000)}m`
}
