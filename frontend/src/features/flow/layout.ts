import type { ElkNode, LayoutOptions } from 'elkjs/lib/elk-api'
import type { FlowGraph } from './model'

/** What the layout needs of ELK: the worker-backed instance in the app, the bundled one in tests. */
export interface ElkLike {
  layout(graph: ElkNode): Promise<ElkNode>
}

export type Direction = 'RIGHT' | 'DOWN'

export interface Point {
  x: number
  y: number
}

export type Positions = Readonly<Record<string, Point>>

/** Every node has one size, so the layout never depends on how a browser measures text. */
export const NODE_WIDTH = 264
export const NODE_HEIGHT = 56
const LAYER_GAP = 56
const NODE_GAP = 20

const BASE: LayoutOptions = {
  'elk.algorithm': 'layered',
  'elk.spacing.nodeNode': String(NODE_GAP),
  'elk.layered.spacing.nodeNodeBetweenLayers': String(LAYER_GAP),
  'elk.layered.nodePlacement.strategy': 'BRANDES_KOEPF',
  // The order the model gives, which is the order the answers came in, breaks every tie: the same graph always
  // gives the same picture
  'elk.layered.considerModelOrder.strategy': 'NODES_AND_EDGES',
  'elk.layered.crossingMinimization.forceNodeModelOrder': 'true',
  'elk.randomSeed': '1',
}

/**
 * Lays the graph out with ELK's layered algorithm, left to right (or top down for Explain's single story). With
 * `previous`, the layout is interactive: nodes already placed keep their layer and order, and new nodes start next
 * to the node they were expanded from, so an expansion moves what is drawn no more than ELK must.
 */
export async function layoutGraph(
  graph: FlowGraph,
  elk: ElkLike,
  { direction = 'RIGHT', previous }: { direction?: Direction; previous?: Positions } = {},
): Promise<Positions> {
  const interactive = previous !== undefined && graph.nodes.some((n) => previous[n.id])
  const seeds = interactive ? seedPositions(graph, previous, direction) : {}
  const root: ElkNode = {
    id: 'root',
    layoutOptions: {
      ...BASE,
      'elk.direction': direction,
      ...(interactive
        ? {
            'elk.layered.layering.strategy': 'INTERACTIVE',
            'elk.layered.crossingMinimization.strategy': 'INTERACTIVE',
            'elk.layered.cycleBreaking.strategy': 'INTERACTIVE',
          }
        : {}),
    },
    children: graph.nodes.map((n) => ({
      id: n.id,
      width: NODE_WIDTH,
      height: NODE_HEIGHT,
      ...seeds[n.id],
    })),
    edges: graph.edges
      .filter((e) => e.source !== e.target)
      .map((e) => ({ id: e.id, sources: [e.source], targets: [e.target] })),
  }
  const laid = await elk.layout(root)
  const positions: Record<string, Point> = {}
  for (const child of laid.children ?? []) {
    positions[child.id] = { x: child.x ?? 0, y: child.y ?? 0 }
  }
  return positions
}

/**
 * Where each node starts an interactive layout: where it was, or one layer before or after the drawn node it is
 * joined to, below that node's other neighbours.
 */
function seedPositions(graph: FlowGraph, previous: Positions, direction: Direction) {
  const seeds: Record<string, Point> = {}
  for (const n of graph.nodes) if (previous[n.id]) seeds[n.id] = { ...previous[n.id] }
  const step = (direction === 'RIGHT' ? NODE_WIDTH : NODE_HEIGHT) + LAYER_GAP
  const across = (direction === 'RIGHT' ? NODE_HEIGHT : NODE_WIDTH) + NODE_GAP
  const taken = new Map<string, number>()
  // Repeat, so a chain of new nodes is seeded outwards from the drawn ones
  for (let round = 0; round < graph.nodes.length; round++) {
    let placed = false
    for (const e of graph.edges) {
      const from = seeds[e.source]
      const to = seeds[e.target]
      if (from && !to) seeds[e.target] = beside(from, +step)
      else if (to && !from) seeds[e.source] = beside(to, -step)
      else continue
      placed = true
    }
    if (!placed) break
  }
  function beside(anchor: Point, delta: number): Point {
    const key = `${anchor.x},${anchor.y},${delta}`
    const count = (taken.get(key) ?? 0) + 1
    taken.set(key, count)
    return direction === 'RIGHT'
      ? { x: anchor.x + delta, y: anchor.y + count * across }
      : { x: anchor.x + count * across, y: anchor.y + delta }
  }
  return seeds
}

/** The nodes grouped by layer (their x, or y going down), each layer in order across: for tests and the stepper. */
export function layers(positions: Positions, direction: Direction = 'RIGHT'): string[][] {
  const along = (p: Point) => (direction === 'RIGHT' ? p.x : p.y)
  const acrossOf = (p: Point) => (direction === 'RIGHT' ? p.y : p.x)
  const byLayer = new Map<number, string[]>()
  for (const [id, p] of Object.entries(positions)) {
    const key = Math.round(along(p))
    byLayer.set(key, [...(byLayer.get(key) ?? []), id])
  }
  return [...byLayer.entries()]
    .sort(([a], [b]) => a - b)
    .map(([, ids]) => ids.sort((a, b) => acrossOf(positions[a]) - acrossOf(positions[b])))
}
