import type { ReactNode } from 'react'
import type { LineTokens } from './types'

/**
 * A line's text with its runs as `<span class="tok-*">`. The text only ever becomes text nodes, in the spans or
 * between them, so it reads and copies as the plain line. Runs that do not fit the text (a file that changed under
 * the diff) leave the line plain.
 */
export function CodeText({ text, line }: { text: string; line?: LineTokens }): ReactNode {
  if (!line || line.tokens.length === 0 || line.text !== text.replace(/\r$/, '')) return text
  const parts: ReactNode[] = []
  let at = 0
  for (const [from, to, className] of line.tokens) {
    if (from < at || to > text.length) return text
    if (from > at) parts.push(text.slice(at, from))
    parts.push(
      <span key={from} className={className}>
        {text.slice(from, to)}
      </span>,
    )
    at = to
  }
  if (at < text.length) parts.push(text.slice(at))
  return parts
}
