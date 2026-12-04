import { createFileRoute } from '@tanstack/react-router'
import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { apiClient } from '../api/client'
import { FindingsList, FindingPanel, ReviewFile } from '../features/review/components'

export const Route = createFileRoute('/prs/$number')({
  component: PrReviewPage,
})

function PrReviewPage() {
  const { number } = Route.useParams()
  const prNumber = Number(number)
  const [selectedFindingKey, setSelectedFindingKey] = useState<string | undefined>()

  // Fetch PR detail
  const { data: pr, isLoading: prLoading } = useQuery({
    queryKey: ['pr', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', {
        params: { path: { n: prNumber } },
      })
      return data
    },
  })

  // Fetch review file
  const { data: reviewFile, isLoading: reviewLoading } = useQuery({
    queryKey: ['reviewFile', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/review-file', {
        params: { path: { n: prNumber } },
      })
      return data
    },
    enabled: !!pr,
  })

  // Fetch findings
  const { data: findings = [] } = useQuery({
    queryKey: ['findings', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/findings', {
        params: { path: { n: prNumber } },
      })
      return data || []
    },
    enabled: !!pr,
  })

  const selectedFinding = findings.find((f) => f.key === selectedFindingKey)

  if (prLoading) {
    return <div>Loading PR...</div>
  }

  if (!pr) {
    return <div>PR not found</div>
  }

  return (
    <div className="pr-review-page">
      <header className="pr-header">
        <h1>
          PR #{pr.number}: {pr.title}
        </h1>
        <div className="pr-meta">
          <span>Author: {pr.author}</span>
          <span>State: {pr.state}</span>
          <span>Review state: {pr.reviewState}</span>
        </div>
      </header>

      <div className="pr-summary">
        {pr.body && (
          <div className="pr-body">
            <h2>Description</h2>
            <p>{pr.body}</p>
          </div>
        )}

        {pr.findingCounts && Object.keys(pr.findingCounts).length > 0 && (
          <div className="finding-counts">
            <h3>Finding Summary</h3>
            {Object.entries(pr.findingCounts).map(([severity, count]) => (
              <span key={severity} className="count-badge">
                {severity}: {count}
              </span>
            ))}
          </div>
        )}
      </div>

      <div className="pr-content">
        <div className="main-column">
          {reviewLoading && <div>Loading review...</div>}
          {reviewFile && <ReviewFile raw={reviewFile.raw} metadata={reviewFile.metadata} />}

          <div className="findings-section">
            <FindingsList
              findings={findings}
              selectedKey={selectedFindingKey}
              onSelectFinding={setSelectedFindingKey}
            />
          </div>
        </div>

        {selectedFinding && (
          <div className="side-panel">
            <FindingPanel finding={selectedFinding} />
          </div>
        )}
      </div>
    </div>
  )
}
