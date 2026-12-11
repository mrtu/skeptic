import ELK from 'elkjs/lib/elk.bundled.js'
import { describe, expect, it } from 'vitest'
import { pathsAnswer, site, sitesAnswer } from './fixtures'
import { layers, layoutGraph } from './layout'
import { buildGraph, type GraphAnswer } from './model'

const elk = new ELK()

// Entry points A and B reach T through M and N, T calls X and Y
const BASE: GraphAnswer[] = [
  {
    kind: 'entryPaths',
    symbol: 'T',
    answer: pathsAnswer('T', [
      ['A', 'M', 'T'],
      ['B', 'N', 'T'],
    ]),
  },
  { kind: 'callees', symbol: 'T', answer: sitesAnswer('T', [site('T', 'X'), site('T', 'Y')]) },
]

const indexOfLayer = (all: string[][], id: string) => all.findIndex((layer) => layer.includes(id))

describe('layoutGraph', () => {
  it('lays a fixed graph out left to right, entry points first, the same way every time', async () => {
    const graph = buildGraph({ focus: 'T', answers: BASE })
    const first = await layoutGraph(graph, elk)
    const second = await layoutGraph(buildGraph({ focus: 'T', answers: BASE }), elk)
    expect(second).toEqual(first)
    expect(layers(first)).toEqual([['A', 'B'], ['M', 'N'], ['T'], ['X', 'Y']])
  })

  it('expands without reordering what is drawn', async () => {
    const before = await layoutGraph(buildGraph({ focus: 'T', answers: BASE }), elk)
    // Expand: X's callees, and A's callers (a caller of an entry point, one layer further left)
    const expanded = buildGraph({
      focus: 'T',
      answers: [
        ...BASE,
        {
          kind: 'callees',
          symbol: 'X',
          answer: sitesAnswer('X', [site('X', 'X1'), site('X', 'X2')]),
        },
        { kind: 'callers', symbol: 'M', answer: sitesAnswer('M', [site('C', 'M')]) },
      ],
    })
    const after = await layoutGraph(expanded, elk, { previous: before })
    const old = layers(before)
    const now = layers(after)
    // Every drawn node keeps its layer order relative to the others, and its order within the layer
    const oldIds = old.flat()
    for (const a of oldIds) {
      for (const b of oldIds) {
        const was = Math.sign(indexOfLayer(old, a) - indexOfLayer(old, b))
        expect([a, b, Math.sign(indexOfLayer(now, a) - indexOfLayer(now, b))]).toEqual([a, b, was])
      }
    }
    for (const layer of old) {
      const kept = now.flat().filter((id) => layer.includes(id))
      expect(kept).toEqual(layer)
    }
    // The new nodes sit beside the node they came from
    expect(indexOfLayer(now, 'X1')).toBe(indexOfLayer(now, 'X') + 1)
    expect(indexOfLayer(now, 'C')).toBe(indexOfLayer(now, 'M') - 1)
  })

  it('lays a single story out top down', async () => {
    const graph = buildGraph({ focus: 'T', answers: [BASE[0]] })
    const positions = await layoutGraph(graph, elk, { direction: 'DOWN' })
    expect(positions.A.y).toBeLessThan(positions.M.y)
    expect(positions.M.y).toBeLessThan(positions.T.y)
  })
})
