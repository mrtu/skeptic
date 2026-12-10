import { SafeMarkdown } from '../../review/markdown'
import type { ZoneItem } from '../model/zones'
import type { Hint, ReviewThread } from '../types'
import { useDiffActions } from './DiffActions'

// Every string from the review file, the agent or GitHub is untrusted. Markdown goes through
// SafeMarkdown, everything else is a plain text node. Nothing here sets HTML.

const HINT_LABELS: Record<Hint['kind'], string> = {
  INTENT: 'Intent',
  RISK: 'Risk',
  QUESTION: 'Question',
  USE_CASE: 'Use case',
  TEST_GAP: 'Test gap',
}

export function ZoneList({ items }: { items: readonly ZoneItem[] }) {
  return (
    <div className="diff-zones">
      {items.map((item) => (
        <ZoneCard key={item.id} item={item} />
      ))}
    </div>
  )
}

function ZoneCard({ item }: { item: ZoneItem }) {
  switch (item.kind) {
    case 'finding':
      return <FindingZone item={item} />
    case 'hint':
      return <HintZone hint={item.hint} />
    case 'thread':
      return <ThreadZone thread={item.thread} />
  }
}

function FindingZone({ item }: { item: Extract<ZoneItem, { kind: 'finding' }> }) {
  const { openFinding, selectedFindingKey } = useDiffActions()
  const { finding, anchor } = item
  const selected = selectedFindingKey === finding.key
  const severity = finding.severity.toLowerCase()
  return (
    <div
      className={`diff-zone diff-zone-finding diff-zone-${severity}${selected ? ' selected' : ''}`}
      data-finding-key={finding.key}
    >
      <div className="diff-zone-head">
        <span className={`severity severity-${severity}`}>{finding.severity}</span>
        {finding.fileId && <span className="diff-zone-id">{finding.fileId}</span>}
        <button
          type="button"
          className="diff-zone-title"
          onClick={() => openFinding(finding.key)}
          aria-pressed={selected}
        >
          {finding.title}
        </button>
        <span className="diff-zone-status">{finding.status}</span>
        {anchor.role === 'RELATED' && <span className="diff-zone-tag">related</span>}
        {anchor.drifted && <span className="diff-zone-tag drifted">drifted</span>}
      </div>
      {finding.body && (
        <details className="diff-zone-body">
          <summary>Details</summary>
          <SafeMarkdown>{finding.body}</SafeMarkdown>
        </details>
      )}
    </div>
  )
}

function HintZone({ hint }: { hint: Hint }) {
  return (
    <div className={`diff-zone diff-zone-hint diff-zone-hint-${hint.state}`}>
      <div className="diff-zone-head">
        <span className="diff-zone-kind">Hint · {HINT_LABELS[hint.kind] ?? hint.kind}</span>
      </div>
      <SafeMarkdown>{hint.text}</SafeMarkdown>
    </div>
  )
}

function ThreadZone({ thread }: { thread: ReviewThread }) {
  const comments = (
    <ol className="diff-zone-comments">
      {thread.comments.map((comment, index) => (
        <li key={index}>
          <div className="diff-zone-author">
            {comment.author}
            {comment.createdAt && <time dateTime={comment.createdAt}> · {comment.createdAt}</time>}
          </div>
          {/* GitHub's own Markdown: its raw HTML (a bot's comment and picture) is dropped, never shown as markup */}
          <SafeMarkdown html="drop">{comment.body}</SafeMarkdown>
        </li>
      ))}
    </ol>
  )
  return (
    <div className={`diff-zone diff-zone-thread${thread.resolved ? ' resolved' : ''}`}>
      {thread.resolved ? (
        <details>
          <summary>
            Resolved thread · {thread.comments.length}{' '}
            {thread.comments.length === 1 ? 'comment' : 'comments'}
          </summary>
          {comments}
        </details>
      ) : (
        <>
          <div className="diff-zone-head">
            <span className="diff-zone-kind">GitHub thread</span>
          </div>
          {comments}
        </>
      )}
    </div>
  )
}
