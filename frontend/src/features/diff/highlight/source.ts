import { apiClient } from '../../../api/client'

/** A file at a commit as the highlighter reads it: its text, or that it is too large to colour. */
export type SourceText = { kind: 'text'; text: string } | { kind: 'large' }

/** The bound past which a file is not coloured: 512 KiB or 20,000 lines (UX-14). */
export const MAX_SOURCE_BYTES = 512 * 1024
export const MAX_SOURCE_LINES = 20_000

/** Whether a text is past the bound, counted in UTF-8 bytes as the server stores it. */
export function tooLarge(text: string): boolean {
  if (text.length > MAX_SOURCE_BYTES) return true
  if (
    text.length * 3 > MAX_SOURCE_BYTES &&
    new TextEncoder().encode(text).length > MAX_SOURCE_BYTES
  )
    return true
  let lines = 1
  for (let at = text.indexOf('\n'); at >= 0; at = text.indexOf('\n', at + 1)) {
    if (++lines > MAX_SOURCE_LINES) return true
  }
  return false
}

/**
 * The file at a commit from `/api/code/{sha}/file`, the endpoint the focused editor reads. Nothing when it cannot be
 * read (binary, missing, an error): the caller then parses the hunks' lines alone. The text is untrusted and only
 * ever reaches the page as text nodes.
 */
export async function readSource(sha: string, path: string): Promise<SourceText | undefined> {
  const { data, error } = await apiClient.GET('/api/code/{sha}/file', {
    params: { path: { sha }, query: { path } },
  })
  if (error || !data || data.binary) return undefined
  if (data.tooLarge) return { kind: 'large' }
  if (data.content === undefined) return undefined
  return tooLarge(data.content) ? { kind: 'large' } : { kind: 'text', text: data.content }
}
