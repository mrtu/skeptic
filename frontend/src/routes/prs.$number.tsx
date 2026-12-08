import { createFileRoute } from '@tanstack/react-router'
import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { apiClient } from '../api/client'
import { DiffWorkspace } from '../features/diff'
import { FindingsList, FindingPanel, ReviewFile } from '../features/review/components'

export const Route = createFileRoute('/prs/$number')({
  beforeLoad: async () => {
    // The workspace mocks are not in the shared handler list yet (see mocks/diff.ts)
    if (import.meta.env.VITE_USE_MOCK === '1') {
      const { installDiffMocks } = await import('../mocks/diff')
      await installDiffMocks()
    }
  },
  component: PrReviewPage,
})

function PrReviewPage() {
  const { number } = Route.useParams()
  const prNumber = Number(number)
  const [selectedFindingKey, setSelectedFindingKey] = useState<string | undefined>()

  const { data: pr, isLoading: prLoading } = useQuery({
    queryKey: ['pr', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', {
        params: { path: { n: prNumber } },
      })
      return data ?? null
    },
  })

  const { data: reviewFile } = useQuery({
    queryKey: ['reviewFile', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/review-file', {
        params: { path: { n: prNumber } },
      })
      return data ?? null
    },
    enabled: !!pr,
  })

  const { data: findings = [] } = useQuery({
    queryKey: ['findings', prNumber],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/findings', {
        params: { path: { n: prNumber } },
      })
      if (error || !data) throw new Error('Could not load the findings')
      return data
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

  const head = pr.head ?? pr.heads[0]?.head
  const mergeBase = pr.heads.find((h) => h.head === head)?.mergeBase ?? pr.mergeBase

  return (
    <div className="pr-review-page">
      <header className="pr-header">
        <h1>
          PR #{pr.number}: {pr.title}
        </h1>
        <div className="pr-meta">
          <span>Author: {pr.author}</span> · <span>State: {pr.state}</span> ·{' '}
          <span>Review state: {pr.reviewState}</span>
          {pr.findingCounts &&
            Object.entries(pr.findingCounts).map(([severity, count]) => (
              <span key={severity} className="count-badge">
                {' '}
                · {severity}: {count}
              </span>
            ))}
        </div>
        {pr.body && <p className="pr-body">{pr.body}</p>}
      </header>

      {reviewFile && (
        <details className="pr-review-file">
          <summary>Review file</summary>
          <ReviewFile raw={reviewFile.raw} metadata={reviewFile.metadata} />
        </details>
      )}

      <div className={`pr-content${selectedFinding ? ' with-panel' : ''}`}>
        <DiffWorkspace
          pr={prNumber}
          head={head}
          mergeBase={mergeBase}
          selectedFindingKey={selectedFindingKey}
          onOpenFinding={setSelectedFindingKey}
          sidebar={
            <FindingsList
              findings={findings}
              selectedKey={selectedFindingKey}
              onSelectFinding={setSelectedFindingKey}
            />
          }
        />

        {selectedFinding && (
          <aside className="side-panel" aria-label="Finding">
            <button type="button" onClick={() => setSelectedFindingKey(undefined)}>
              Close
            </button>
            <FindingPanel finding={selectedFinding} />
          </aside>
        )}
      </div>
    </div>
  )
}
