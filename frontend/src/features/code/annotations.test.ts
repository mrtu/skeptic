// A PR's annotations on one file of the code screen (REF-5): by line at the PR's head or merge-base, none elsewhere
import { describe, expect, it } from 'vitest'
import { annotation, linesTarget, symbolTarget, TEST_HEAD, TEST_OLD } from '../annotations/testing'
import type { AnnotationPage } from '../annotations'
import { codeAnnotations } from './annotations'

const PATH = 'mod/src/A.java'
const BASE = 'c'.repeat(40)

const page = (items: AnnotationPage['items']): AnnotationPage => ({
  pr: 7,
  head: TEST_HEAD,
  mergeBase: BASE,
  items,
  sources: [],
  cut: {},
})

const note = annotation({
  kind: 'graph-note',
  id: 'n',
  targets: [symbolTarget('a.A#m()', { path: PATH, start: 10, end: 20 })],
})
const signal = annotation({ kind: 'signal', id: 's', targets: [linesTarget(PATH, 'HEAD', 20)] })
const baseFinding = annotation({
  kind: 'finding',
  id: 'f',
  targets: [linesTarget(PATH, 'BASE', 4, 5, { commit: BASE })],
})
const elsewhere = annotation({
  kind: 'hint',
  id: 'h',
  targets: [linesTarget('other.java', 'HEAD', 1)],
})
const lost = annotation({
  kind: 'finding',
  id: 'gone',
  targets: [
    {
      ...linesTarget(PATH, 'HEAD', 3, 3, { commit: TEST_OLD }),
      resolved: { state: 'LOST', inDiff: false, reason: 'lines gone' },
    },
  ],
})
const whole = annotation({
  kind: 'signal',
  id: 'w',
  targets: [
    {
      ref: { text: `skeptic:${TEST_HEAD}:h:${PATH}`, commit: TEST_HEAD, side: 'HEAD', path: PATH },
      role: 'PRIMARY',
      resolved: {
        state: 'CURRENT',
        at: { text: `skeptic:${TEST_HEAD}:h:${PATH}`, commit: TEST_HEAD, side: 'HEAD', path: PATH },
        inDiff: false,
      },
    },
  ],
})

describe('codeAnnotations', () => {
  it("places the head side's targets under their last line at the PR's head: zones by kind, every one a mark", () => {
    const placed = codeAnnotations(page([note, signal, baseFinding, elsewhere]), PATH, TEST_HEAD)
    expect(placed.side).toBe('HEAD')
    // The graph note is a zone (and a mark), the signal a mark only (Q7), both under line 20
    expect(placed.zones.map((z) => [z.line, z.items.map((i) => i.annotation.id)])).toEqual([
      [20, ['graph-note:n']],
    ])
    expect(placed.marks.map((z) => [z.line, z.items.map((i) => i.annotation.id)])).toEqual([
      [20, ['graph-note:n', 'signal:s']],
    ])
    expect(placed.count).toBe(2)
  })

  it("places the base side's at the merge-base, and nothing of the head's", () => {
    const placed = codeAnnotations(page([note, signal, baseFinding, lost, whole]), PATH, BASE)
    expect(placed.side).toBe('BASE')
    expect(placed.zones.map((z) => z.line)).toEqual([5])
    expect(placed.marks.map((z) => z.items.map((i) => i.annotation.id))).toEqual([['finding:f']])
    expect(placed.lost).toEqual([])
    expect(placed.file).toEqual([])
    expect(placed.count).toBe(1)
  })

  it('lists lost and whole-file targets at the head, and counts each annotation once', () => {
    const placed = codeAnnotations(page([lost, whole, note]), PATH, TEST_HEAD)
    expect(placed.lost.map((i) => i.annotation.id)).toEqual(['finding:gone'])
    expect(placed.file.map((i) => i.annotation.id)).toEqual(['signal:w'])
    expect(placed.count).toBe(3)
  })

  it('places nothing at a commit that is neither, nor without a page, nor on another file', () => {
    expect(codeAnnotations(page([note]), PATH, 'e'.repeat(40))).toMatchObject({
      side: undefined,
      zones: [],
      marks: [],
      count: 0,
    })
    expect(codeAnnotations(undefined, PATH, TEST_HEAD).count).toBe(0)
    expect(codeAnnotations(page([note]), 'x.java', TEST_HEAD)).toMatchObject({
      side: 'HEAD',
      count: 0,
    })
  })
})
