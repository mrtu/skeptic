import type { DiffLine, Hunk } from '../types'
import { sideEnd, sideStart } from './hunks'
import { slotsOf } from './zones'

/** Context lines kept on each side of a collapsed run of unchanged lines. */
export const CONTEXT_KEEP = 3
/** Runs no longer than this stay expanded: hiding a couple of lines saves nothing. */
const MIN_HIDDEN = 4

export type Row =
  | { type: 'hunk'; key: string; header: string; hiddenBefore: number }
  | { type: 'line'; key: string; line: DiffLine; slots: string[] }
  | { type: 'collapsed'; key: string; count: number }

export type SplitRow =
  | Extract<Row, { type: 'hunk' | 'collapsed' }>
  | { type: 'pair'; key: string; left?: DiffLine; right?: DiffLine; slots: string[] }

function range(start: number, count: number): string {
  return count === 1 ? `${start}` : `${start},${count}`
}

export function hunkHeader(hunk: Hunk): string {
  const header = `@@ -${range(hunk.baseStart, hunk.baseCount)} +${range(hunk.headStart, hunk.headCount)} @@`
  return hunk.section ? `${header} ${hunk.section}` : header
}

/**
 * Unchanged lines between the previous hunk (or the top of the file) and this one. Unchanged lines
 * after the last hunk are unknown without the file, so they are not counted.
 */
function hiddenBefore(hunks: readonly Hunk[], index: number): number {
  const hunk = hunks[index]
  if (index === 0) return Math.max(0, sideStart(hunk.baseStart, hunk.baseCount) - 1)
  const previous = hunks[index - 1]
  return Math.max(
    0,
    sideStart(hunk.headStart, hunk.headCount) - sideEnd(previous.headStart, previous.headCount),
  )
}

/**
 * Display rows for the unified view. Long runs of context lines inside a hunk collapse to one row,
 * keeping {@link CONTEXT_KEEP} lines around the changes, unless the run's key is in `expanded`.
 * A line that carries a zone is never hidden.
 */
export function unifiedRows(
  hunks: readonly Hunk[],
  occupied: ReadonlySet<string>,
  expanded: ReadonlySet<string>,
): Row[] {
  const rows: Row[] = []
  hunks.forEach((hunk, h) => {
    rows.push({
      type: 'hunk',
      key: `h${h}`,
      header: hunkHeader(hunk),
      hiddenBefore: hiddenBefore(hunks, h),
    })
    const lines = hunk.lines
    const pinned = lines.map(
      (line) => line.kind !== 'CONTEXT' || slotsOf(line).some((slot) => occupied.has(slot)),
    )
    let i = 0
    while (i < lines.length) {
      if (pinned[i]) {
        rows.push(lineRow(h, i, lines[i]))
        i++
        continue
      }
      let end = i
      while (end < lines.length && !pinned[end]) end++
      // A run [i, end) of plain context. Keep lines next to changes, hide the middle.
      const keepBefore = i === 0 ? 0 : CONTEXT_KEEP
      const keepAfter = end === lines.length ? 0 : CONTEXT_KEEP
      const hidden = end - i - keepBefore - keepAfter
      const key = `h${h}c${i}`
      if (hidden < MIN_HIDDEN || expanded.has(key)) {
        for (let j = i; j < end; j++) rows.push(lineRow(h, j, lines[j]))
      } else {
        for (let j = i; j < i + keepBefore; j++) rows.push(lineRow(h, j, lines[j]))
        rows.push({ type: 'collapsed', key, count: hidden })
        for (let j = end - keepAfter; j < end; j++) rows.push(lineRow(h, j, lines[j]))
      }
      i = end
    }
  })
  return rows
}

function lineRow(hunk: number, index: number, line: DiffLine): Row {
  return { type: 'line', key: `h${hunk}l${index}`, line, slots: slotsOf(line) }
}

/**
 * Pairs unified rows for the split view: a block of removed lines sits beside the block of added
 * lines that follows it, line by line, and context lines sit on both sides.
 */
export function splitRows(rows: readonly Row[]): SplitRow[] {
  const out: SplitRow[] = []
  let i = 0
  while (i < rows.length) {
    const row = rows[i]
    if (row.type !== 'line') {
      out.push(row)
      i++
      continue
    }
    if (row.line.kind === 'CONTEXT') {
      out.push({ type: 'pair', key: row.key, left: row.line, right: row.line, slots: row.slots })
      i++
      continue
    }
    const removed: Extract<Row, { type: 'line' }>[] = []
    const added: Extract<Row, { type: 'line' }>[] = []
    while (i < rows.length) {
      const next = rows[i]
      if (next.type !== 'line' || next.line.kind !== 'REMOVED') break
      removed.push(next)
      i++
    }
    while (i < rows.length) {
      const next = rows[i]
      if (next.type !== 'line' || next.line.kind !== 'ADDED') break
      added.push(next)
      i++
    }
    for (let k = 0; k < Math.max(removed.length, added.length); k++) {
      const left = removed[k]
      const right = added[k]
      out.push({
        type: 'pair',
        key: (left ?? right).key,
        left: left?.line,
        right: right?.line,
        slots: [...(left?.slots ?? []), ...(right?.slots ?? [])],
      })
    }
  }
  return out
}
