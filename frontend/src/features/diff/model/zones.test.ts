import { describe, expect, it } from 'vitest'
import { annotationsByPath, DEFAULT_FILTER, parseFilter } from '../../annotations'
import { annotation, linesTarget } from '../../annotations/testing'
import type { Annotation } from '../../annotations'
import type { Hunk, Severity } from '../types'
import { placeZones, slotKey, type ZoneItem } from './zones'

// Base 10-12 and head 10-13: context 10, removed 11, added 11 and 12, context 12/13
const hunk: Hunk = {
  baseStart: 10,
  baseCount: 3,
  headStart: 10,
  headCount: 4,
  lines: [
    { kind: 'CONTEXT', baseLine: 10, headLine: 10, text: 'a' },
    { kind: 'REMOVED', baseLine: 11, text: 'b' },
    { kind: 'ADDED', headLine: 11, text: 'c' },
    { kind: 'ADDED', headLine: 12, text: 'd' },
    { kind: 'CONTEXT', baseLine: 12, headLine: 13, text: 'e' },
  ],
}

const ids = (items: ZoneItem[] | undefined) => (items ?? []).map((item) => item.id)

function finding(
  id: string,
  severity: Severity,
  start: number,
  end = start,
  side: 'HEAD' | 'BASE' = 'HEAD',
) {
  return annotation({
    kind: 'finding',
    id,
    severity,
    targets: [linesTarget('a.java', side, start, end)],
  })
}

function place(items: Annotation[], filter = DEFAULT_FILTER) {
  return placeZones([hunk], annotationsByPath(items, filter).get('a.java')!)
}

describe('placeZones', () => {
  it('puts an item under the last line of its range that the diff shows', () => {
    const placed = place([finding('F1', 'WARNING', 11, 20)])
    expect([...placed.bySlot.keys()]).toEqual([slotKey('HEAD', 13)])
    expect([...placed.marks.keys()]).toEqual([slotKey('HEAD', 13)])
    expect(placed.unplaced).toEqual([])
  })

  it('uses the side of the target', () => {
    const placed = place([finding('B', 'WARNING', 11, 11, 'BASE'), finding('H', 'WARNING', 11)])
    expect(ids(placed.bySlot.get('BASE:11'))).toEqual(['finding:B:0'])
    expect(ids(placed.bySlot.get('HEAD:11'))).toEqual(['finding:H:0'])
  })

  it('does not place a base target on a line only the head has', () => {
    const placed = place([finding('X', 'NIT', 13, 13, 'BASE')])
    expect(placed.bySlot.size).toBe(0)
    expect(ids(placed.unplaced)).toEqual(['finding:X:0'])
  })

  it('keeps zones outside the diff as unplaced, and drops gutter marks outside it', () => {
    const placed = place([
      finding('F', 'NIT', 100, 102),
      annotation({ kind: 'github-thread', id: 't', targets: [linesTarget('a.java', 'HEAD', 9)] }),
      annotation({ kind: 'signal', id: 's', targets: [linesTarget('a.java', 'HEAD', 9)] }),
    ])
    expect(ids(placed.unplaced)).toEqual(['finding:F:0', 'thread:t'])
    expect(placed.marks.size).toBe(0)
  })

  it('orders a slot by kind, then by severity', () => {
    const placed = place([
      finding('nit', 'NIT', 12),
      finding('blocker', 'BLOCKER', 12),
      annotation({ kind: 'github-thread', id: 't', targets: [linesTarget('a.java', 'HEAD', 12)] }),
      annotation({ kind: 'hint', id: 'h', targets: [linesTarget('a.java', 'HEAD', 12)] }),
      finding('warning', 'WARNING', 12),
    ])
    expect(ids(placed.bySlot.get('HEAD:12'))).toEqual([
      'finding:blocker:0',
      'finding:warning:0',
      'finding:nit:0',
      'hint:h',
      'thread:t',
    ])
  })

  it('gives gutter kinds a mark and no zone, and zones a mark as well (Q7)', () => {
    const signal = annotation({
      kind: 'signal',
      id: 's',
      targets: [linesTarget('a.java', 'HEAD', 12)],
    })
    const placed = place([finding('F', 'WARNING', 12), signal])
    expect(ids(placed.bySlot.get('HEAD:12'))).toEqual(['finding:F:0'])
    expect(ids(placed.marks.get('HEAD:12'))).toEqual(['finding:F:0', 'signal:s:0'])
    // Through the filter, the signal is a zone too
    const zoned = place([finding('F', 'WARNING', 12), signal], parseFilter('signal:zone'))
    expect(ids(zoned.bySlot.get('HEAD:12'))).toEqual(['finding:F:0', 'signal:s:0'])
  })

  it('puts a moved target at its new lines and a lost one in the lost list (Q3)', () => {
    const moved = annotation({
      kind: 'finding',
      id: 'moved',
      targets: [
        linesTarget('a.java', 'HEAD', 2, 3, {
          commit: 'c'.repeat(40),
          resolved: {
            state: 'MOVED',
            at: linesTarget('a.java', 'HEAD', 11, 12).ref,
            reason: 'Moved from :2 at ccccccc',
          },
        }),
      ],
    })
    const lost = annotation({
      kind: 'finding',
      id: 'lost',
      targets: [
        linesTarget('a.java', 'HEAD', 40, 41, {
          resolved: { state: 'LOST', at: undefined, inDiff: false, reason: 'Gone' },
        }),
      ],
    })
    const placed = place([moved, lost])
    expect(ids(placed.bySlot.get('HEAD:12'))).toEqual(['finding:moved:0'])
    expect(ids(placed.lost)).toEqual(['finding:lost:0'])
    expect(ids(placed.unplaced)).toEqual([])
  })
})
