import { useState } from 'react'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'

type NewJob = components['schemas']['NewJob']

export function QueueScreen() {
  const [prInput, setPrInput] = useState('')
  const [prInputError, setPrInputError] = useState<string | null>(null)
  const queryClient = useQueryClient()

  const { data: prs, isLoading } = useQuery({
    queryKey: ['prs'],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/prs')
      if (error) throw new Error('Failed to load PRs')
      return data || []
    },
  })

  const startReviewMutation = useMutation({
    mutationFn: async ({ pr, effort }: { pr: number; effort?: string }) => {
      const { data, error } = await apiClient.POST('/api/jobs', {
        body: {
          type: 'REVIEW',
          pr,
          params: effort ? { effort } : {},
        } as NewJob,
      })
      if (error) throw new Error('Failed to start review')
      return data
    },
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['prs'] })
      queryClient.invalidateQueries({ queryKey: ['jobs'] })
    },
  })

  const parsePrInput = (input: string): number | null => {
    const trimmed = input.trim()

    // Check if it's just a number
    if (/^\d+$/.test(trimmed)) {
      return Number(trimmed)
    }

    // Check if it's a GitHub URL
    const urlPattern = /^https:\/\/github\.com\/netspringio\/netspring\/pull\/(\d+)/
    const match = trimmed.match(urlPattern)
    if (match) {
      return Number(match[1])
    }

    return null
  }

  const handleOpen = () => {
    setPrInputError(null)
    const prNumber = parsePrInput(prInput)

    if (!prNumber) {
      setPrInputError('Please enter a PR number or valid GitHub URL')
      return
    }

    // Navigate to PR detail
    window.location.href = `/prs/${prNumber}`
  }

  const handleStartReview = (pr: number, effort: string) => {
    startReviewMutation.mutate({ pr, effort })
  }

  return (
    <div style={{ padding: '1rem' }}>
      <h1>PR Queue</h1>

      <div style={{ marginBottom: '2rem', maxWidth: '600px' }}>
        <div style={{ display: 'flex', gap: '0.5rem', marginBottom: '0.5rem' }}>
          <input
            type="text"
            value={prInput}
            onChange={(e) => setPrInput(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') handleOpen()
            }}
            placeholder="PR number or GitHub URL"
            style={{
              flex: 1,
              padding: '0.5rem',
              border: '1px solid #ccc',
              borderRadius: '4px',
            }}
          />
          <button
            onClick={handleOpen}
            style={{
              padding: '0.5rem 1rem',
              background: '#007bff',
              color: 'white',
              border: 'none',
              borderRadius: '4px',
              cursor: 'pointer',
            }}
          >
            Open
          </button>
        </div>
        {prInputError && <div style={{ color: 'red', fontSize: '0.875rem' }}>{prInputError}</div>}
      </div>

      {isLoading ? (
        <div>Loading...</div>
      ) : !prs || prs.length === 0 ? (
        <div>No PRs found</div>
      ) : (
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
              <th style={{ padding: '0.5rem' }}>PR</th>
              <th style={{ padding: '0.5rem' }}>Title</th>
              <th style={{ padding: '0.5rem' }}>Author</th>
              <th style={{ padding: '0.5rem' }}>Head</th>
              <th style={{ padding: '0.5rem' }}>Review State</th>
              <th style={{ padding: '0.5rem' }}>Findings</th>
              <th style={{ padding: '0.5rem' }}>Actions</th>
            </tr>
          </thead>
          <tbody>
            {prs.map((pr) => (
              <tr key={pr.number} style={{ borderBottom: '1px solid #eee' }}>
                <td style={{ padding: '0.5rem' }}>
                  <Link to="/prs/$number" params={{ number: String(pr.number) }}>
                    #{pr.number}
                  </Link>
                </td>
                <td style={{ padding: '0.5rem' }}>{pr.title}</td>
                <td style={{ padding: '0.5rem' }}>{pr.author}</td>
                <td style={{ padding: '0.5rem', fontFamily: 'monospace', fontSize: '0.875rem' }}>
                  {pr.head ? pr.head.substring(0, 7) : '-'}
                </td>
                <td style={{ padding: '0.5rem' }}>
                  <ReviewStateBadge state={pr.reviewState} />
                </td>
                <td style={{ padding: '0.5rem' }}>
                  <FindingCounts counts={pr.findingCounts} />
                </td>
                <td style={{ padding: '0.5rem' }}>
                  <select
                    onChange={(e) => {
                      if (e.target.value) {
                        handleStartReview(pr.number, e.target.value)
                        e.target.value = ''
                      }
                    }}
                    style={{ padding: '0.25rem 0.5rem', fontSize: '0.875rem' }}
                    defaultValue=""
                  >
                    <option value="">Start review...</option>
                    <option value="medium">Medium effort</option>
                    <option value="high">High effort</option>
                    <option value="xhigh">Extra high effort</option>
                  </select>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}

function ReviewStateBadge({ state }: { state: string }) {
  const styles: Record<string, React.CSSProperties> = {
    reviewed: { background: '#28a745', color: 'white' },
    running: { background: '#ffc107', color: 'black' },
    behind: { background: '#17a2b8', color: 'white' },
    'needs-attention': { background: '#dc3545', color: 'white' },
    none: { background: '#6c757d', color: 'white' },
  }

  const style = styles[state] || styles.none

  return (
    <span
      style={{
        ...style,
        padding: '0.25rem 0.5rem',
        borderRadius: '4px',
        fontSize: '0.75rem',
        fontWeight: 'bold',
        textTransform: 'uppercase',
      }}
    >
      {state}
    </span>
  )
}

function FindingCounts({ counts }: { counts?: Record<string, number> }) {
  if (!counts || Object.keys(counts).length === 0) {
    return <span style={{ color: '#6c757d' }}>-</span>
  }

  const severityOrder = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']
  const severityColors: Record<string, string> = {
    BLOCKER: '#dc3545',
    WARNING: '#ffc107',
    SUGGESTION: '#17a2b8',
    NIT: '#6c757d',
  }

  return (
    <span style={{ display: 'flex', gap: '0.5rem' }}>
      {severityOrder.map((severity) => {
        const count = counts[severity]
        if (!count) return null
        return (
          <span
            key={severity}
            style={{
              color: severityColors[severity],
              fontWeight: 'bold',
              fontSize: '0.875rem',
            }}
            title={severity}
          >
            {severity.charAt(0)}
            {count}
          </span>
        )
      })}
    </span>
  )
}
