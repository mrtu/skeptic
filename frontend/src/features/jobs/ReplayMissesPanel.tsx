import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'

interface ReplayMissesPanelProps {
  jobId: string
}

export function ReplayMissesPanel({ jobId }: ReplayMissesPanelProps) {
  const { data, isLoading } = useQuery({
    queryKey: ['replay-misses', jobId],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}/replay-misses', {
        params: { path: { id: jobId } },
      })
      if (error) throw new Error('Failed to load replay misses')
      return data
    },
  })

  if (isLoading) {
    return <div>Loading replay misses...</div>
  }

  if (!data || !data.misses || data.misses.length === 0) {
    return (
      <div style={{ padding: '1rem', background: '#f5f5f5', borderRadius: '4px' }}>
        No replay misses
      </div>
    )
  }

  return (
    <div>
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead>
          <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
            <th style={{ padding: '0.5rem' }}>CLI</th>
            <th style={{ padding: '0.5rem' }}>Arguments</th>
          </tr>
        </thead>
        <tbody>
          {data.misses.map((miss, idx) => (
            <tr key={idx} style={{ borderBottom: '1px solid #eee' }}>
              <td style={{ padding: '0.5rem', fontFamily: 'monospace' }}>{miss.cli}</td>
              <td style={{ padding: '0.5rem', fontFamily: 'monospace', fontSize: '0.875rem' }}>
                {miss.argv && miss.argv.length > 0 ? miss.argv.join(' ') : '-'}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
