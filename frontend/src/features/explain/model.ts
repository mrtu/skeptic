import type { components } from '../../api/schema'
import type { SeverityCounts } from '../../ui'
import type { Annotation, KindCount } from '../annotations/types'
import { kindSpec } from '../annotations/registry'
import { severityOf, strongestTone } from '../annotations/place'
import { shortSymbol } from '../code/symbols'
import { storyGraph, type FlowEdge, type FlowGraph, type FlowNode } from '../flow/model'
import type { ChangeKind, NodeFinding } from '../flow/model'
import { flowChangeKind, type ReviewUnit, type Story, type StoryNode } from '../plan/model'
import { parseCodeRef, type CodeRef } from '../refs/codeRef'

/**
 * Explain mode's model (docs/design/explain-mode.md §3, §7): the order a story is stepped through, where the review's
 * annotations and the agent's stage notes sit on a story's call tree, the story's map as UI-5's single-story graph, and
 * the explanation's citations. Every text here is untrusted and stays a string: the components render it as text.
 */

type Schemas = components['schemas']
export type Explanation = Schemas['Explanation']
export type ExplanationStory = Schemas['ExplanationStory']
export type StageNote = Schemas['ExplanationStageNote']
export type Citation = Schemas['ExplanationCitation']
export type FileDiff = Schemas['FileDiff']
export type DiffLine = Schemas['DiffLine']
export type OutOfDate = Explanation['outOfDate'][number]

/** Where a symbol of the plan is: its file, its side, and its lines when the plan or the index knows them. */
export interface Located {
  path: string
  side: 'HEAD' | 'BASE'
  lines?: { start: number; end: number }
}

/**
 * Where each symbol is, for placing lines on nodes and for moving the diff: the plan's bundle symbols (the head side
 * before the base side, so a removed symbol is still found), then the declarations the annotation page resolved for
 * symbol refs (REF-1's `resolved.at`).
 */
export function nodeLocations(
  units: readonly ReviewUnit[],
  items: readonly Annotation[] = [],
): Map<string, Located> {
  const out = new Map<string, Located>()
  for (const unit of units) {
    for (const s of unit.bundle?.symbols ?? []) {
      const side = s.side ?? 'HEAD'
      const was = out.get(s.id)
      if (was && (was.side === 'HEAD' || side === 'BASE')) continue
      out.set(s.id, {
        path: s.path,
        side,
        ...(s.startLine !== undefined
          ? { lines: { start: s.startLine, end: s.endLine ?? s.startLine } }
          : {}),
      })
    }
  }
  for (const annotation of items) {
    for (const target of annotation.targets) {
      const { ref, resolved } = target
      if (!ref.symbol || ref.callee || out.has(ref.symbol)) continue
      if (resolved.state === 'LOST' || resolved.state === 'UNRESOLVED') continue
      const at = resolved.at
      if (!at?.path || !at.lines) continue
      out.set(ref.symbol, { path: at.path, side: at.side, lines: at.lines })
    }
  }
  return out
}

// ---------------------------------------------------------------- the tree

function childrenOf(story: Story): Map<number, StoryNode[]> {
  const out = new Map<number, StoryNode[]>()
  for (const node of story.tree) {
    if (node.parent === undefined) continue
    const list = out.get(node.parent) ?? []
    list.push(node)
    out.set(node.parent, list)
  }
  return out
}

/** The node at an index, if the story has it. */
export function nodeAt(story: Story, index: number | undefined): StoryNode | undefined {
  return index === undefined ? undefined : story.tree.find((n) => n.index === index)
}

/**
 * Each node's branch risk: the highest risk of the units of the changed nodes at and below it, -1 for a branch with
 * nothing changed. A changed node outside any unit counts 0.
 */
function branchRisks(story: Story, unitRisk: ReadonlyMap<string, number>): Map<number, number> {
  const children = childrenOf(story)
  const out = new Map<number, number>()
  const visit = (node: StoryNode): number => {
    const own = node.changed ? (node.unit ? (unitRisk.get(node.unit) ?? 0) : 0) : -1
    const below = (children.get(node.index) ?? []).map(visit)
    const risk = Math.max(own, ...below)
    out.set(node.index, risk)
    return risk
  }
  story.tree.filter((n) => n.parent === undefined).forEach(visit)
  return out
}

/** A node's children in stepping order: the riskiest branch first (ANA-2's order), the tree's order on a tie. */
function orderedChildren(
  children: ReadonlyMap<number, StoryNode[]>,
  risks: ReadonlyMap<number, number>,
  index: number,
): StoryNode[] {
  return [...(children.get(index) ?? [])].sort(
    (a, b) => (risks.get(b.index) ?? -1) - (risks.get(a.index) ?? -1) || a.index - b.index,
  )
}

/**
 * The stops of a story (explain-mode §3, steps 3 and 4): its changed nodes, depth first, following the highest-risk
 * branch first at every fork. A story with nothing changed on its tree stops at its root.
 */
export function stepOrder(story: Story, unitRisk: ReadonlyMap<string, number>): number[] {
  const children = childrenOf(story)
  const risks = branchRisks(story, unitRisk)
  const out: number[] = []
  const visit = (node: StoryNode) => {
    if (node.changed) out.push(node.index)
    orderedChildren(children, risks, node.index).forEach(visit)
  }
  story.tree.filter((n) => n.parent === undefined).forEach(visit)
  if (out.length === 0 && story.tree.length > 0) out.push(story.tree[0].index)
  return out
}

/**
 * The step `by` away from `current`: the next or previous stop. From a node that is no stop (an unchanged call chosen
 * in the tree), the first stop after it in the tree, or the last one before it. Undefined past either end.
 */
export function stepFrom(
  order: readonly number[],
  current: number | undefined,
  by: 1 | -1,
): number | undefined {
  if (order.length === 0) return undefined
  if (current === undefined) return by > 0 ? order[0] : undefined
  const at = order.indexOf(current)
  if (at >= 0) return order[at + by]
  if (by > 0) return order.find((i) => i > current)
  return [...order].reverse().find((i) => i < current)
}

/** One step of the breadcrumb: a node from the root down, and which of its parent's changed branches it is on. */
export interface Crumb {
  node: StoryNode
  /** Set when its parent forks into more than one changed branch: 1 for the riskiest. */
  branch?: { at: number; of: number }
}

/** Where a node sits in its story: the root, then each node down to it, with the branch taken at each fork (§3.4). */
export function breadcrumb(
  story: Story,
  index: number,
  unitRisk: ReadonlyMap<string, number>,
): Crumb[] {
  const children = childrenOf(story)
  const risks = branchRisks(story, unitRisk)
  const chain: StoryNode[] = []
  for (let node = nodeAt(story, index); node; node = nodeAt(story, node.parent)) {
    if (chain.includes(node)) break
    chain.unshift(node)
  }
  return chain.map((node) => {
    if (node.parent === undefined) return { node }
    const branches = orderedChildren(children, risks, node.parent).filter(
      (c) => (risks.get(c.index) ?? -1) >= 0,
    )
    const at = branches.indexOf(node)
    return branches.length > 1 && at >= 0
      ? { node, branch: { at: at + 1, of: branches.length } }
      : { node }
  })
}

// ---------------------------------------------------------------- the review on the nodes

/** Kinds Explain does not place on nodes: the nodes themselves, the explanation's own notes, and parts of findings. */
const NOT_ON_NODES = new Set([
  'story-node',
  'impacted-point',
  'stage-note',
  'flow-step',
  'proposal-evidence',
])

/** What the review says at one node (§4): on the method or its lines, on the call into it, on calls it makes. */
export interface NodeAnnotations {
  here: Annotation[]
  /** Notes on the call from the parent into this node: an edge ref whose callee is this node. */
  onCall: Annotation[]
  /** Notes on calls this node makes to symbols the tree does not show. */
  calls: Annotation[]
}

export interface Placement {
  nodes: Map<number, NodeAnnotations>
  /** On the story's files but on no node: listed under "Elsewhere", never dropped (§4). */
  elsewhere: Annotation[]
}

function emptyNode(): NodeAnnotations {
  return { here: [], onCall: [], calls: [] }
}

/** The node of an edge's callee whose parent is the caller: the tree's own drawing of that call. */
function edgeNode(story: Story, caller: string, callee: string): StoryNode | undefined {
  return story.tree.find(
    (n) =>
      n.symbol === callee && n.parent !== undefined && nodeAt(story, n.parent)?.symbol === caller,
  )
}

function symbolNode(story: Story, symbol: string): StoryNode | undefined {
  return story.tree.find((n) => n.symbol === symbol)
}

/** The node whose symbol's lines hold a line range, the innermost when ranges nest. */
function lineNode(
  story: Story,
  locations: ReadonlyMap<string, Located>,
  path: string,
  side: string,
  start: number,
  end: number,
): StoryNode | undefined {
  let best: { node: StoryNode; span: number } | undefined
  for (const node of story.tree) {
    const at = node.symbol ? locations.get(node.symbol) : undefined
    if (!at?.lines || at.path !== path || at.side !== side) continue
    if (start > at.lines.end || end < at.lines.start) continue
    const span = at.lines.end - at.lines.start
    if (!best || span < best.span) best = { node, span }
  }
  if (best) return best.node
  // A story with no call graph (not on any path) holds its files whole
  return story.tree.find((n) => n.kind === 'FILES' && (story.files ?? []).includes(path))
}

/** The files a story covers: its symbols' and, for one not on any path, its own list. */
export function storyPaths(story: Story, locations: ReadonlyMap<string, Located>): Set<string> {
  const out = new Set(story.files ?? [])
  for (const node of story.tree) {
    const at = node.symbol ? locations.get(node.symbol) : undefined
    if (at) out.add(at.path)
  }
  return out
}

/**
 * The annotations of the page on a story's nodes (§4): a symbol ref on its node, an edge ref on the call it names
 * (or on the caller when the tree does not draw that call), a line ref on the node whose symbol holds it. Anything
 * else on the story's files goes under "Elsewhere". Each annotation is on a node once.
 */
export function placeAnnotations(
  story: Story,
  items: readonly Annotation[],
  locations: ReadonlyMap<string, Located>,
): Placement {
  const nodes = new Map<number, NodeAnnotations>()
  const elsewhere: Annotation[] = []
  const paths = storyPaths(story, locations)
  const put = (node: StoryNode, list: keyof NodeAnnotations, annotation: Annotation) => {
    let at = nodes.get(node.index)
    if (!at) nodes.set(node.index, (at = emptyNode()))
    if (!at[list].includes(annotation)) at[list].push(annotation)
  }
  for (const annotation of items) {
    if (NOT_ON_NODES.has(annotation.kind)) continue
    let placed = false
    let inStory = false
    for (const target of annotation.targets) {
      const { ref, resolved } = target
      if (ref.symbol && ref.callee) {
        const call = edgeNode(story, ref.symbol, ref.callee)
        const caller = call ? undefined : symbolNode(story, ref.symbol)
        if (call) put(call, 'onCall', annotation)
        else if (caller) put(caller, 'calls', annotation)
        if (call || caller) {
          placed = true
          continue
        }
      } else if (ref.symbol) {
        const node = symbolNode(story, ref.symbol)
        if (node) {
          put(node, 'here', annotation)
          placed = true
          continue
        }
      }
      if (resolved.state === 'LOST' || resolved.state === 'UNRESOLVED') continue
      const at = resolved.at ?? ref
      if (!at.path) continue
      if (paths.has(at.path)) inStory = true
      const lines = at.lines ?? { start: 1, end: Number.MAX_SAFE_INTEGER }
      const node = at.lines
        ? lineNode(story, locations, at.path, at.side, lines.start, lines.end)
        : story.tree.find((n) => n.kind === 'FILES' && (story.files ?? []).includes(at.path!))
      if (node) {
        put(node, 'here', annotation)
        placed = true
      }
    }
    if (!placed && inStory) elsewhere.push(annotation)
  }
  return { nodes, elsewhere }
}

/** Every annotation placed on a node, once. */
export function allPlaced(placement: Placement): Annotation[] {
  const out = new Set<Annotation>()
  for (const at of placement.nodes.values()) {
    for (const a of [...at.here, ...at.onCall, ...at.calls]) out.add(a)
  }
  return [...out]
}

const OPEN_STATES = new Set(['OPEN', 'REGRESSED'])

/** A story's open findings by severity: on its nodes and elsewhere on its files. */
export function storyCounts(placement: Placement): SeverityCounts {
  const counts: Record<string, number> = {}
  const seen = new Set<string>()
  for (const a of [...allPlaced(placement), ...placement.elsewhere]) {
    const severity = severityOf(a)
    if (!severity || seen.has(a.id) || !OPEN_STATES.has(a.status.state)) continue
    seen.add(a.id)
    counts[severity] = (counts[severity] ?? 0) + 1
  }
  return counts as SeverityCounts
}

/** A node's badges by kind (REF-3's tree badges): a count per kind that has one, the worst severity, the strongest tone. */
export function nodeBadges(list: readonly Annotation[]): KindCount[] {
  const kinds = new Map<string, KindCount>()
  const rank = { BLOCKER: 0, WARNING: 1, SUGGESTION: 2, NIT: 3 } as const
  for (const a of list) {
    if (!kindSpec(a.kind).renderers.TreeBadge) continue
    const severity = severityOf(a)
    const count = kinds.get(a.kind)
    if (!count) {
      kinds.set(a.kind, {
        kind: a.kind,
        count: 1,
        ...(severity ? { worst: severity } : {}),
        tone: a.status.tone,
      })
      continue
    }
    count.count += 1
    if (severity && (!count.worst || rank[severity] < rank[count.worst])) count.worst = severity
    count.tone = strongestTone([count.tone, a.status.tone])
  }
  return [...kinds.values()].sort((a, b) => kindSpec(a.kind).order - kindSpec(b.kind).order)
}

// ---------------------------------------------------------------- the agent's stage notes

/** The agent's notes at one node: on the method, on the call into it, on calls it makes the tree does not show. */
export interface NodeStageNotes {
  here: StageNote[]
  onCall: StageNote[]
  calls: StageNote[]
}

/**
 * The explanation's stage notes on a story's nodes (§7, REF-4): a note on its symbol's node, a note with an `edge` on
 * the call it names, or on its caller when the tree does not draw that call. A note on no node is counted, never shown
 * somewhere it does not belong.
 */
export function placeStageNotes(
  story: Story,
  explained: ExplanationStory | undefined,
): { nodes: Map<number, NodeStageNotes>; unplaced: StageNote[] } {
  const nodes = new Map<number, NodeStageNotes>()
  const unplaced: StageNote[] = []
  const put = (node: StoryNode, list: keyof NodeStageNotes, note: StageNote) => {
    let at = nodes.get(node.index)
    if (!at) nodes.set(node.index, (at = { here: [], onCall: [], calls: [] }))
    at[list].push(note)
  }
  for (const note of explained?.stageNotes ?? []) {
    if (note.edge) {
      const call = edgeNode(story, note.symbol, note.edge.callee)
      const caller = call ? undefined : symbolNode(story, note.symbol)
      if (call) put(call, 'onCall', note)
      else if (caller) put(caller, 'calls', note)
      else unplaced.push(note)
      continue
    }
    const node = symbolNode(story, note.symbol)
    if (node) put(node, 'here', note)
    else unplaced.push(note)
  }
  return { nodes, unplaced }
}

/** One run of an agent text: plain text, a citation Skeptic resolved, or a marker whose citation was dropped. */
export type Segment =
  | { kind: 'text'; text: string }
  | { kind: 'ref'; n: number; ref: CodeRef }
  | { kind: 'dropped'; n: number }

const MARKER = /\[\[(\d{1,3})\]\]/g

/**
 * An agent text cut at its `[[n]]` markers (code-refs §5.2): a marker is a link only when the explanation stores a
 * ref of that number, which Skeptic built from the index. Any other marker reads "(reference dropped)". A `path:line`
 * in the prose stays prose: nothing is parsed out of the text.
 */
export function splitCitations(text: string, refs: readonly Citation[] | undefined): Segment[] {
  const byNumber = new Map<number, CodeRef>()
  for (const c of refs ?? []) {
    const ref = parseCodeRef(c.ref.text)
    if (ref) byNumber.set(c.n, ref)
  }
  const out: Segment[] = []
  let last = 0
  for (const match of text.matchAll(MARKER)) {
    const at = match.index
    if (at > last) out.push({ kind: 'text', text: text.slice(last, at) })
    const n = Number(match[1])
    const ref = byNumber.get(n)
    out.push(ref ? { kind: 'ref', n, ref } : { kind: 'dropped', n })
    last = at + match[0].length
  }
  if (last < text.length) out.push({ kind: 'text', text: text.slice(last) })
  return out
}

/**
 * Why an explanation no longer matches the PR: the server's reasons, and a new push when its head is not the PR's
 * latest even before the server says so.
 */
export function outOfDateReasons(explanation: Explanation, head: string | undefined): OutOfDate[] {
  const reasons = [...explanation.outOfDate]
  if (head && explanation.head !== head && !reasons.includes('HEAD_CHANGED')) {
    reasons.unshift('HEAD_CHANGED')
  }
  return reasons
}

/** An explanation the agent is still writing. */
export function isRunning(explanation: Explanation | undefined): boolean {
  return explanation?.status === 'REQUESTED' || explanation?.status === 'RUNNING'
}

// ---------------------------------------------------------------- the map

/** The map's node id of a tree node: its symbol, or a run or files id of its own. */
export function mapId(story: Story, node: StoryNode): string {
  if (node.symbol) return node.symbol
  return `${node.kind === 'FOLDED' ? 'run' : 'files'}:${story.id}:${node.index}`
}

const EDGE_CONFIDENCE: Record<NonNullable<StoryNode['edge']>, FlowEdge['confidence']> = {
  RESOLVED: 'RESOLVED',
  BY_NAME: 'NAME',
  OVERLAY: 'NAME',
}

/**
 * A story's map (§3 step 2, §7): UI-5's single-story graph, top to bottom, for each path of the tree from the root to
 * a leaf, joined into one drawing. Folded runs and cross-cutting wrappers are one node each, as the tree has them, by-
 * name and overlay calls are dashed, and the findings placed on a node are its badges.
 */
export function storyMap(
  story: Story,
  options: {
    locations: ReadonlyMap<string, Located>
    findings?: ReadonlyMap<number, NodeFinding[]>
  },
): FlowGraph | undefined {
  if (story.tree.length === 0) return undefined
  const children = childrenOf(story)
  const nodes: FlowNode[] = story.tree.map((node) => {
    const id = mapId(story, node)
    const at = node.symbol ? options.locations.get(node.symbol) : undefined
    const change: ChangeKind = node.changed ? flowChangeKind(node.changeKinds) : 'unchanged'
    const entry = node.parent === undefined && story.entryPoint ? story.entryPoint : undefined
    return {
      id,
      label: entry ? entry.displayName : node.label,
      // A fold names the calls it stands for, as UI-5's own folds do
      symbolLabel: node.symbol
        ? shortSymbol(node.symbol)
        : node.folded?.length
          ? node.folded.map(shortSymbol).join(' > ')
          : node.label,
      ...(entry ? { entry } : {}),
      focus: false,
      change: change === 'unchanged' && node.changed ? 'modified' : change,
      ...(node.kind === 'CROSS_CUTTING'
        ? { crossCutting: node.wraps !== undefined ? { wraps: node.wraps } : {} }
        : {}),
      findings: options.findings?.get(node.index) ?? [],
      ...(at && at.side === 'HEAD'
        ? { location: { path: at.path, ...(at.lines ? { lines: at.lines } : {}) } }
        : {}),
      loaded: { callers: true, callees: true },
      ...(node.kind === 'FOLDED' && node.folded?.length ? { run: [...node.folded] } : {}),
    }
  })
  const edges: FlowEdge[] = story.tree.flatMap((node) => {
    const parent = nodeAt(story, node.parent)
    if (!parent) return []
    const source = mapId(story, parent)
    const target = mapId(story, node)
    return [
      {
        id: `${source}->${target}`,
        source,
        target,
        kind: 'call',
        change: 'same',
        confidence: EDGE_CONFIDENCE[node.edge ?? 'RESOLVED'],
        ...(node.via ? { via: node.via } : {}),
      },
    ]
  })
  // One path per leaf, from the root down
  const paths = story.tree
    .filter((n) => (children.get(n.index) ?? []).length === 0)
    .map((leaf) => {
      const chain: StoryNode[] = []
      for (let n: StoryNode | undefined = leaf; n; n = nodeAt(story, n.parent)) {
        if (chain.includes(n)) break
        chain.unshift(n)
      }
      return {
        id: `${story.id}:${leaf.index}`,
        entry: story.entryPoint ?? {
          symbol: mapId(story, chain[0]),
          kind: 'MAIN',
          displayName: story.title,
          crossCutting: false,
        },
        symbols: chain.map((n) => mapId(story, n)),
        sites: [],
      }
    }) as FlowGraph['paths']
  const graph: FlowGraph = {
    focus: mapId(story, story.tree[0]),
    nodes,
    edges,
    paths,
    elsewhere: [],
    truncated: false,
  }
  // The tree is folded already: UI-5's graph of each path keeps every node, and the paths join into one drawing. An
  // edge keeps the tree's provenance, into and out of a fold too
  const own = new Map(edges.map((e) => [`${e.source}->${e.target}`, e]))
  const joined = new Map<string, FlowNode>()
  const joinedEdges = new Map<string, FlowEdge>()
  for (const path of paths) {
    const one = storyGraph(graph, path.id, Number.MAX_SAFE_INTEGER)
    one?.nodes.forEach((n) => joined.set(n.id, joined.get(n.id) ?? n))
    one?.edges.forEach((e) => {
      const edge = own.get(`${e.source}->${e.target}`) ?? e
      joinedEdges.set(edge.id, joinedEdges.get(edge.id) ?? edge)
    })
  }
  return { ...graph, nodes: [...joined.values()], edges: [...joinedEdges.values()] }
}

// ---------------------------------------------------------------- the diff and the code

/** A place in the diff or the code: a line of a file on one side. */
export interface Cursor {
  path: string
  line: number
  side: 'HEAD' | 'BASE'
}

/** The node whose symbol holds a place in the code, the innermost: what the diff's cursor is in (§7, three-way sync). */
export function enclosingNode(
  story: Story,
  locations: ReadonlyMap<string, Located>,
  cursor: Cursor,
): StoryNode | undefined {
  return lineNode(story, locations, cursor.path, cursor.side, cursor.line, cursor.line)
}

/** The most lines the step view shows of one change: the rest is in the diff. */
export const STEP_LINES = 80

/**
 * The change at a step (§3 step 3): the diff's hunks that touch the symbol's lines on its side, cut at `STEP_LINES`.
 * Without known lines, the file's first hunks.
 */
export function hunksAt(
  diff: FileDiff | undefined,
  at: Located | undefined,
): { lines: DiffLine[]; cut: boolean } {
  if (!diff) return { lines: [], cut: false }
  const touching = diff.hunks.filter((h) => {
    if (!at?.lines) return true
    const start = at.side === 'HEAD' ? h.headStart : h.baseStart
    const count = at.side === 'HEAD' ? h.headCount : h.baseCount
    const end = start + Math.max(count, 1) - 1
    return start <= at.lines.end && end >= at.lines.start
  })
  const lines = touching.flatMap((h) => h.lines)
  return { lines: lines.slice(0, STEP_LINES), cut: lines.length > STEP_LINES }
}

/** The review file's Summary section, for the end of the tour (§3 step 6). Untrusted Markdown. */
export function reviewSummary(raw: string | undefined): string | undefined {
  if (!raw) return undefined
  const lines = raw.split('\n')
  const start = lines.findIndex((l) => /^#{1,3}\s+Summary\s*$/i.test(l.trim()))
  if (start < 0) return undefined
  const rest = lines.slice(start + 1)
  const end = rest.findIndex((l) => /^#{1,3}\s+\S/.test(l.trim()))
  const text = (end < 0 ? rest : rest.slice(0, end)).join('\n').trim()
  return text === '' ? undefined : text
}
