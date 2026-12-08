import { describe, expect, it } from 'vitest'
import type { DiffLine, Hunk } from '../types'
import { hunkHeader, splitRows, unifiedRows, type Row } from './rows'

function context(base: number, head: number): DiffLine {
  return { kind: 'CONTEXT', baseLine: base, headLine: head, text: `ctx ${base}` }
}
const removed = (base: number): DiffLine => ({
  kind: 'REMOVED',
  baseLine: base,
  text: `old ${base}`,
})
const added = (head: number): DiffLine => ({ kind: 'ADDED', headLine: head, text: `new ${head}` })

/** 20 context lines, one change, 20 context lines, starting at line 10. */
function longHunk(): Hunk {
  const lines: DiffLine[] = []
  for (let i = 0; i < 20; i++) lines.push(context(10 + i, 10 + i))
  lines.push(removed(30), added(30))
  for (let i = 0; i < 20; i++) lines.push(context(31 + i, 31 + i))
  return { baseStart: 10, baseCount: 41, headStart: 10, headCount: 41, lines }
}

const summary = (rows: Row[]) =>
  rows.map((row) =>
    row.type === 'line'
      ? `${row.line.kind[0]}${row.line.baseLine ?? ''}/${row.line.headLine ?? ''}`
      : row.type === 'collapsed'
        ? `~${row.count}`
        : 'H',
  )

describe('hunkHeader', () => {
  it('prints the git header with the section', () => {
    expect(
      hunkHeader({
        baseStart: 3,
        baseCount: 4,
        headStart: 5,
        headCount: 1,
        section: 'run()',
        lines: [],
      }),
    ).toBe('@@ -3,4 +5 @@ run()')
  })

  it('leaves the section out when there is none', () => {
    expect(hunkHeader({ baseStart: 1, baseCount: 0, headStart: 1, headCount: 2, lines: [] })).toBe(
      '@@ -1,0 +1,2 @@',
    )
  })
})

describe('unifiedRows', () => {
  it('collapses long context runs and keeps three lines next to the change', () => {
    const rows = unifiedRows([longHunk()], new Set(), new Set())
    expect(summary(rows)).toEqual([
      'H',
      '~17',
      'C27/27',
      'C28/28',
      'C29/29',
      'R30/',
      'A/30',
      'C31/31',
      'C32/32',
      'C33/33',
      '~17',
    ])
  })

  it('shows a run in full once it is expanded', () => {
    const collapsed = unifiedRows([longHunk()], new Set(), new Set())
    const first = collapsed.find((row) => row.type === 'collapsed')!
    const rows = unifiedRows([longHunk()], new Set(), new Set([first.key]))
    expect(rows.filter((row) => row.type === 'collapsed')).toHaveLength(1)
    expect(rows.filter((row) => row.type === 'line')).toHaveLength(42 - 17)
    expect(summary(rows).slice(0, 3)).toEqual(['H', 'C10/10', 'C11/11'])
  })

  it('never hides a context line that carries a zone', () => {
    const rows = unifiedRows([longHunk()], new Set(['HEAD:22']), new Set())
    // The run is split at the zone line, which keeps three lines of context above it
    expect(summary(rows).slice(0, 7)).toEqual([
      'H',
      '~9',
      'C19/19',
      'C20/20',
      'C21/21',
      'C22/22',
      'C23/23',
    ])
  })

  it('keeps short runs between changes', () => {
    const hunk: Hunk = {
      baseStart: 1,
      baseCount: 9,
      headStart: 1,
      headCount: 9,
      lines: [
        removed(1),
        added(1),
        ...[2, 3, 4, 5, 6, 7, 8].map((n) => context(n, n)),
        removed(9),
        added(9),
      ],
    }
    expect(unifiedRows([hunk], new Set(), new Set()).some((r) => r.type === 'collapsed')).toBe(
      false,
    )
  })

  it('collapses a run between two changes when the middle is long enough', () => {
    const middle = Array.from({ length: 10 }, (_, i) => context(2 + i, 2 + i))
    const hunk: Hunk = {
      baseStart: 1,
      baseCount: 12,
      headStart: 1,
      headCount: 12,
      lines: [removed(1), added(1), ...middle, removed(12), added(12)],
    }
    const rows = summary(unifiedRows([hunk], new Set(), new Set()))
    expect(rows).toEqual([
      'H',
      'R1/',
      'A/1',
      'C2/2',
      'C3/3',
      'C4/4',
      '~4',
      'C9/9',
      'C10/10',
      'C11/11',
      'R12/',
      'A/12',
    ])
  })

  it('counts the unchanged lines before and between hunks', () => {
    const first: Hunk = { baseStart: 5, baseCount: 1, headStart: 5, headCount: 2, lines: [] }
    const second: Hunk = { baseStart: 20, baseCount: 1, headStart: 21, headCount: 1, lines: [] }
    const rows = unifiedRows([first, second], new Set(), new Set())
    expect(rows.map((row) => (row.type === 'hunk' ? row.hiddenBefore : -1))).toEqual([4, 14])
  })

  it('counts from the line after an empty side, as git writes it', () => {
    // Deletes base 5-6 (head side empty after head line 4), then adds after base line 20 (head 18)
    const deletion: Hunk = { baseStart: 5, baseCount: 2, headStart: 4, headCount: 0, lines: [] }
    const addition: Hunk = { baseStart: 20, baseCount: 0, headStart: 19, headCount: 1, lines: [] }
    const rows = unifiedRows([deletion, addition], new Set(), new Set())
    // Head lines 5 to 18 are unchanged between the two
    expect(rows.map((row) => (row.type === 'hunk' ? row.hiddenBefore : -1))).toEqual([4, 14])
  })

  it('counts the lines before a pure addition', () => {
    const hunk: Hunk = { baseStart: 7, baseCount: 0, headStart: 8, headCount: 1, lines: [] }
    expect(unifiedRows([hunk], new Set(), new Set())[0]).toMatchObject({ hiddenBefore: 7 })
  })

  it('counts nothing hidden before a hunk at the top', () => {
    const hunk: Hunk = { baseStart: 0, baseCount: 0, headStart: 1, headCount: 1, lines: [added(1)] }
    const [header] = unifiedRows([hunk], new Set(), new Set())
    expect(header).toMatchObject({ type: 'hunk', hiddenBefore: 0 })
  })

  it('lists the slots of each line', () => {
    const hunk: Hunk = {
      baseStart: 1,
      baseCount: 2,
      headStart: 1,
      headCount: 2,
      lines: [context(1, 1), removed(2), added(2)],
    }
    const slots = unifiedRows([hunk], new Set(), new Set()).flatMap((row) =>
      row.type === 'line' ? [row.slots] : [],
    )
    expect(slots).toEqual([['BASE:1', 'HEAD:1'], ['BASE:2'], ['HEAD:2']])
  })
})

describe('splitRows', () => {
  it('pairs removed lines with the added lines after them', () => {
    const hunk: Hunk = {
      baseStart: 1,
      baseCount: 4,
      headStart: 1,
      headCount: 3,
      lines: [context(1, 1), removed(2), removed(3), added(2), context(4, 3)],
    }
    const rows = splitRows(unifiedRows([hunk], new Set(), new Set()))
    const pairs = rows.flatMap((row) =>
      row.type === 'pair' ? [[row.left?.baseLine ?? null, row.right?.headLine ?? null]] : [],
    )
    expect(pairs).toEqual([
      [1, 1],
      [2, 2],
      [3, null],
      [4, 3],
    ])
  })

  it('keeps added lines with no removed lines on the right only', () => {
    const hunk: Hunk = {
      baseStart: 1,
      baseCount: 0,
      headStart: 1,
      headCount: 2,
      lines: [added(1), added(2)],
    }
    const rows = splitRows(unifiedRows([hunk], new Set(), new Set()))
    expect(rows[0].type).toBe('hunk')
    expect(rows.slice(1)).toEqual([
      expect.objectContaining({ left: undefined, right: added(1), slots: ['HEAD:1'] }),
      expect.objectContaining({ left: undefined, right: added(2), slots: ['HEAD:2'] }),
    ])
  })

  it('merges the slots of both sides of a pair', () => {
    const hunk: Hunk = {
      baseStart: 7,
      baseCount: 1,
      headStart: 8,
      headCount: 1,
      lines: [removed(7), added(8)],
    }
    const rows = splitRows(unifiedRows([hunk], new Set(), new Set()))
    expect(rows[1]).toMatchObject({ type: 'pair', slots: ['BASE:7', 'HEAD:8'] })
  })

  it('passes collapsed rows through', () => {
    const rows = splitRows(unifiedRows([longHunk()], new Set(), new Set()))
    expect(rows.filter((row) => row.type === 'collapsed')).toHaveLength(2)
  })
})
