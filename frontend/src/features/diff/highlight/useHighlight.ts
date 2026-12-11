import { useEffect, useState } from 'react'
import type { Hunk } from '../types'
import { highlightFile } from './highlightFile'
import { languageOf } from './languages'
import type { Highlight, HighlightSource } from './types'

const OFF: Highlight = { status: 'off' }
const PENDING: Highlight = { status: 'pending' }

/**
 * The colours of a light diff's lines, once `active` (the table is in or near view). Until they arrive, and for a
 * language the diff does not colour, the lines show plain: nothing waits for them.
 */
export function useHighlight(
  hunks: readonly Hunk[],
  source: HighlightSource | undefined,
  active: boolean,
): Highlight {
  const [result, setResult] = useState<{ hunks: readonly Hunk[]; key: string; value: Highlight }>()
  const language = source ? languageOf(source.path) : undefined
  const key = source
    ? [source.path, source.basePath, source.change, source.head, source.mergeBase].join('\n')
    : ''
  useEffect(() => {
    if (!active || !source || !language) return
    let live = true
    void highlightFile(hunks, source).then((value) => {
      if (live) setResult({ hunks, key, value })
    })
    return () => {
      live = false
    }
    // The source is read through its key: a new object with the same fields is the same file
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, hunks, key, language])
  if (!source || !language) return OFF
  return result && result.hunks === hunks && result.key === key ? result.value : PENDING
}
