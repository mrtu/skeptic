import { describe, expect, it } from 'vitest'
import type { Anchor, Finding, Hint, Hunk, ReviewThread, Severity } from '../types'
import { findingSummaryByPath, placeZones, slotKey, targetsForPath, type ZoneItem } from './zones'

const SHA = 'a'.repeat(40)

function anchor(path: string, side: Anchor['side'], start: number, end = start): Anchor {
  return { commit: SHA, path, side, lines: { start, end }, role: 'PRIMARY', derived: false }
}

function finding(key: string, severity: Severity, anchors: Anchor[]): Finding {
  return {
    key,
    pr: 1,
    severity,
    title: key,
    introduced: 'INTRODUCED',
    origin: 'FILE',
    status: 'OPEN',
    anchors,
    flow: [],
    pendingEdits: [],
  }
}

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

describe('targetsForPath', () => {
  it('collects finding anchors, anchored hints and threads for one path only', () => {
    const findings = [
      finding('F1', 'WARNING', [anchor('a.java', 'HEAD', 3, 5), anchor('b.java', 'HEAD', 1)]),
    ]
    const hints: Hint[] = [
      { id: 'h1', kind: 'RISK', text: 'x', state: 'new', anchor: anchor('a.java', 'BASE', 7) },
      { id: 'h2', kind: 'RISK', text: 'no anchor', state: 'new' },
      { id: 'h3', kind: 'RISK', text: 'other', state: 'new', anchor: anchor('b.java', 'HEAD', 2) },
    ]
    const threads: ReviewThread[] = [
      { id: 't1', path: 'a.java', line: 9, resolved: false, comments: [] },
      { id: 't2', path: 'a.java', line: 4, side: 'BASE', resolved: false, comments: [] },
      { id: 't3', path: 'b.java', line: 9, resolved: false, comments: [] },
    ]
    const targets = targetsForPath('a.java', findings, hints, threads)
    expect(targets.map((t) => [t.item.id, t.side, t.start, t.end])).toEqual([
      ['finding:F1:0', 'HEAD', 3, 5],
      ['hint:h1', 'BASE', 7, 7],
      ['thread:t1', 'HEAD', 9, 9],
      ['thread:t2', 'BASE', 4, 4],
    ])
  })
})

describe('placeZones', () => {
  it('puts an item under the last line of its range that the diff shows', () => {
    const targets = targetsForPath(
      'a.java',
      [finding('F1', 'WARNING', [anchor('a.java', 'HEAD', 11, 20)])],
      [],
      [],
    )
    const placed = placeZones([hunk], targets)
    expect([...placed.bySlot.keys()]).toEqual([slotKey('HEAD', 13)])
    expect(placed.unplaced).toEqual([])
  })

  it('uses the side of the anchor', () => {
    const targets = targetsForPath(
      'a.java',
      [
        finding('B', 'WARNING', [anchor('a.java', 'BASE', 11)]),
        finding('H', 'WARNING', [anchor('a.java', 'HEAD', 11)]),
      ],
      [],
      [],
    )
    const placed = placeZones([hunk], targets)
    expect(ids(placed.bySlot.get('BASE:11'))).toEqual(['finding:B:0'])
    expect(ids(placed.bySlot.get('HEAD:11'))).toEqual(['finding:H:0'])
  })

  it('does not place a base anchor on a line only the head has', () => {
    // Head line 11 is an added line, base line 11 is removed: a BASE anchor on 13 is not shown
    const targets = targetsForPath(
      'a.java',
      [finding('X', 'NIT', [anchor('a.java', 'BASE', 13)])],
      [],
      [],
    )
    const placed = placeZones([hunk], targets)
    expect(placed.bySlot.size).toBe(0)
    expect(ids(placed.unplaced)).toEqual(['finding:X:0'])
  })

  it('keeps items outside the diff as unplaced', () => {
    const targets = targetsForPath(
      'a.java',
      [finding('F', 'NIT', [anchor('a.java', 'HEAD', 100, 102)])],
      [],
      [{ id: 't', path: 'a.java', line: 9, resolved: false, comments: [] }],
    )
    const placed = placeZones([hunk], targets)
    expect(ids(placed.unplaced)).toEqual(['finding:F:0', 'thread:t'])
  })

  it('orders a slot by kind, then by severity', () => {
    const targets = targetsForPath(
      'a.java',
      [
        finding('nit', 'NIT', [anchor('a.java', 'HEAD', 12)]),
        finding('blocker', 'BLOCKER', [anchor('a.java', 'HEAD', 12)]),
        finding('warning', 'WARNING', [anchor('a.java', 'HEAD', 12)]),
      ],
      [{ id: 'h', kind: 'RISK', text: 'x', state: 'new', anchor: anchor('a.java', 'HEAD', 12) }],
      [{ id: 't', path: 'a.java', line: 12, resolved: false, comments: [] }],
    )
    const items = placeZones([hunk], targets).bySlot.get('HEAD:12')
    expect(ids(items)).toEqual([
      'finding:blocker:0',
      'finding:warning:0',
      'finding:nit:0',
      'hint:h',
      'thread:t',
    ])
  })
})

describe('findingSummaryByPath', () => {
  it('counts each finding once per path and keeps the worst severity', () => {
    const summaries = findingSummaryByPath([
      finding('1', 'NIT', [anchor('a', 'HEAD', 1), anchor('a', 'HEAD', 5)]),
      finding('2', 'BLOCKER', [anchor('a', 'HEAD', 2), anchor('b', 'HEAD', 2)]),
      finding('3', 'SUGGESTION', [anchor('b', 'HEAD', 3)]),
    ])
    expect(summaries.get('a')).toEqual({ count: 2, worst: 'BLOCKER' })
    expect(summaries.get('b')).toEqual({ count: 2, worst: 'BLOCKER' })
  })

  it('does not lower the worst severity', () => {
    const summaries = findingSummaryByPath([
      finding('1', 'WARNING', [anchor('a', 'HEAD', 1)]),
      finding('2', 'NIT', [anchor('a', 'HEAD', 2)]),
    ])
    expect(summaries.get('a')).toEqual({ count: 2, worst: 'WARNING' })
  })
})
