import { SafeMarkdown } from '../markdown'

interface ReviewFileProps {
  raw: string
  metadata?: {
    pr?: number
    reviewedAt?: string
    verdict?: string
  }
  /** The file's path on disk, from the app. */
  path?: string
}

/** The review file as the agent wrote it, through the sanitiser. Its metadata is untrusted text. */
export function ReviewFile({ raw, metadata, path }: ReviewFileProps) {
  return (
    <div className="review-file">
      {(metadata || path) && (
        <dl className="review-metadata">
          {path && (
            <>
              <dt>File</dt>
              <dd>
                <code>{path}</code>
              </dd>
            </>
          )}
          {metadata?.reviewedAt && (
            <>
              <dt>Reviewed at</dt>
              <dd>
                <code>{metadata.reviewedAt}</code>
              </dd>
            </>
          )}
          {metadata?.verdict && (
            <>
              <dt>Verdict</dt>
              <dd className="verdict">{metadata.verdict}</dd>
            </>
          )}
        </dl>
      )}
      <div className="review-content">
        <SafeMarkdown>{raw}</SafeMarkdown>
      </div>
    </div>
  )
}
