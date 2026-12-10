import { useId, useState, type FormEvent } from 'react'
import type { components } from '../../api/schema'
import { Button, SeverityBadge } from '../../ui'
import { revealBidi } from '../review/markdown'
import { MarkdownField } from './editor/MarkdownEditor'
import { newCommentId, type DraftComment, type Side } from './model'

type Finding = components['schemas']['Finding']
type ChangedFile = components['schemas']['ChangedFile']

export interface AddCommentProps {
  /** The PR's changed files at the draft's head: a comment's path must be one of them. */
  files: readonly ChangedFile[]
  /** Open findings with no comment in the draft, offered as line comments. */
  findings: readonly Finding[]
  onAdd: (comment: DraftComment) => void
  onCancel: () => void
}

/** A finding as a line comment: at its primary head anchor, its title and text. */
export function commentFromFinding(finding: Finding): DraftComment | undefined {
  const anchor =
    finding.anchors.find((a) => a.role === 'PRIMARY' && a.side === 'HEAD') ??
    finding.anchors.find((a) => a.side === 'HEAD')
  if (!anchor) return undefined
  const text = finding.body?.trim()
  return {
    id: newCommentId(),
    finding: finding.key,
    path: anchor.path,
    side: anchor.side,
    lines: anchor.lines,
    body: text ? `**${finding.title}**\n\n${text}` : `**${finding.title}**`,
    origin: 'HUMAN',
    posted: false,
  }
}

/**
 * Who a comment reads as (UX §1.5): one made from a finding with one click holds only the agent's words, so it keeps
 * the agent's mark while its text is the finding's, and reads "edited by you" once changed. The app stores such a
 * comment as the user's (`HUMAN`), so this is worked out from the finding each time.
 */
export function shownOrigin(
  comment: DraftComment,
  findings: readonly Finding[],
): DraftComment['origin'] {
  if (comment.origin !== 'HUMAN' || comment.finding === undefined) return comment.origin
  const finding = findings.find((f) => f.key === comment.finding)
  const generated = finding ? commentFromFinding(finding) : undefined
  if (!generated) return comment.origin
  return generated.body === comment.body ? 'AGENT' : 'EDITED'
}

/**
 * Adds a line comment (UX §5): free-standing at a path and lines, or from a finding the draft keeps in the summary
 * ("any finding can be ticked to become a line comment", the L2 decision).
 */
export function AddComment({ files, findings, onAdd, onCancel }: AddCommentProps) {
  const ids = useId()
  const [path, setPath] = useState(files[0]?.path ?? '')
  const [side, setSide] = useState<Side>('HEAD')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')
  const [body, setBody] = useState('')
  const from = Number(start)
  const to = end.trim() === '' ? from : Number(end)
  const valid =
    path !== '' &&
    Number.isSafeInteger(from) &&
    from >= 1 &&
    Number.isSafeInteger(to) &&
    to >= from &&
    body.trim() !== ''

  const submit = (event?: FormEvent) => {
    event?.preventDefault()
    if (!valid) return
    onAdd({
      id: newCommentId(),
      path,
      side,
      lines: { start: from, end: to },
      body,
      origin: 'HUMAN',
      posted: false,
    })
  }

  return (
    <div className="draft-add">
      {findings.length > 0 && (
        <section className="draft-add-findings" aria-label="Findings in the summary">
          <h4 className="draft-subtitle">From a finding in the summary</h4>
          <ul className="draft-add-list">
            {findings.map((finding) => {
              const comment = commentFromFinding(finding)
              return (
                <li key={finding.key}>
                  <SeverityBadge severity={finding.severity} />
                  <span className="draft-add-title">{revealBidi(finding.title)}</span>
                  <Button
                    size="sm"
                    icon="plus"
                    disabled={!comment}
                    onClick={() => comment && onAdd(comment)}
                    aria-label={`Make "${finding.title}" a line comment`}
                  >
                    Line comment
                  </Button>
                </li>
              )
            })}
          </ul>
        </section>
      )}
      <form className="draft-add-form" onSubmit={submit} aria-label="New line comment">
        <h4 className="draft-subtitle">A new comment</h4>
        <div className="draft-add-where">
          <label htmlFor={`${ids}-path`}>File</label>
          <select id={`${ids}-path`} value={path} onChange={(e) => setPath(e.target.value)}>
            {files.map((f) => (
              <option key={f.path} value={f.path}>
                {revealBidi(f.path)}
              </option>
            ))}
          </select>
          <label htmlFor={`${ids}-side`}>Side</label>
          <select id={`${ids}-side`} value={side} onChange={(e) => setSide(e.target.value as Side)}>
            <option value="HEAD">Head (new)</option>
            <option value="BASE">Base (old)</option>
          </select>
          <label htmlFor={`${ids}-start`}>Lines</label>
          <input
            id={`${ids}-start`}
            className="draft-line-input"
            inputMode="numeric"
            placeholder="12"
            value={start}
            onChange={(e) => setStart(e.target.value.replace(/\D/g, ''))}
          />
          <span aria-hidden="true">-</span>
          <input
            aria-label="Last line"
            className="draft-line-input"
            inputMode="numeric"
            placeholder="optional"
            value={end}
            onChange={(e) => setEnd(e.target.value.replace(/\D/g, ''))}
          />
        </div>
        <MarkdownField
          label="New comment"
          value={body}
          onChange={setBody}
          onSave={() => submit()}
          placeholder="What should the author know about these lines?"
        />
        <div className="draft-add-actions">
          <Button type="submit" variant="primary" size="sm" disabled={!valid}>
            Add comment
          </Button>
          <Button size="sm" onClick={onCancel}>
            Cancel
          </Button>
        </div>
      </form>
    </div>
  )
}
