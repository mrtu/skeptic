import { Badge, Icon, OriginMark, RelativeTime, SeverityBadge, SkepticMark } from '../../../ui'
import { revealBidi, SafeMarkdown } from '../../review/markdown'
import type { ZoneItem } from '../model/zones'
import type { Finding, Hint, ReviewThread } from '../types'
import { useDiffActions } from './DiffActions'

// Every string from the review file, the agent or GitHub is untrusted. Markdown goes through
// SafeMarkdown, everything else is a plain text node with its bidi controls shown. Nothing here sets HTML.

export const HINT_LABELS: Record<Hint['kind'], string> = {
  INTENT: 'Intent',
  RISK: 'Risk',
  QUESTION: 'Question',
  USE_CASE: 'Use case',
  TEST_GAP: 'Test gap',
}

export const STATUS_WORDS: Record<Finding['status'], string> = {
  DRAFT: 'draft',
  OPEN: 'open',
  FIXED: 'fixed',
  NOT_RELEVANT: 'not relevant',
  VOIDED: 'voided',
  REGRESSED: 'regressed',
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
      return <HintZone id={item.id} hint={item.hint} />
    case 'thread':
      return <ThreadZone id={item.id} thread={item.thread} />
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
      data-zone={item.id}
      // Focus in the zone selects the finding in the right pane, without moving the diff (P9)
      onFocus={() => {
        if (!selected) openFinding(finding.key, 'diff')
      }}
    >
      <div className="diff-zone-head">
        <OriginMark
          origin={finding.origin}
          edited={finding.pendingEdits.length > 0}
          size={14}
          tooltip={false}
        />
        <SeverityBadge severity={finding.severity} />
        {finding.fileId && <span className="diff-zone-id">{revealBidi(finding.fileId)}</span>}
        <button
          type="button"
          className="diff-zone-title"
          onClick={() => openFinding(finding.key, 'diff')}
          aria-pressed={selected}
        >
          {revealBidi(finding.title)}
        </button>
        <span className="diff-zone-status">{STATUS_WORDS[finding.status]}</span>
        {anchor.role === 'RELATED' && <Badge className="diff-zone-tag">related</Badge>}
        {anchor.drifted && (
          <Badge
            tone="severe"
            className="diff-zone-tag drifted"
            tooltip="The anchored lines changed since the review: this may no longer be the right place"
          >
            drifted
          </Badge>
        )}
      </div>
      {finding.body && (
        <details className="diff-zone-body" open={selected || undefined}>
          <summary>Details</summary>
          <SafeMarkdown>{finding.body}</SafeMarkdown>
        </details>
      )}
    </div>
  )
}

function HintZone({ id, hint }: { id: string; hint: Hint }) {
  return (
    <div className={`diff-zone diff-zone-hint diff-zone-hint-${hint.state}`} data-zone={id}>
      <div className="diff-zone-head">
        <SkepticMark size={14} tooltip={false} />
        <span className="diff-zone-kind">Hint · {HINT_LABELS[hint.kind] ?? hint.kind}</span>
      </div>
      <SafeMarkdown>{hint.text}</SafeMarkdown>
    </div>
  )
}

function ThreadZone({ id, thread }: { id: string; thread: ReviewThread }) {
  const comments = (
    <ol className="diff-zone-comments">
      {thread.comments.map((comment, index) => (
        <li key={index}>
          <div className="diff-zone-author">
            <Icon name="person" size={12} />
            <span className="diff-zone-author-name">{revealBidi(comment.author)}</span>
            {comment.createdAt && (
              <>
                {' · '}
                <RelativeTime date={comment.createdAt} />
              </>
            )}
          </div>
          {/* GitHub's own Markdown: its raw HTML (a bot's comment and picture) is dropped, never shown as markup */}
          <SafeMarkdown html="drop">{comment.body}</SafeMarkdown>
        </li>
      ))}
    </ol>
  )
  return (
    <div
      className={`diff-zone diff-zone-thread${thread.resolved ? ' resolved' : ''}`}
      data-zone={id}
    >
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
            <Icon name="comment-discussion" size={14} />
            <span className="diff-zone-kind">GitHub thread</span>
          </div>
          {comments}
        </>
      )}
    </div>
  )
}
