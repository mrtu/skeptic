import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'

interface CanaryResultsPanelProps {
  jobId: string
}

export function CanaryResultsPanel({ jobId }: CanaryResultsPanelProps) {
  const { data, isLoading } = useQuery({
    queryKey: ['canary', jobId],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}/canary', {
        params: { path: { id: jobId } },
      })
      if (error) throw new Error('Failed to load canary results')
      return data
    },
  })

  if (isLoading) {
    return <div>Loading canary results...</div>
  }

  if (!data) {
    return <div>No canary data available</div>
  }

  return (
    <div>
      <div style={{ marginBottom: '1rem' }}>
        <span style={{ fontWeight: 'bold', marginRight: '0.5rem' }}>Verdict:</span>
        <span
          style={{
            background:
              data.verdict === 'pass' ? '#28a745' : data.verdict === 'fail' ? '#dc3545' : '#ffc107',
            color: 'white',
            padding: '0.25rem 0.5rem',
            borderRadius: '4px',
            fontSize: '0.875rem',
            fontWeight: 'bold',
            textTransform: 'uppercase',
          }}
        >
          {data.verdict}
        </span>
      </div>

      {data.attempts && data.attempts.length > 0 ? (
        <div>
          <h3>Connection Attempts</h3>
          <table style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead>
              <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
                <th style={{ padding: '0.5rem' }}>Timestamp</th>
                <th style={{ padding: '0.5rem' }}>During Tool Call</th>
                <th style={{ padding: '0.5rem' }}>Source</th>
              </tr>
            </thead>
            <tbody>
              {data.attempts.map((attempt, idx) => (
                <tr key={idx} style={{ borderBottom: '1px solid #eee' }}>
                  <td style={{ padding: '0.5rem', fontSize: '0.875rem' }}>
                    {new Date(attempt.timestamp).toLocaleString()}
                  </td>
                  <td style={{ padding: '0.5rem' }}>
                    {attempt.duringToolCall ? (
                      <span
                        style={{
                          background: '#dc3545',
                          color: 'white',
                          padding: '0.25rem 0.5rem',
                          borderRadius: '4px',
                          fontSize: '0.75rem',
                          fontWeight: 'bold',
                        }}
                      >
                        YES
                      </span>
                    ) : (
                      <span
                        style={{
                          background: '#6c757d',
                          color: 'white',
                          padding: '0.25rem 0.5rem',
                          borderRadius: '4px',
                          fontSize: '0.75rem',
                          fontWeight: 'bold',
                        }}
                      >
                        NO
                      </span>
                    )}
                  </td>
                  <td style={{ padding: '0.5rem', fontFamily: 'monospace', fontSize: '0.875rem' }}>
                    {attempt.source}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <div style={{ padding: '1rem', background: '#f5f5f5', borderRadius: '4px' }}>
          No connection attempts detected
        </div>
      )}
    </div>
  )
}
