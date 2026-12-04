import { SafeMarkdown } from '../markdown'

interface ReviewFileProps {
  raw: string
  metadata?: {
    pr?: number
    reviewedAt?: string
    verdict?: string
  }
}

export function ReviewFile({ raw, metadata }: ReviewFileProps) {
  return (
    <div className="review-file">
      <div className="review-header">
        <h2>Review</h2>
        {metadata && (
          <div className="review-metadata">
            {metadata.pr && <span>PR #{metadata.pr}</span>}
            {metadata.reviewedAt && <span>Reviewed at {metadata.reviewedAt}</span>}
            {metadata.verdict && <span className="verdict">{metadata.verdict}</span>}
          </div>
        )}
      </div>
      <div className="review-content">
        <SafeMarkdown>{raw}</SafeMarkdown>
      </div>
    </div>
  )
}
