import { useEffect, useState } from 'react'
import { useParams, Link } from '@tanstack/react-router'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { TraceViewer } from './TraceViewer'
import { PermissionDenialsPanel } from './PermissionDenialsPanel'
import { CanaryResultsPanel } from './CanaryResultsPanel'
import { ReplayMissesPanel } from './ReplayMissesPanel'

type JobEvent = components['schemas']['JobEvent']

export function JobDetailScreen() {
  const { id } = useParams({ from: '/jobs/$id' })
  const queryClient = useQueryClient()
  const [liveEvents, setLiveEvents] = useState<JobEvent[]>([])
  const [activePanel, setActivePanel] = useState<'trace' | 'denials' | 'canary' | 'misses'>('trace')

  const { data: job, isLoading } = useQuery({
    queryKey: ['jobs', id],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}', {
        params: { path: { id } },
      })
      if (error) throw new Error('Failed to load job')
      return data
    },
  })

  const cancelMutation = useMutation({
    mutationFn: async () => {
      const { data, error } = await apiClient.POST('/api/jobs/{id}/cancel', {
        params: { path: { id } },
      })
      if (error) throw new Error('Failed to cancel job')
      return data
    },
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['jobs', id] })
    },
  })

  const resumeMutation = useMutation({
    mutationFn: async () => {
      const { data, error } = await apiClient.POST('/api/jobs/{id}/resume', {
        params: { path: { id } },
      })
      if (error) throw new Error('Failed to resume job')
      return data
    },
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['jobs', id] })
    },
  })

  // A boolean, not the job object: a refetch makes a new object and would reopen the stream each time
  const isActive = job !== undefined && ['QUEUED', 'RUNNING'].includes(job.status)

  useEffect(() => {
    if (!isActive) return

    const eventSource = new EventSource(`/api/jobs/${id}/events`)

    eventSource.addEventListener('job-event', (e) => {
      const event = JSON.parse(e.data) as JobEvent
      setLiveEvents((prev) => [...prev, event])
    })

    eventSource.addEventListener('job', () => {
      queryClient.invalidateQueries({ queryKey: ['jobs', id] })
    })

    eventSource.addEventListener('end', () => {
      queryClient.invalidateQueries({ queryKey: ['jobs', id] })
      eventSource.close()
    })

    // EventSource reconnects by itself and resends Last-Event-ID, so an error must not close it
    eventSource.onerror = () => {
      console.warn('SSE connection lost, the browser will reconnect')
    }

    return () => {
      eventSource.close()
    }
  }, [id, isActive, queryClient])

  if (isLoading) return <div style={{ padding: '1rem' }}>Loading...</div>
  if (!job) return <div style={{ padding: '1rem' }}>Job not found</div>

  // Refetched recent events and live events overlap, so keep one per sequence number
  const allEvents = Array.from(
    new Map([...(job.recentEvents || []), ...liveEvents].map((e) => [e.sequence, e])).values(),
  ).sort((a, b) => a.sequence - b.sequence)

  return (
    <div style={{ padding: '1rem' }}>
      <div style={{ marginBottom: '1rem' }}>
        <Link to="/jobs" style={{ marginRight: '1rem' }}>
          ← Back to jobs
        </Link>
      </div>

      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'start',
          marginBottom: '1rem',
        }}
      >
        <div>
          <h1 style={{ margin: 0 }}>
            Job {job.id.substring(0, 8)}
            <JobTypeBadge type={job.type} style={{ marginLeft: '1rem' }} />
            <JobStatusBadge status={job.status} style={{ marginLeft: '0.5rem' }} />
          </h1>
          {job.pr && (
            <div style={{ marginTop: '0.5rem' }}>
              PR:{' '}
              <Link to="/prs/$number" params={{ number: String(job.pr) }}>
                #{job.pr}
              </Link>
            </div>
          )}
        </div>

        <div style={{ display: 'flex', gap: '0.5rem' }}>
          {job.status === 'RUNNING' && (
            <button
              onClick={() => cancelMutation.mutate()}
              disabled={cancelMutation.isPending}
              style={{
                padding: '0.5rem 1rem',
                background: '#dc3545',
                color: 'white',
                border: 'none',
                borderRadius: '4px',
                cursor: 'pointer',
              }}
            >
              Cancel
            </button>
          )}
          {['INTERRUPTED', 'BUDGET_EXCEEDED'].includes(job.status) && (
            <button
              onClick={() => resumeMutation.mutate()}
              disabled={resumeMutation.isPending}
              style={{
                padding: '0.5rem 1rem',
                background: '#007bff',
                color: 'white',
                border: 'none',
                borderRadius: '4px',
                cursor: 'pointer',
              }}
            >
              Resume
            </button>
          )}
        </div>
      </div>

      <div
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))',
          gap: '1rem',
          marginBottom: '1rem',
        }}
      >
        <MetricCard label="Model" value={job.model || '-'} />
        <MetricCard label="Effort" value={job.effort || '-'} />
        <MetricCard label="Cost" value={job.costUsd ? `$${job.costUsd.toFixed(2)}` : '-'} />
        <MetricCard label="Tokens" value={job.tokens ? job.tokens.toLocaleString() : '-'} />
        <MetricCard label="Turns" value={job.turns?.toString() || '-'} />
        <MetricCard label="Duration" value={formatDuration(job.startedAt, job.finishedAt)} />
      </div>

      {job.stages && job.stages.length > 0 && (
        <div style={{ marginBottom: '1rem' }}>
          <h2>Stages</h2>
          <table style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead>
              <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
                <th style={{ padding: '0.5rem' }}>Stage</th>
                <th style={{ padding: '0.5rem' }}>Status</th>
                <th style={{ padding: '0.5rem' }}>Duration</th>
                <th style={{ padding: '0.5rem' }}>Error</th>
              </tr>
            </thead>
            <tbody>
              {job.stages.map((stage) => (
                <tr key={stage.stage} style={{ borderBottom: '1px solid #eee' }}>
                  <td style={{ padding: '0.5rem' }}>{stage.stage}</td>
                  <td style={{ padding: '0.5rem' }}>
                    <StageStatusBadge status={stage.status} />
                  </td>
                  <td style={{ padding: '0.5rem' }}>
                    {stage.durationMs ? `${stage.durationMs}ms` : '-'}
                  </td>
                  <td style={{ padding: '0.5rem', color: '#dc3545' }}>{stage.error || '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <div style={{ marginBottom: '1rem' }}>
        <div style={{ display: 'flex', gap: '0.5rem', borderBottom: '2px solid #ccc' }}>
          {(['trace', 'denials', 'canary', 'misses'] as const).map((panel) => (
            <button
              key={panel}
              onClick={() => setActivePanel(panel)}
              style={{
                padding: '0.5rem 1rem',
                background: activePanel === panel ? '#007bff' : 'transparent',
                color: activePanel === panel ? 'white' : 'black',
                border: 'none',
                borderBottom: activePanel === panel ? '2px solid #007bff' : 'none',
                cursor: 'pointer',
                fontWeight: activePanel === panel ? 'bold' : 'normal',
              }}
            >
              {panel === 'trace' && 'Trace'}
              {panel === 'denials' && 'Permissions'}
              {panel === 'canary' && 'Canary'}
              {panel === 'misses' && 'Replay Misses'}
            </button>
          ))}
        </div>

        <div style={{ marginTop: '1rem' }}>
          {activePanel === 'trace' && <TraceViewer jobId={id} events={allEvents} />}
          {activePanel === 'denials' && (
            <PermissionDenialsPanel denials={job.permissionDenials || []} />
          )}
          {activePanel === 'canary' && <CanaryResultsPanel jobId={id} />}
          {activePanel === 'misses' && <ReplayMissesPanel jobId={id} />}
        </div>
      </div>
    </div>
  )
}

function JobTypeBadge({ type, style }: { type: string; style?: React.CSSProperties }) {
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
        ...style,
      }}
    >
      {type}
    </span>
  )
}

function JobStatusBadge({ status, style }: { status: string; style?: React.CSSProperties }) {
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

  const statusStyle = colors[status] || { background: '#6c757d', color: 'white' }

  return (
    <span
      style={{
        ...statusStyle,
        padding: '0.25rem 0.5rem',
        borderRadius: '4px',
        fontSize: '0.75rem',
        fontWeight: 'bold',
        ...style,
      }}
    >
      {status.replace(/_/g, ' ')}
    </span>
  )
}

function StageStatusBadge({ status }: { status: string }) {
  const colors: Record<string, { background: string; color: string }> = {
    pending: { background: '#6c757d', color: 'white' },
    running: { background: '#ffc107', color: 'black' },
    succeeded: { background: '#28a745', color: 'white' },
    failed: { background: '#dc3545', color: 'white' },
    skipped: { background: '#6c757d', color: 'white' },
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
      {status}
    </span>
  )
}

function MetricCard({ label, value }: { label: string; value: string }) {
  return (
    <div
      style={{
        border: '1px solid #ccc',
        borderRadius: '4px',
        padding: '1rem',
      }}
    >
      <div style={{ fontSize: '0.75rem', color: '#6c757d', marginBottom: '0.25rem' }}>{label}</div>
      <div style={{ fontSize: '1.25rem', fontWeight: 'bold' }}>{value}</div>
    </div>
  )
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
