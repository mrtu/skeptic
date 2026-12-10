import { useEffect, useState } from 'react'
import {
  Badge,
  Button,
  ExternalLink,
  IconButton,
  OriginMark,
  Tooltip,
  type BadgeTone,
} from '../../ui'
import { revealBidi } from '../review/markdown'
import { MarkdownField, type FieldMode } from './editor/MarkdownEditor'
import { lineUrl } from './github'
import { lineLabel, type DraftComment } from './model'

export interface CommentCardProps {
  pr: number
  comment: DraftComment
  /** The draft is for an older head: the anchor state and the move are shown. */
  outdated: boolean
  githubUrl?: string
  /** Items the pre-post check flags in this comment. */
  flagged: number
  onBody: (body: string) => void
  onPosted: (posted: boolean) => void
  onDelete: () => void
  onIntoSummary: () => void
  onCopy: () => void
  onJump?: () => void
  onSave: () => void
  /** Who the comment reads as, when not its stored origin: a comment made from a finding stays the agent's until edited. */
  shownOrigin?: DraftComment['origin']
}

const ANCHOR: Record<
  NonNullable<DraftComment['anchorState']>,
  { tone: BadgeTone; label: string; tip: string }
> = {
  UNCHANGED: {
    tone: 'neutral',
    label: 'unchanged',
    tip: 'Its lines are the same at the latest head',
  },
  MOVED: { tone: 'accent', label: 'moved', tip: 'Its lines moved at the latest head' },
  CODE_CHANGED: {
    tone: 'attention',
    label: 'code changed',
    tip: 'The code at its lines changed at the latest head: read it again',
  },
  LOST: {
    tone: 'danger',
    label: 'lines gone',
    tip: 'Its lines are gone at the latest head: put it in the summary or delete it',
  },
  NO_ANCHOR: { tone: 'neutral', label: 'no anchor', tip: 'It has no lines to follow' },
}

/**
 * One line comment (UX §5): where it goes, who wrote it, its text with Write and Preview, and how to post it by hand.
 * The path is untrusted text.
 */
export function CommentCard({
  pr,
  comment,
  outdated,
  githubUrl,
  flagged,
  onBody,
  onPosted,
  onDelete,
  onIntoSummary,
  onCopy,
  onJump,
  onSave,
  shownOrigin,
}: CommentCardProps) {
  const [mode, setMode] = useState<FieldMode>('preview')
  // On an outdated draft, GitHub's files view shows the latest head: its lines are where the comment goes
  const target =
    outdated && comment.latestLines ? { ...comment, lines: comment.latestLines } : comment
  const [href, setHref] = useState<string>()
  useEffect(() => {
    let live = true
    void lineUrl(githubUrl, pr, target).then((url) => live && setHref(url))
    return () => {
      live = false
    }
  }, [githubUrl, pr, target.path, target.side, target.lines.start, target.lines.end])
  const anchor = outdated && comment.anchorState ? ANCHOR[comment.anchorState] : undefined
  const moved =
    outdated &&
    comment.latestLines &&
    (comment.latestLines.start !== comment.lines.start ||
      comment.latestLines.end !== comment.lines.end)
  const lines = `${comment.side === 'BASE' ? 'L' : ''}${lineLabel(comment.lines)}`
  const name = `${comment.path}:${lineLabel(comment.lines)}`
  return (
    <li
      className="draft-comment"
      data-posted={comment.posted || undefined}
      data-anchor={outdated ? comment.anchorState : undefined}
      aria-label={`Comment on ${revealBidi(name)}`}
    >
      <div className="draft-comment-head">
        <OriginMark origin={shownOrigin ?? comment.origin} size={14} />
        <Tooltip content={onJump ? `Show ${name} in the diff` : name}>
          <button
            type="button"
            className="draft-comment-where"
            onClick={onJump}
            aria-disabled={!onJump || undefined}
            aria-label={`Line ${lines}${comment.side === 'BASE' ? ' (base)' : ''}: show in the diff`}
          >
            <span className="draft-comment-line">{lines}</span>
            {comment.side === 'BASE' && <span className="draft-comment-side">base</span>}
          </button>
        </Tooltip>
        {anchor && (
          <Badge tone={anchor.tone} tooltip={anchor.tip}>
            {anchor.label}
          </Badge>
        )}
        {moved && comment.latestLines && (
          <span className="draft-comment-move">→ {lineLabel(comment.latestLines)}</span>
        )}
        {flagged > 0 && (
          <Badge tone="attention" tooltip="The pre-post check flags this comment">
            {flagged} to check
          </Badge>
        )}
        <span className="draft-spacer" />
        <label className="draft-posted">
          <input
            type="checkbox"
            checked={comment.posted}
            onChange={(e) => onPosted(e.target.checked)}
          />
          Posted
        </label>
        <IconButton size="sm" icon="copy" label={`Copy the comment on ${name}`} onClick={onCopy} />
        {href && (
          <ExternalLink
            href={href}
            className="draft-open-line"
            icon
            tooltip={`Open ${name} on GitHub`}
          >
            <span className="sk-visually-hidden">Open {name} on GitHub</span>
          </ExternalLink>
        )}
        <IconButton
          size="sm"
          icon="trash"
          label={`Delete the comment on ${name}`}
          onClick={onDelete}
        />
      </div>
      {outdated && comment.anchorState === 'LOST' && (
        <div className="draft-comment-lost" role="status">
          Its lines are gone at the latest head. Moving the draft needs it placed elsewhere.
          <Button size="sm" onClick={onIntoSummary}>
            Move into the summary
          </Button>
        </div>
      )}
      <MarkdownField
        label={`Comment on ${name}`}
        value={comment.body}
        onChange={onBody}
        onSave={onSave}
        mode={mode}
        onMode={setMode}
        emptyPreview="An empty comment: GitHub will not take it"
      />
    </li>
  )
}
