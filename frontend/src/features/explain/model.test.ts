import { describe, expect, it } from 'vitest'
import { ANNOTATION_MOCK_ITEMS } from '../../mocks/annotations'
import { EXPLAIN_MOCK } from '../../mocks/explain'
import { FLOW } from '../../mocks/flow'
import { PLAN_MOCK, PLAN_STORIES } from '../../mocks/plan'
import type { Annotation } from '../annotations/types'
import type { Story, StoryNode } from '../plan/model'
import {
  breadcrumb,
  enclosingNode,
  hunksAt,
  mapId,
  nodeBadges,
  nodeLocations,
  outOfDateReasons,
  placeAnnotations,
  placeStageNotes,
  reviewSummary,
  splitCitations,
  stepFrom,
  stepOrder,
  storyCounts,
  storyMap,
  type FileDiff,
  type Located,
} from './model'

const HEAD = 'c0ffee0000000000000000000000000000018340'
const sym = (name: string) => `p.${name}#run()`

/**
 * A story that forks: the entry point calls A and B, A calls the changed A1, and B calls the changed B1 and B2. B's
 * unit is riskier than A's, so B's branch is read first though A comes first in the tree.
 */
function forked(): Story {
  const node = (
    index: number,
    name: string,
    parent: number | undefined,
    changed: boolean,
    unit?: string,
  ): StoryNode => ({
    index,
    kind: parent === undefined ? 'ENTRY_POINT' : 'CALL',
    symbol: sym(name),
    label: name,
    changed,
    ...(parent !== undefined ? { parent, edge: 'RESOLVED' as const } : {}),
    ...(changed ? { changeKinds: ['body'] } : {}),
    ...(unit ? { unit } : {}),
  })
  return {
    id: 'S9',
    position: 1,
    kind: 'ENTRY_POINT',
    title: 'Forked',
    source: 'INDEX',
    steps: [],
    units: ['UA', 'UB'],
    risk: 8,
    traced: true,
    tree: [
      node(0, 'Root', undefined, true, 'UA'),
      node(1, 'A', 0, false),
      node(2, 'A1', 1, true, 'UA'),
      node(3, 'B', 0, false),
      node(4, 'B1', 3, true, 'UB'),
      node(5, 'B2', 3, true, 'UA'),
    ],
  }
}
const RISK = new Map([
  ['UA', 3],
  ['UB', 8],
])

describe('stepping', () => {
  it('follows the riskiest branch first at a fork, depth first, changed nodes only', () => {
    expect(stepOrder(forked(), RISK)).toEqual([0, 4, 5, 2])
  })

  it('keeps the tree order when the branches are as risky', () => {
    expect(stepOrder(forked(), new Map())).toEqual([0, 2, 4, 5])
  })

  it('stops at the root of a story with nothing changed', () => {
    const story = forked()
    story.tree = story.tree.map((n) => ({ ...n, changed: false }))
    expect(stepOrder(story, RISK)).toEqual([0])
  })

  it('agrees with the plan mock’s own reading order', () => {
    const risk = new Map(PLAN_MOCK.units.map((u) => [u.id, u.risk]))
    const s1 = PLAN_STORIES[0]
    expect(stepOrder(s1, risk).map((i) => s1.tree[i].symbol)).toEqual(s1.steps)
  })

  it('steps forward and back, and stops at either end', () => {
    const order = [0, 4, 5, 2]
    expect(stepFrom(order, 4, 1)).toBe(5)
    expect(stepFrom(order, 4, -1)).toBe(0)
    expect(stepFrom(order, 2, 1)).toBeUndefined()
    expect(stepFrom(order, 0, -1)).toBeUndefined()
    expect(stepFrom(order, undefined, 1)).toBe(0)
  })

  it('from a node that is no stop, goes to the next stop after it in the tree', () => {
    // Node 3 (B) is unchanged: next is B1, previous the last stop before it
    expect(stepFrom([0, 4, 5, 2], 3, 1)).toBe(4)
    expect(stepFrom([0, 4, 5, 2], 3, -1)).toBe(2)
  })

  it('names the branch taken at each fork in the breadcrumb', () => {
    const crumbs = breadcrumb(forked(), 5, RISK)
    expect(crumbs.map((c) => c.node.label)).toEqual(['Root', 'B', 'B2'])
    // B is the riskier of Root's two changed branches, B2 the second of B's
    expect(crumbs.map((c) => c.branch)).toEqual([undefined, { at: 1, of: 2 }, { at: 2, of: 2 }])
    expect(breadcrumb(forked(), 2, RISK)[1].branch).toEqual({ at: 2, of: 2 })
  })
})

// ------------------------------------------------------------------ placement

const located = (path: string, start: number, end: number): Located => ({
  path,
  side: 'HEAD',
  lines: { start, end },
})

function ann(
  id: string,
  kind: string,
  ref: Record<string, unknown>,
  extra: Partial<Annotation> = {},
): Annotation {
  const full = { text: `skeptic:${HEAD}:h:x`, commit: HEAD, side: 'HEAD' as const, ...ref }
  return {
    id,
    kind,
    source: 'AGENT',
    targets: [
      { ref: full, role: 'PRIMARY', resolved: { state: 'CURRENT', at: full, inDiff: true } },
    ],
    title: id,
    status: { state: 'OPEN', tone: 'danger' },
    data: { kind: 'finding', severity: 'BLOCKER' },
    provenance: { commit: HEAD, at: '2026-12-11T09:00:00Z' },
    owner: { kind: 'finding', id },
    ...extra,
  } as Annotation
}

describe('placing the review on the nodes', () => {
  const locations = new Map([
    [sym('Root'), located('Root.java', 1, 50)],
    [sym('B'), located('B.java', 1, 100)],
    [sym('B1'), located('B.java', 20, 30)],
  ])

  it('puts a line on the innermost node whose symbol holds it', () => {
    const finding = ann('f1', 'finding', { path: 'B.java', lines: { start: 22, end: 22 } })
    const placed = placeAnnotations(forked(), [finding], locations)
    expect(placed.nodes.get(4)?.here).toEqual([finding])
    expect(placed.nodes.get(3)).toBeUndefined()
  })

  it('puts a symbol note on its node, and a call note on the call it names', () => {
    const method = ann('g1', 'graph-note', { symbol: sym('A1') })
    const call = ann('g2', 'graph-note', { symbol: sym('B'), callee: sym('B2') })
    const offTree = ann('g3', 'graph-note', { symbol: sym('B'), callee: sym('Elsewhere') })
    const placed = placeAnnotations(forked(), [method, call, offTree], locations)
    expect(placed.nodes.get(2)?.here).toEqual([method])
    expect(placed.nodes.get(5)?.onCall).toEqual([call])
    // A call the tree does not draw sits on its caller
    expect(placed.nodes.get(3)?.calls).toEqual([offTree])
  })

  it('lists what is on the story’s files but on no node as elsewhere, and leaves other files out', () => {
    const outside = ann('f2', 'finding', { path: 'Root.java', lines: { start: 70, end: 71 } })
    const other = ann('f3', 'finding', { path: 'Other.java', lines: { start: 1, end: 1 } })
    const placed = placeAnnotations(forked(), [outside, other], locations)
    expect(placed.elsewhere).toEqual([outside])
    expect(placed.nodes.size).toBe(0)
  })

  it('never places the nodes themselves, the explanation’s notes or lost targets', () => {
    const node = ann('n1', 'story-node', { symbol: sym('A') })
    const stage = ann('s1', 'stage-note', { symbol: sym('A') })
    const lost = ann('f4', 'finding', { path: 'B.java', lines: { start: 22, end: 22 } })
    lost.targets[0].resolved = { state: 'LOST', inDiff: false }
    expect(placeAnnotations(forked(), [node, stage, lost], locations).nodes.size).toBe(0)
  })

  it('counts a story’s open findings by severity, once each', () => {
    const b = ann('f1', 'finding', { path: 'B.java', lines: { start: 22, end: 22 } })
    const w = ann('f5', 'finding', { symbol: sym('A1') }, {
      data: { kind: 'finding', severity: 'WARNING' },
    } as Partial<Annotation>)
    const fixed = ann(
      'f6',
      'finding',
      { symbol: sym('B2') },
      {
        status: { state: 'FIXED', tone: 'done' },
      },
    )
    const placed = placeAnnotations(forked(), [b, w, fixed], locations)
    expect(storyCounts(placed)).toEqual({ BLOCKER: 1, WARNING: 1 })
  })

  it('gives a node REF-3’s badges: a count per kind with the worst severity', () => {
    const b = ann('f1', 'finding', { path: 'B.java' })
    const w = ann('f5', 'finding', { path: 'B.java' }, {
      data: { kind: 'finding', severity: 'WARNING' },
    } as Partial<Annotation>)
    const note = ann(
      'g1',
      'graph-note',
      { symbol: sym('B') },
      {
        status: { state: 'current', tone: 'accent' },
      },
    )
    const badges = nodeBadges([w, b, note])
    expect(badges.map((x) => [x.kind, x.count, x.worst])).toEqual([
      ['finding', 2, 'BLOCKER'],
      ['graph-note', 1, undefined],
    ])
  })

  it('places the annotation mock’s findings and graph notes on the plan mock’s first story', () => {
    const s1 = PLAN_STORIES[0]
    const placed = placeAnnotations(s1, ANNOTATION_MOCK_ITEMS, nodeLocations(PLAN_MOCK.units))
    const save = s1.tree.findIndex((n) => n.symbol === FLOW.save)
    const kinds = new Set(placed.nodes.get(save)?.here.map((a) => a.kind))
    expect(kinds.has('finding')).toBe(true)
    expect(storyCounts(placed).BLOCKER).toBeGreaterThan(0)
  })
})

describe('the agent’s stage notes on the nodes', () => {
  it('puts a note on its symbol’s node, and a note with an edge on that call', () => {
    const placed = placeStageNotes(forked(), {
      story: 'S9',
      flowSummary: 'x',
      stageNotes: [
        { symbol: sym('A1'), note: 'on A1' },
        {
          symbol: sym('B'),
          note: 'on the call to B1',
          edge: { callee: sym('B1'), path: 'B.java', line: 12, confidence: 'RESOLVED' },
        },
        {
          symbol: sym('B'),
          note: 'on a call the tree does not draw',
          edge: { callee: sym('Z'), path: 'B.java', line: 14, confidence: 'NAME' },
        },
        { symbol: sym('Gone'), note: 'on no node' },
      ],
    })
    expect(placed.nodes.get(2)?.here.map((n) => n.note)).toEqual(['on A1'])
    expect(placed.nodes.get(4)?.onCall.map((n) => n.note)).toEqual(['on the call to B1'])
    expect(placed.nodes.get(3)?.calls.map((n) => n.note)).toEqual([
      'on a call the tree does not draw',
    ])
    expect(placed.unplaced.map((n) => n.note)).toEqual(['on no node'])
  })
})

describe('citations', () => {
  const ref = {
    text: `skeptic:${HEAD}:h:src/A.java:L3-9`,
    commit: HEAD,
    side: 'HEAD' as const,
    path: 'src/A.java',
    lines: { start: 3, end: 9 },
  }

  it('links a marker only when its number is stored, and says the rest were dropped', () => {
    const segments = splitCitations('Checks [[1]] then [[2]]. See src/B.java:4.', [{ n: 1, ref }])
    expect(segments).toEqual([
      { kind: 'text', text: 'Checks ' },
      {
        kind: 'ref',
        n: 1,
        ref: { commit: HEAD, side: 'HEAD', path: 'src/A.java', lines: ref.lines },
      },
      { kind: 'text', text: ' then ' },
      { kind: 'dropped', n: 2 },
      { kind: 'text', text: '. See src/B.java:4.' },
    ])
  })

  it('keeps a text with no markers whole, markup and all', () => {
    expect(splitCitations('<img src=x>', [])).toEqual([{ kind: 'text', text: '<img src=x>' }])
  })

  it('drops a stored ref whose text is not a ref', () => {
    expect(splitCitations('[[1]]', [{ n: 1, ref: { ...ref, text: 'nope' } }])).toEqual([
      { kind: 'dropped', n: 1 },
    ])
  })
})

describe('out of date', () => {
  it('says what the server says, and a new push the page already knows of', () => {
    expect(outOfDateReasons(EXPLAIN_MOCK, EXPLAIN_MOCK.head)).toEqual(['OVERLAY_CHANGED'])
    expect(outOfDateReasons(EXPLAIN_MOCK, 'f'.repeat(40))).toEqual([
      'HEAD_CHANGED',
      'OVERLAY_CHANGED',
    ])
    expect(outOfDateReasons({ ...EXPLAIN_MOCK, outOfDate: [] }, EXPLAIN_MOCK.head)).toEqual([])
  })
})

describe('the map', () => {
  it('draws the plan mock’s first story as one path, the fold and the wrapper one node each', () => {
    const s1 = PLAN_STORIES[0]
    const map = storyMap(s1, { locations: nodeLocations(PLAN_MOCK.units) })!
    expect(map.nodes.map((n) => n.id)).toEqual(s1.tree.map((n) => mapId(s1, n)))
    const fold = map.nodes.find((n) => n.run)!
    expect(fold.run).toEqual([FLOW.scope, FLOW.store])
    expect(fold.label).toBe('2 calls')
    expect(fold.symbolLabel).toBe(
      'CommonFetchers.scopeToOrg(DataFetchingEnvironment) > ExperimentStore.save(Experiment, OrgId)',
    )
    expect(map.nodes.find((n) => n.id === FLOW.sync)?.crossCutting).toEqual({ wraps: 571 })
    // The by-name call into save is dashed, the entry point carries its kind
    expect(map.edges.find((e) => e.target === FLOW.save)?.confidence).toBe('NAME')
    expect(map.nodes[0].entry?.kind).toBe(s1.entryPoint?.kind)
    expect(map.nodes.find((n) => n.id === FLOW.guard)?.change).toBe('added')
  })

  it('joins the paths of a forked tree into one drawing', () => {
    const map = storyMap(forked(), { locations: new Map() })!
    expect(map.nodes).toHaveLength(6)
    expect(map.edges.map((e) => e.id).sort()).toEqual(
      [
        `${sym('Root')}->${sym('A')}`,
        `${sym('A')}->${sym('A1')}`,
        `${sym('Root')}->${sym('B')}`,
        `${sym('B')}->${sym('B1')}`,
        `${sym('B')}->${sym('B2')}`,
      ].sort(),
    )
  })

  it('carries the findings placed on a node as its badges', () => {
    const findings = new Map([[4, [{ key: 'k', severity: 'BLOCKER' as const, title: 't' }]]])
    const map = storyMap(forked(), { locations: new Map(), findings })!
    expect(map.nodes.find((n) => n.id === sym('B1'))?.findings).toHaveLength(1)
  })
})

describe('the diff and the code', () => {
  const locations = new Map([
    [sym('B'), located('B.java', 1, 100)],
    [sym('B1'), located('B.java', 20, 30)],
  ])

  it('finds the innermost node around the cursor, on its side', () => {
    expect(
      enclosingNode(forked(), locations, { path: 'B.java', line: 25, side: 'HEAD' })?.index,
    ).toBe(4)
    expect(
      enclosingNode(forked(), locations, { path: 'B.java', line: 50, side: 'HEAD' })?.index,
    ).toBe(3)
    expect(
      enclosingNode(forked(), locations, { path: 'B.java', line: 25, side: 'BASE' }),
    ).toBeUndefined()
    expect(
      enclosingNode(forked(), locations, { path: 'C.java', line: 1, side: 'HEAD' }),
    ).toBeUndefined()
  })

  it('shows the hunks that touch a symbol’s lines', () => {
    const line = (n: number) => ({ kind: 'ADDED' as const, headLine: n, text: `l${n}` })
    const diff: FileDiff = {
      path: 'B.java',
      change: 'MODIFIED',
      binary: false,
      hunks: [
        { baseStart: 1, baseCount: 0, headStart: 2, headCount: 2, lines: [line(2), line(3)] },
        { baseStart: 9, baseCount: 0, headStart: 22, headCount: 1, lines: [line(22)] },
      ],
    }
    expect(hunksAt(diff, located('B.java', 20, 30)).lines.map((l) => l.headLine)).toEqual([22])
    expect(hunksAt(diff, { path: 'B.java', side: 'HEAD' }).lines).toHaveLength(3)
  })

  it('finds the location of a symbol on the head before the base', () => {
    const units = [
      {
        id: 'U',
        position: 1,
        risk: 1,
        title: 'u',
        symbols: [],
        paths: [],
        signals: [],
        bundle: {
          symbols: [
            { id: 's', path: 'old.java', side: 'BASE', startLine: 1, endLine: 2 },
            { id: 's', path: 'new.java', side: 'HEAD', startLine: 5, endLine: 9 },
            { id: 'gone', path: 'gone.java', side: 'BASE', startLine: 3 },
          ],
        },
      },
    ] as never
    const at = nodeLocations(units)
    expect(at.get('s')).toEqual(located('new.java', 5, 9))
    expect(at.get('gone')).toEqual({ path: 'gone.java', side: 'BASE', lines: { start: 3, end: 3 } })
  })
})

describe('the review summary', () => {
  it('reads the Summary section of the review file, and nothing past it', () => {
    const raw = '# Review\n\n## Summary\n\nOrgs own experiments.\n\n## Findings\n\nB1'
    expect(reviewSummary(raw)).toBe('Orgs own experiments.')
    expect(reviewSummary('# Review\n\nNo summary')).toBeUndefined()
  })
})
