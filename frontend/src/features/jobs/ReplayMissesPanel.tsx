import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'

type ReplayCall = components['schemas']['ReplayCall']

interface ReplayMissesPanelProps {
  jobId: string
}

/**
 * The replay shim's logs of a run (X4-2): calls sync did not record, and calls made more often than recorded,
 * which replayed the last recorded answer, so the agent may have read stale data. The agent can write these
 * logs, so every value is a text node.
 */
export function ReplayMissesPanel({ jobId }: ReplayMissesPanelProps) {
  const { data, isLoading, error } = useQuery({
    queryKey: ['replay-misses', jobId],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}/replay-misses', {
        params: { path: { id: jobId } },
      })
      if (error || !data) throw new Error('Could not load the replay logs')
      return data
    },
  })

  if (isLoading) return <div>Loading replay logs...</div>
  if (error || !data) return <div role="alert">Could not load the replay logs</div>

  return (
    <div className="replay-logs">
      <CallTable
        label="Calls not recorded at sync"
        empty="No replay misses"
        calls={data.misses}
        repeats={false}
      />
      <CallTable
        label="Calls made more often than recorded"
        empty="No repeated calls"
        calls={data.repeats}
        repeats
      />
      {data.truncated && (
        <div role="status">The logs are longer than the app reads: only the start is shown.</div>
      )}
    </div>
  )
}

function CallTable(props: { label: string; empty: string; calls: ReplayCall[]; repeats: boolean }) {
  return (
    <section aria-label={props.label}>
      <h3>{props.label}</h3>
      {props.calls.length === 0 ? (
        <div style={{ padding: '1rem', background: '#f5f5f5', borderRadius: '4px' }}>
          {props.empty}
        </div>
      ) : (
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
              <th style={{ padding: '0.5rem' }}>CLI</th>
              <th style={{ padding: '0.5rem' }}>Arguments</th>
              {props.repeats && <th style={{ padding: '0.5rem' }}>Replayed</th>}
            </tr>
          </thead>
          <tbody>
            {props.calls.map((call, idx) => (
              <tr key={idx} style={{ borderBottom: '1px solid #eee' }}>
                <td style={{ padding: '0.5rem', fontFamily: 'monospace' }}>{call.cli}</td>
                <td style={{ padding: '0.5rem', fontFamily: 'monospace', fontSize: '0.875rem' }}>
                  {call.argv.length > 0 ? call.argv.join(' ') : '-'}
                </td>
                {props.repeats && (
                  <td style={{ padding: '0.5rem' }}>
                    {call.call !== undefined && call.replayed !== undefined
                      ? `call ${call.call + 1} got recording ${call.replayed + 1}`
                      : '-'}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  )
}
