import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import { Badge, formatAbsolute } from '../../ui'

/** The canary's verdict and attempts. `null` when the app serves no canary results for the job. */
export function useCanary(jobId: string) {
  return useQuery({
    queryKey: ['canary', jobId],
    queryFn: async () => {
      const { data, error, response } = await apiClient.GET('/api/jobs/{id}/canary', {
        params: { path: { id: jobId } },
      })
      if (response.status === 404) return null
      if (error || !data) throw new Error('Could not load the canary results')
      return data
    },
  })
}

const VERDICTS = {
  pass: { tone: 'success', label: 'Pass', meaning: 'No connection left the sandbox' },
  fail: {
    tone: 'danger',
    label: 'Fail',
    meaning: 'A connection left the sandbox during a tool call',
  },
  pending: { tone: 'neutral', label: 'Pending', meaning: 'The canary has not been read yet' },
} as const

/** The sandbox canary (DESIGN §7.6): connection attempts it saw, and its verdict. Sources are text. */
export function CanaryResultsPanel({ jobId }: { jobId: string }) {
  const { data, isLoading, error } = useCanary(jobId)

  if (isLoading) return <p className="sk-loading">Loading canary results...</p>
  if (error) return <p role="alert">{error.message}</p>
  if (!data) return <p className="sk-muted">No canary results for this job.</p>

  const verdict = VERDICTS[data.verdict]
  return (
    <div className="sk-panel-stack">
      <p>
        Verdict{' '}
        <Badge tone={verdict.tone} tooltip={verdict.meaning}>
          {verdict.label}
        </Badge>
      </p>
      {data.attempts.length > 0 ? (
        <table className="sk-table">
          <thead>
            <tr>
              <th scope="col">When</th>
              <th scope="col">During a tool call</th>
              <th scope="col">Source</th>
            </tr>
          </thead>
          <tbody>
            {data.attempts.map((attempt, idx) => (
              <tr key={idx}>
                <td className="sk-num">{formatAbsolute(attempt.timestamp)}</td>
                <td>
                  {attempt.duringToolCall ? (
                    <Badge tone="danger">Yes</Badge>
                  ) : (
                    <Badge tone="neutral">No</Badge>
                  )}
                </td>
                <td className="sk-cell-code">{attempt.source}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <p className="sk-muted">No connection attempts detected</p>
      )}
    </div>
  )
}
