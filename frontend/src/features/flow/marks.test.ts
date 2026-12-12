// The Flow view's annotations (REF-5): each target on its node or call, through the registry's drawing per kind
import ELK from 'elkjs/lib/elk.bundled.js'
import { describe, expect, it } from 'vitest'
import { codeRef } from '../../mocks/annotations'
import { annotation, linesTarget, symbolTarget, TEST_HEAD } from '../annotations/testing'
import { kindSpec } from '../annotations'
import type { AnnotationTarget } from '../annotations'
import { pathsAnswer, sitesAnswer, site } from './fixtures'
import {
  LABEL_ROW_HEIGHT,
  layerGap,
  layoutGraph,
  NODE_HEIGHT,
  NODE_WIDTH,
  nodeHeight,
  NOTED_LAYER_GAP,
} from './layout'
import {
  buildGraph,
  chipsOf,
  labelRows,
  labelsOf,
  placeAnnotations,
  type GraphAnswer,
} from './model'

// A reaches T through M, T calls X
const ANSWERS: GraphAnswer[] = [
  { kind: 'entryPaths', symbol: 'T', answer: pathsAnswer('T', [['A', 'M', 'T']]) },
  { kind: 'callees', symbol: 'T', answer: sitesAnswer('T', [site('T', 'X')]) },
]
const graph = () =>
  buildGraph({
    focus: 'T',
    answers: ANSWERS,
    locations: { T: { path: 'mod/src/T.java', lines: { start: 5, end: 30 } } },
  })

const registry = (kind: string) => kindSpec(kind).flow

function edgeTarget(caller: string, callee: string, line?: number): AnnotationTarget {
  const ref = codeRef(TEST_HEAD, 'HEAD', {
    symbol: caller,
    callee,
    ...(line ? { path: `mod/src/${caller}.java`, lines: [line, line] as [number, number] } : {}),
  })
  return { ref, role: 'PRIMARY', resolved: { state: 'CURRENT', at: ref, inDiff: false } }
}

const note = (id: string, targets: AnnotationTarget[], kind = 'graph-note') =>
  annotation({ kind, id, targets, title: `${kind} ${id}` })

describe('placeAnnotations', () => {
  it("puts a method's note on its node and a call's note on its edge, as labels", () => {
    const placed = placeAnnotations(
      graph(),
      [note('m', [symbolTarget('M')]), note('c', [edgeTarget('M', 'T', 12)])],
      registry,
    )
    const m = placed.nodes.find((n) => n.id === 'M')!
    const edge = placed.edges.find((e) => e.source === 'M' && e.target === 'T')!
    expect(labelsOf(m.marks).map((x) => x.annotation.id)).toEqual(['graph-note:m'])
    expect(labelsOf(edge.marks).map((x) => x.annotation.id)).toEqual(['graph-note:c'])
    // Nothing else carries them
    expect(placed.nodes.filter((n) => n.marks?.length).map((n) => n.id)).toEqual(['M'])
    expect(placed.edges.filter((e) => e.marks?.length).map((e) => e.id)).toEqual([edge.id])
    expect(placed.unplaced).toEqual([])
  })

  it('draws stage notes as labels and other kinds as chips, and leaves out what the registry keeps off', () => {
    const placed = placeAnnotations(
      graph(),
      [
        note('s', [symbolTarget('T')], 'stage-note'),
        note('i', [symbolTarget('T')], 'impacted-point'),
        note('f', [symbolTarget('T')], 'overlay-flag'),
        note('k', [linesTarget('mod/src/T.java', 'HEAD', 10)], 'finding'),
        note('n', [symbolTarget('T')], 'story-node'),
        note('o', [symbolTarget('T')], 'overlay-note'),
      ],
      registry,
    )
    const t = placed.nodes.find((n) => n.id === 'T')!
    expect(labelsOf(t.marks).map((m) => m.annotation.kind)).toEqual(['stage-note'])
    expect(chipsOf(t.marks).map((c) => c.kind)).toEqual(['impacted-point', 'overlay-flag'])
  })

  it('puts a target on lines on the node whose range holds them, once however many targets are there', () => {
    const placed = placeAnnotations(
      graph(),
      [
        note(
          'h',
          [
            linesTarget('mod/src/T.java', 'HEAD', 10),
            linesTarget('mod/src/T.java', 'HEAD', 20, 22, { role: 'RELATED' }),
          ],
          'hint',
        ),
        note('far', [linesTarget('mod/src/T.java', 'HEAD', 40)], 'hint'),
      ],
      registry,
    )
    const t = placed.nodes.find((n) => n.id === 'T')!
    expect(chipsOf(t.marks)).toEqual([{ kind: 'hint', marks: [expect.anything()] }])
    expect(chipsOf(t.marks)[0]!.marks[0]!.annotation.id).toBe('hint:h')
    // Lines outside every node are not "on the graph" and not listed either
    expect(placed.unplaced).toEqual([])
  })

  it('lists a note on a symbol or a call the graph does not draw, and draws none that is gone', () => {
    const lost: AnnotationTarget = {
      ...symbolTarget('T'),
      resolved: { state: 'LOST', inDiff: false, reason: 'gone' },
    }
    const placed = placeAnnotations(
      graph(),
      [
        note('away', [symbolTarget('Z')]),
        note('nocall', [edgeTarget('A', 'T')]),
        note('lost', [lost]),
      ],
      registry,
    )
    expect(placed.unplaced.map((m) => m.annotation.id)).toEqual([
      'graph-note:away',
      'graph-note:nocall',
    ])
    expect(placed.nodes.some((n) => n.marks?.length)).toBe(false)
    expect(placed.edges.some((e) => e.marks?.length)).toBe(false)
  })

  it('draws a moved note where its symbol is now, by the resolved ref', () => {
    const moved: AnnotationTarget = {
      ref: codeRef('b'.repeat(40), 'HEAD', { symbol: 'Old' }),
      role: 'PRIMARY',
      resolved: {
        state: 'MOVED',
        at: codeRef(TEST_HEAD, 'HEAD', { symbol: 'M', path: 'mod/src/M.java', lines: [1, 9] }),
        inDiff: false,
      },
    }
    const placed = placeAnnotations(graph(), [note('mv', [moved])], registry)
    expect(placed.nodes.find((n) => n.id === 'M')!.marks!.map((m) => m.annotation.id)).toEqual([
      'graph-note:mv',
    ])
  })

  it('leaves the graph as it was when there is nothing to draw', () => {
    const before = graph()
    const placed = placeAnnotations(before, [], registry)
    expect(placed.nodes).toEqual(before.nodes)
    expect(placed.edges).toEqual(before.edges)
  })
})

describe('node heights', () => {
  it('grow by one row per label, at most two', () => {
    const one = placeAnnotations(graph(), [note('a', [symbolTarget('M')])], registry)
    const three = placeAnnotations(
      graph(),
      ['a', 'b', 'c'].map((id) => note(id, [symbolTarget('M')])),
      registry,
    )
    const m1 = one.nodes.find((n) => n.id === 'M')!
    const m3 = three.nodes.find((n) => n.id === 'M')!
    expect(labelRows(m1)).toBe(1)
    expect(labelRows(m3)).toBe(2)
    expect(nodeHeight(m1)).toBe(NODE_HEIGHT + LABEL_ROW_HEIGHT)
    expect(nodeHeight(m3)).toBe(NODE_HEIGHT + 2 * LABEL_ROW_HEIGHT)
    expect(nodeHeight(one.nodes.find((n) => n.id === 'A')!)).toBe(NODE_HEIGHT)
  })

  it('widen the gap between layers when a call shows notes, so its label never covers a node', async () => {
    const answers: GraphAnswer[] = [
      { kind: 'callees', symbol: 'T', answer: sitesAnswer('T', [site('T', 'X')]) },
    ]
    const plain = buildGraph({ focus: 'T', answers })
    const elk = new ELK()
    const before = await layoutGraph(plain, elk)
    expect(before.X.x - before.T.x).toBe(NODE_WIDTH + 56)
    const noted = placeAnnotations(plain, [note('c', [edgeTarget('T', 'X')])], registry)
    expect(layerGap(noted)).toBe(NOTED_LAYER_GAP)
    const after = await layoutGraph(noted, elk)
    expect(after.X.x - after.T.x).toBe(NODE_WIDTH + NOTED_LAYER_GAP)
    // A chip on a node needs no room between layers
    const chipped = placeAnnotations(
      plain,
      [note('i', [symbolTarget('X')], 'impacted-point')],
      registry,
    )
    expect(layerGap(chipped)).toBe(56)
  })

  it('make the layout leave room under a node with notes', async () => {
    // Two callees of T in one layer: the second sits further down when the first carries two note rows
    const answers: GraphAnswer[] = [
      { kind: 'callees', symbol: 'T', answer: sitesAnswer('T', [site('T', 'X'), site('T', 'Y')]) },
    ]
    const plain = buildGraph({ focus: 'T', answers })
    const elk = new ELK()
    const before = await layoutGraph(plain, elk)
    const marked = placeAnnotations(
      plain,
      ['a', 'b'].map((id) => note(id, [symbolTarget('X')])),
      registry,
    )
    const after = await layoutGraph(marked, elk)
    const gap = (p: typeof before) => Math.abs(p.Y.y - p.X.y)
    expect(gap(after)).toBeGreaterThanOrEqual(gap(before) + 2 * LABEL_ROW_HEIGHT)
  })
})
