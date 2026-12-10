import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'

type ReplayCall = components['schemas']['ReplayCall']

/** The replay logs of a job, shared by the panel and the section's count. */
export function useReplayMisses(jobId: string) {
  return useQuery({
    queryKey: ['replay-misses', jobId],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}/replay-misses', {
        params: { path: { id: jobId } },
      })
      if (error || !data) throw new Error('Could not load the replay logs')
      return data
    },
  })
}

interface ReplayMissesPanelProps {
  jobId: string
}

/**
 * The replay shim's logs of a run (X4-2): calls sync did not record, and calls made more often than recorded,
 * which replayed the last recorded answer, so the agent may have read stale data. The agent can write these
 * logs, so every value is a text node.
 */
export function ReplayMissesPanel({ jobId }: ReplayMissesPanelProps) {
  const { data, isLoading, error } = useReplayMisses(jobId)

  if (isLoading) return <p className="sk-loading">Loading replay logs...</p>
  if (error || !data) return <p role="alert">Could not load the replay logs</p>

  return (
    <div className="sk-panel-stack">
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
        <p role="status" className="sk-trace-note">
          The logs are longer than the app reads: only the start is shown.
        </p>
      )}
    </div>
  )
}

function CallTable(props: { label: string; empty: string; calls: ReplayCall[]; repeats: boolean }) {
  return (
    <section aria-label={props.label}>
      <h3>{props.label}</h3>
      {props.calls.length === 0 ? (
        <p className="sk-muted">{props.empty}</p>
      ) : (
        <table className="sk-table">
          <thead>
            <tr>
              <th scope="col">CLI</th>
              <th scope="col">Arguments</th>
              {props.repeats && <th scope="col">Replayed</th>}
            </tr>
          </thead>
          <tbody>
            {props.calls.map((call, idx) => (
              <tr key={idx}>
                <td>
                  <code>{call.cli}</code>
                </td>
                <td className="sk-cell-code">{call.argv.length > 0 ? call.argv.join(' ') : '-'}</td>
                {props.repeats && (
                  <td>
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
