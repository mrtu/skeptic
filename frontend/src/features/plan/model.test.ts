import { describe, expect, it } from 'vitest'
import { diffMockFindings } from '../../mocks/diff'
import { FLOW } from '../../mocks/flow'
import { bundleOf, PLAN_MOCK, PLAN_STORIES, PLAN_UNITS } from '../../mocks/plan'
import {
  counted,
  coverageOf,
  findingsByUnit,
  flowChangeKind,
  flowChangeKinds,
  planIsBehind,
  riskTerms,
  storyIntent,
  symbolLocations,
  treeRows,
  unitOfSymbol,
  unknownSymbolFiles,
  type Finding,
  type ReviewUnit,
} from './model'

describe('coverage', () => {
  it('lets an empty list read "none" only when the answer is complete', () => {
    expect(counted(0, 'COMPLETE')).toEqual({ text: 'none' })
    expect(counted(3, 'COMPLETE')).toEqual({ text: '3' })
    expect(counted(0, 'TRUNCATED')).toEqual({
      text: 'unknown, cut at a limit',
      incomplete: 'TRUNCATED',
    })
    expect(counted(50, 'TRUNCATED')).toEqual({
      text: '50+, cut at a limit',
      incomplete: 'TRUNCATED',
    })
    expect(counted(0, 'INDEX_NOT_READY').text).toBe('unknown, index not ready')
    expect(counted(0, 'NOT_RECORDED').text).toBe('unknown, not recorded by the index')
    expect(counted(0, 'NOT_SEARCHED').text).toBe('unknown, not searched')
    expect(counted(0, 'UNKNOWN').text).toBe('unknown, not known')
  })

  it('reads an answer the bundle does not name, or names oddly, as unknown', () => {
    expect(coverageOf(bundleOf('U2'), 'callers')).toBe('TRUNCATED')
    expect(coverageOf(bundleOf('U4'), 'tests')).toBe('UNKNOWN')
    expect(coverageOf({ id: 'x', hunks: [], coverage: { tests: 'MAYBE' } }, 'tests')).toBe(
      'UNKNOWN',
    )
    expect(coverageOf(undefined, 'tests')).toBe('UNKNOWN')
  })
})

describe('change kinds for the Flow view', () => {
  it('maps the plan kinds onto added, deleted and modified', () => {
    expect(flowChangeKind(['added'])).toBe('added')
    expect(flowChangeKind(['removed'])).toBe('deleted')
    expect(flowChangeKind(['body', 'signature'])).toBe('modified')
    expect(flowChangeKind(['RENAMED'])).toBe('modified')
    expect(flowChangeKind([])).toBe('unchanged')
  })

  it('collects them and the head ranges over every unit', () => {
    const kinds = flowChangeKinds(PLAN_UNITS)
    expect(kinds[FLOW.save]).toBe('modified')
    expect(kinds[FLOW.guard]).toBe('added')
    expect(kinds[FLOW.archiver]).toBe('deleted')
    const locations = symbolLocations(PLAN_UNITS)
    expect(locations[FLOW.save]?.lines?.start).toBeGreaterThan(0)
    // A removed symbol is at the merge-base: no head range for the graph
    expect(locations[FLOW.archiver]).toBeUndefined()
  })

  it('finds the unit of a symbol', () => {
    expect(unitOfSymbol(PLAN_UNITS, FLOW.guard)?.id).toBe('U1')
    expect(unitOfSymbol(PLAN_UNITS, 'nope')).toBeUndefined()
    expect(unitOfSymbol(PLAN_UNITS, undefined)).toBeUndefined()
  })
})

describe('findings by unit', () => {
  const unit = (id: string, extra: Partial<ReviewUnit>): ReviewUnit => ({
    id,
    position: 1,
    risk: 1,
    title: id,
    symbols: [],
    paths: ['a/A.java'],
    signals: [],
    ...extra,
  })
  const finding = (path: string, start: number, extra: Partial<Finding> = {}): Finding => ({
    ...diffMockFindings[0],
    anchors: [
      { ...diffMockFindings[0].anchors[0], path, side: 'HEAD', lines: { start, end: start } },
    ],
    ...extra,
  })

  it('matches the primary anchor to the unit whose symbols or hunks hold its line', () => {
    const a = unit('A', {
      bundle: {
        id: 'A',
        hunks: [],
        symbols: [
          {
            id: 's',
            kind: 'METHOD',
            changeKinds: [],
            path: 'a/A.java',
            startLine: 10,
            endLine: 20,
          },
        ],
      },
    })
    const b = unit('B', {
      bundle: {
        id: 'B',
        hunks: [{ path: 'a/A.java', headStart: 40, headCount: 5, baseStart: 38, baseCount: 3 }],
      },
    })
    const byUnit = findingsByUnit([a, b], [finding('a/A.java', 15), finding('a/A.java', 42)])
    expect(byUnit.get('A')!.map((f) => f.anchors[0].lines.start)).toEqual([15])
    expect(byUnit.get('B')!.map((f) => f.anchors[0].lines.start)).toEqual([42])
  })

  it('leaves out a finding outside every known range, closed findings and other files', () => {
    const a = unit('A', {
      bundle: {
        id: 'A',
        hunks: [],
        symbols: [
          {
            id: 's',
            kind: 'METHOD',
            changeKinds: [],
            path: 'a/A.java',
            startLine: 10,
            endLine: 20,
          },
        ],
      },
    })
    const byUnit = findingsByUnit(
      [a],
      [
        finding('a/A.java', 99),
        finding('a/A.java', 12, { status: 'FIXED' }),
        finding('b/B.java', 12),
      ],
    )
    expect(byUnit.get('A')).toEqual([])
  })

  it('gives a unit that knows no lines in the file the file’s findings', () => {
    const byUnit = findingsByUnit([unit('A', {})], [finding('a/A.java', 99)])
    expect(byUnit.get('A')).toHaveLength(1)
  })

  it('matches merge-base anchors against merge-base ranges only', () => {
    const removed = unit('R', {
      bundle: {
        id: 'R',
        hunks: [],
        symbols: [
          {
            id: 's',
            kind: 'METHOD',
            changeKinds: ['removed'],
            path: 'a/A.java',
            startLine: 10,
            endLine: 20,
            side: 'BASE',
          },
        ],
      },
    })
    const base = finding('a/A.java', 12)
    base.anchors[0] = { ...base.anchors[0], side: 'BASE' }
    expect(findingsByUnit([removed], [base, finding('a/A.java', 12)]).get('R')).toHaveLength(1)
  })
})

describe('the plan', () => {
  it('names files whose symbols an index not ready left unknown', () => {
    expect(unknownSymbolFiles(PLAN_UNITS[3])).toEqual([PLAN_UNITS[3].paths[0]])
    expect(unknownSymbolFiles(PLAN_UNITS[0])).toEqual([])
    expect(unknownSymbolFiles(PLAN_UNITS[4])).toEqual([])
    const coverageOnly: ReviewUnit = {
      ...PLAN_UNITS[4],
      bundle: { ...PLAN_UNITS[4].bundle!, coverage: { callers: 'INDEX_NOT_READY' } },
    }
    expect(unknownSymbolFiles(coverageOnly)).toEqual(PLAN_UNITS[4].paths)
  })

  it('spells the risk out term by term', () => {
    expect(riskTerms(PLAN_UNITS[0])).toBe(
      'Risk 9.4 = 1.0 layer + 1.9 callers + 2.0 entry points + 4.5 signals',
    )
    expect(riskTerms(PLAN_UNITS[4])).toBe('Risk 0.4 = 1.4 layer − 1.0 test or docs only')
  })

  it('is behind when made for another head than the latest', () => {
    expect(planIsBehind(PLAN_MOCK, PLAN_MOCK.head)).toBe(false)
    expect(planIsBehind(PLAN_MOCK, 'other')).toBe(true)
    expect(planIsBehind(PLAN_MOCK, undefined)).toBe(false)
  })

  it('indents a story tree by each node’s parent', () => {
    expect(treeRows(PLAN_STORIES[0]).map((r) => r.depth)).toEqual([0, 1, 2, 3, 4])
    expect(treeRows(PLAN_STORIES[1]).map((r) => r.depth)).toEqual([0, 1])
  })

  it('takes a story’s subtitle from an intent hint on one of its units', () => {
    const hint = { id: 'h', kind: 'INTENT' as const, unit: 'U3', text: 'x', state: 'new' as const }
    expect(storyIntent(PLAN_STORIES[1], [hint])).toBe(hint)
    expect(storyIntent(PLAN_STORIES[0], [hint])).toBeUndefined()
    expect(storyIntent(PLAN_STORIES[1], [{ ...hint, state: 'dismissed' }])).toBeUndefined()
    expect(storyIntent(PLAN_STORIES[1], [{ ...hint, kind: 'RISK' }])).toBeUndefined()
  })
})
