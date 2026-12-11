import { shortSymbol } from '../code/symbols'
import { revealInvisible } from '../review/markdown/text'
import type { CodeRef, LineRange } from './codeRef'

/** `201` or `201-212`. */
export function linesText(lines: LineRange): string {
  return lines.start === lines.end ? `${lines.start}` : `${lines.start}-${lines.end}`
}

function fileName(path: string): string {
  return path.slice(path.lastIndexOf('/') + 1)
}

export interface LabelOptions {
  /** The full path, not only the file name. */
  full?: boolean
}

/**
 * The one label of a code reference (§2.5), every invisible character shown as a marker: `ExperimentService.java:201-212`
 * for lines, the file name for a file, `ExperimentService#save` for a symbol, `Service#save → Dao#save` for an edge. The
 * text form is never shown.
 */
export function refLabel(ref: CodeRef, options: LabelOptions = {}): string {
  let label: string
  if (ref.symbol !== undefined && ref.callee !== undefined && !ref.path) {
    label = `${shortSymbol(ref.symbol)} → ${shortSymbol(ref.callee)}`
  } else if (ref.symbol !== undefined && !ref.path) {
    label = shortSymbol(ref.symbol)
  } else {
    const path = options.full ? ref.path! : fileName(ref.path!)
    label = ref.lines ? `${path}:${linesText(ref.lines)}` : path
  }
  return revealInvisible(label)
}

/** The full place: path and lines, or the symbol id, every invisible character shown. */
export function refPlace(ref: CodeRef): string {
  const parts: string[] = []
  if (ref.path !== undefined) {
    parts.push(ref.lines ? `${ref.path}:${linesText(ref.lines)}` : ref.path)
  }
  if (ref.symbol !== undefined) {
    parts.push(ref.callee !== undefined ? `${ref.symbol} → ${ref.callee}` : ref.symbol)
  }
  return revealInvisible(parts.join('\n'))
}

/** `head at c0ffee0` or `base at ba5e000`. */
export function refCommit(ref: CodeRef): string {
  return `${ref.side === 'HEAD' ? 'head' : 'base'} at ${ref.commit.slice(0, 7)}`
}
