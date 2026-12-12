import { useEffect, useRef } from 'react'
import type { Cursor } from './model'

/** The centre pane: the diff, or a file the PR does not change opened read-only. */
const CENTRE = '.ws-pane-centre'

/** What in the diff acts on a click of its own: links, buttons, and the annotation zones under the lines. */
const ACTS_ITSELF = 'a[href], button, .diff-zone, .light-diff-zone'

function lineNumber(cell: Element | null | undefined): number | undefined {
  const text = cell?.textContent?.trim() ?? ''
  if (!/^\d{1,8}$/.test(text)) return undefined
  return Number(text)
}

/**
 * The place in the centre pane an event happened at: a line of the stacked diff (its head line, or its base line for
 * a removed one), or the cursor line of a focused editor (Monaco marks it `active-line-number`, on the modified side
 * for the head). The path is the file card's, or the unchanged file's.
 */
export function cursorAt(target: EventTarget | null, unchangedPath?: string): Cursor | undefined {
  if (!(target instanceof Element) || !target.closest(CENTRE)) return undefined
  const card = target.closest<HTMLElement>('[data-path]')
  const path = card?.dataset.path ?? (target.closest('.unchanged-file') ? unchangedPath : undefined)
  if (!path) return undefined
  const row = target.closest('tr.light-diff-line')
  if (row) {
    const cells = [...row.children]
    const numbers = cells.filter((c) => c.matches('td.ln'))
    // A unified row starts with its base and head numbers side by side. A split row has a base half and a head
    // half, each with its number: the half clicked
    const split = numbers.length === 2 && cells.indexOf(numbers[1]) > 1
    const cell = target.closest('td')
    if (split && cell) {
      const head = cells.indexOf(cell) >= cells.indexOf(numbers[1])
      const line = lineNumber(numbers[head ? 1 : 0])
      return line ? { path, line, side: head ? 'HEAD' : 'BASE' } : undefined
    }
    const head = lineNumber(numbers[1])
    if (head) return { path, line: head, side: 'HEAD' }
    const base = lineNumber(numbers[0])
    return base ? { path, line: base, side: 'BASE' } : undefined
  }
  const editor = target.closest('.monaco-editor')
  if (editor) {
    const line = lineNumber(editor.querySelector('.active-line-number'))
    if (!line) return undefined
    const base = editor.closest('.original') !== null
    return { path, line, side: base ? 'BASE' : 'HEAD' }
  }
  return undefined
}

/**
 * Follows the cursor in the diff and the code (§7, three-way sync): a click on a line, or a key that moves the
 * editor's cursor, reports where it is. The workspace keeps its cursor to itself, so this listens on the document.
 */
export function useDiffCursor(onCursor: (cursor: Cursor) => void, unchangedPath?: string) {
  const latest = useRef(onCursor)
  useEffect(() => {
    latest.current = onCursor
  })
  useEffect(() => {
    let last = ''
    const handle = (event: Event) => {
      // A click on a zone, a link or a button acts itself (it may open a finding): it is no move of the cursor
      if (
        event.type === 'click' &&
        event.target instanceof Element &&
        event.target.closest(ACTS_ITSELF)
      ) {
        return
      }
      // After the editor has moved its cursor
      queueMicrotask(() => {
        const cursor = cursorAt(event.target, unchangedPath)
        if (!cursor) return
        const key = `${cursor.path}:${cursor.side}:${cursor.line}`
        if (event.type === 'keyup' && key === last) return
        last = key
        latest.current(cursor)
      })
    }
    document.addEventListener('click', handle, true)
    document.addEventListener('keyup', handle, true)
    return () => {
      document.removeEventListener('click', handle, true)
      document.removeEventListener('keyup', handle, true)
    }
  }, [unchangedPath])
}
