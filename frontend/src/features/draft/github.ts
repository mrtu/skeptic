import { linesText } from '../refs/label'
import { pullUrl } from '../../ui'
import { byFileAndLine, codeSpan, eventLabel, type DraftComment, type ReviewDraft } from './model'

/**
 * Posting by hand (UX §5, N2): the text the user copies and the GitHub pages they open. Nothing here writes to GitHub
 * or calls any origin but the app's.
 */

/** Lowercase hex SHA-256 of a string's UTF-8 bytes, through the browser's own `crypto.subtle`. */
export async function sha256Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text))
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('')
}

/**
 * GitHub's anchor for a line in a PR's files view: `diff-<sha256 of the path>R<line>` on the head side, `L` on the
 * base side, `R12-R14` for a range.
 */
export async function lineAnchor(comment: Pick<DraftComment, 'path' | 'side' | 'lines'>) {
  const side = comment.side === 'BASE' ? 'L' : 'R'
  const { start, end } = comment.lines
  const range = end > start ? `${side}${start}-${side}${end}` : `${side}${start}`
  return `diff-${await sha256Hex(comment.path)}${range}`
}

/** `{githubUrl}/pull/{n}/files#diff-…R12`, or undefined without a configured `https` URL. */
export async function lineUrl(
  githubUrl: string | undefined,
  pr: number,
  comment: Pick<DraftComment, 'path' | 'side' | 'lines'>,
): Promise<string | undefined> {
  const files = pullUrl(githubUrl, pr, true)
  return files ? `${files}#${await lineAnchor(comment)}` : undefined
}

/** The heading a comment carries in "Copy all as one comment". */
export function commentHeading(comment: DraftComment): string {
  const side = comment.side === 'BASE' ? ' (base)' : ''
  return `**${codeSpan(`${comment.path}:${linesText(comment.lines)}`)}**${side}`
}

/** The text "Copy all as one comment" adds around the parts: the headings, each a paragraph of its own. */
export function allAsOneHeadings(draft: ReviewDraft): string {
  return byFileAndLine(draft.comments)
    .flatMap(([, comments]) => comments.map(commentHeading))
    .join('\n\n')
}

/**
 * The whole review as one comment, for users who prefer a single review body: the summary, then each line comment
 * under its `path:line` heading, by file and line.
 */
export function allAsOneComment(draft: ReviewDraft): string {
  const parts: string[] = []
  if (draft.body.trim()) parts.push(draft.body.trim())
  for (const [, comments] of byFileAndLine(draft.comments)) {
    for (const comment of comments) {
      parts.push(`${commentHeading(comment)}\n\n${comment.body.trim()}`)
    }
  }
  return parts.join('\n\n---\n\n')
}

/** A one-line reminder of what to choose in GitHub's "Review changes" box. */
export function eventReminder(draft: ReviewDraft): string {
  return `Choose “${eventLabel(draft.event)}” in GitHub’s Review changes box`
}

/** Copies text, plain text only. Rejects when the browser refuses. */
export async function copyText(text: string): Promise<void> {
  if (!navigator.clipboard?.writeText) throw new Error('This browser gives no clipboard access')
  await navigator.clipboard.writeText(text)
}
