import type { Hunk } from '../types'
import { sideEnd, sideStart } from './hunks'

export interface TextPair {
  original: string
  modified: string
}

/**
 * Both sides of a file rebuilt from its hunks alone, for when the full file cannot be fetched. Every
 * known line sits at its real line number and the unknown lines are blank, so line numbers, anchors
 * and the editor's collapsed unchanged regions still line up.
 */
export function textFromHunks(hunks: readonly Hunk[]): TextPair {
  const base: string[] = []
  const head: string[] = []
  for (const hunk of hunks) {
    for (const line of hunk.lines) {
      if (line.kind !== 'ADDED' && line.baseLine !== undefined) base[line.baseLine - 1] = line.text
      if (line.kind !== 'REMOVED' && line.headLine !== undefined)
        head[line.headLine - 1] = line.text
    }
  }
  return { original: join(base), modified: join(head) }
}

function join(lines: (string | undefined)[]): string {
  return Array.from(lines, (line) => line ?? '').join('\n')
}

/**
 * The head line under which something anchored to `baseLine` shows when only the head side is
 * visible (the unified editor). Removed lines map to the head line before them, so 0 means "above
 * the first line".
 */
export function baseToHeadLine(hunks: readonly Hunk[], baseLine: number): number {
  let delta = 0
  for (const hunk of hunks) {
    const baseStart = sideStart(hunk.baseStart, hunk.baseCount)
    const baseEnd = sideEnd(hunk.baseStart, hunk.baseCount)
    if (baseLine < baseStart) break
    if (baseLine < baseEnd) {
      let lastHead = sideStart(hunk.headStart, hunk.headCount) - 1
      for (const line of hunk.lines) {
        if (line.baseLine === baseLine && line.kind !== 'ADDED') {
          return line.kind === 'CONTEXT' && line.headLine !== undefined ? line.headLine : lastHead
        }
        if (line.kind !== 'REMOVED' && line.headLine !== undefined) lastHead = line.headLine
      }
      return lastHead
    }
    delta = sideEnd(hunk.headStart, hunk.headCount) - baseEnd
  }
  return Math.max(0, baseLine + delta)
}
