import type { Parser, PartialParse, Tree } from '@lezer/common'
import { highlightTree, tagHighlighter, tags as t } from '@lezer/highlight'
import type { LineTokens, Token } from './types'

/**
 * Lezer's highlight tags to the diff's token classes, which `highlight.css` colours from GitHub's palette in both
 * themes. A tag with no class here stays plain. The more specific tags come first in effect: `tagHighlighter` picks
 * the most specific match whatever the order.
 */
export const highlighter = tagHighlighter([
  { tag: t.comment, class: 'tok-comment' },
  {
    tag: [t.keyword, t.modifier, t.operatorKeyword, t.standard(t.typeName)],
    class: 'tok-keyword',
  },
  {
    tag: [t.string, t.special(t.string), t.character, t.docString, t.attributeValue],
    class: 'tok-string',
  },
  { tag: t.regexp, class: 'tok-regexp' },
  {
    tag: [
      t.number,
      t.bool,
      t.null,
      t.atom,
      t.self,
      t.unit,
      t.escape,
      t.annotation,
      t.constant(t.variableName),
      t.constant(t.propertyName),
      t.attributeName,
    ],
    class: 'tok-constant',
  },
  {
    tag: [
      t.function(t.variableName),
      t.function(t.propertyName),
      t.function(t.definition(t.variableName)),
    ],
    class: 'tok-function',
  },
  { tag: [t.typeName, t.className, t.definition(t.className), t.namespace], class: 'tok-type' },
  { tag: [t.tagName, t.definition(t.propertyName)], class: 'tok-tag' },
  { tag: t.heading, class: 'tok-heading' },
  { tag: t.emphasis, class: 'tok-emphasis' },
  { tag: t.strong, class: 'tok-strong' },
  { tag: [t.link, t.url], class: 'tok-link' },
  { tag: t.invalid, class: 'tok-invalid' },
])

/** A tokenizing run, done a slice at a time: `step` works until the clock passes `until`, true once finished. */
export interface Job {
  step(until: number, now: () => number): boolean
  readonly lines: Map<number, LineTokens>
}

/** The offset where each line starts, the line after the last one ending the text. */
function lineStarts(text: string): number[] {
  const starts = [0]
  for (let at = text.indexOf('\n'); at >= 0; at = text.indexOf('\n', at + 1)) starts.push(at + 1)
  return starts
}

/** The index of the line holding `offset`. */
function lineAt(starts: readonly number[], offset: number): number {
  let low = 0
  let high = starts.length - 1
  while (low < high) {
    const mid = (low + high + 1) >> 1
    if (starts[mid] <= offset) low = mid
    else high = mid - 1
  }
  return low
}

/**
 * Parses `text`, whose first line is number `firstLine`, and collects the runs of the lines in `ranges` (first and
 * last line numbers, inclusive). The parse and each range's highlighting run in slices, so a large file never holds
 * the main thread longer than a slice.
 */
export function tokenize(
  parser: Parser,
  text: string,
  ranges: readonly (readonly [number, number])[],
  firstLine = 1,
): Job {
  const starts = lineStarts(text)
  const lineEnd = (index: number) => {
    const end = index + 1 < starts.length ? starts[index + 1] - 1 : text.length
    return end > starts[index] && text[end - 1] === '\r' ? end - 1 : end
  }
  const lines = new Map<number, LineTokens>()
  let parse: PartialParse | undefined = parser.startParse(text)
  let tree: Tree | undefined
  let next = 0

  function collect(first: number, last: number) {
    const from = Math.max(0, first - firstLine)
    const to = Math.min(starts.length - 1, last - firstLine)
    if (from > to) return
    const runs = new Map<number, Token[]>()
    for (let index = from; index <= to; index++) runs.set(index, [])
    highlightTree(
      tree!,
      highlighter,
      (start, end, className) => {
        // A run may span lines (a block comment, a text block): each line gets its part
        for (let index = lineAt(starts, start); index <= to && starts[index] < end; index++) {
          const line = runs.get(index)
          if (!line) continue
          const lineStart = starts[index]
          const a = Math.max(start, lineStart) - lineStart
          const b = Math.min(end, lineEnd(index)) - lineStart
          if (b > a) line.push([a, b, className])
        }
      },
      starts[from],
      lineEnd(to),
    )
    for (const [index, tokens] of runs) {
      lines.set(index + firstLine, { text: text.slice(starts[index], lineEnd(index)), tokens })
    }
  }

  return {
    lines,
    step(until, now) {
      while (!tree) {
        const done = parse!.advance()
        if (done) {
          tree = done
          parse = undefined
        } else if (now() >= until) return false
      }
      while (next < ranges.length) {
        const [first, last] = ranges[next++]
        collect(first, last)
        if (next < ranges.length && now() >= until) return false
      }
      return true
    },
  }
}
