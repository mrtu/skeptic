import type { Annotation } from '../annotations'
import { entryKindLabel, shortSymbol } from '../code/symbols'
import type {
  CallSite,
  CallSites,
  Confidence,
  CrossCuttingAnswer,
  EntryPaths,
  EntryPoint,
  Finding,
  GraphDiff,
  LineRange,
  ReferenceKind,
  Severity,
} from './types'

/**
 * The Flow view's data model (DESIGN §11.2), pure and without React: nodes and edges built from the code API's
 * answers, in the order they came, so the same answers always give the same graph. The layout (`layout.ts`) and the
 * canvas read it, and Explain mode (UI-9) builds its single-story map from it with `storyGraph`.
 *
 * Symbol ids, display names and finding titles are untrusted: the model keeps them as strings and the canvas
 * renders them as text nodes only.
 */

/** How a symbol changed in the PR. ANA-2's bundle will give it per symbol; the graph diff is the fallback. */
export type ChangeKind = 'added' | 'modified' | 'deleted' | 'unchanged'

/** An edge the PR added, removed, or left as it was. */
export type EdgeChange = 'added' | 'removed' | 'same'

/** A call, or a wrapper around an entry point (IDX-2's `detail.wrapper`). */
export type EdgeKind = 'call' | 'wraps'

/** Where a symbol is, so a selection can move the diff pane. `lines` only when the range is known. */
export interface SymbolLocation {
  path: string
  lines?: LineRange
  /** A line known to be inside the symbol (a call it makes), when its range is not known. */
  line?: number
}

export interface NodeFinding {
  key: string
  fileId?: string
  severity: Severity
  title: string
}

/**
 * A cross-cutting symbol (DESIGN §9.5, GRF-2): a wrapper, filter or error handler that stands for many entry points
 * and is never traced below. `wraps` is GRF-2's count, absent until an answer gave one.
 */
export interface CrossCutting {
  wraps?: number
  kind?: string
  /** GRF-2's sentence on what the count means. Untrusted text: shown as text. */
  note?: string
}

export interface FlowNode {
  /** The symbol id. */
  id: string
  /** The entry point's display name, or the short symbol. */
  label: string
  /** The short symbol, always. */
  symbolLabel: string
  entry?: EntryPoint
  focus: boolean
  change: ChangeKind
  crossCutting?: CrossCutting
  findings: NodeFinding[]
  location?: SymbolLocation
  /** Whether its callers and callees were asked for, so "expand" offers only what is new. */
  loaded: { callers: boolean; callees: boolean }
  /** Explain's folded run of unchanged calls: the symbols this one node stands for. */
  run?: string[]
  /** Annotations on the symbol (REF-5): graph and stage notes as labels, other kinds as chips. */
  marks?: GraphMark[]
}

/** How the Flow view draws an annotation's kind: a chip with a count, or a label with its text. */
export type MarkSurface = 'chip' | 'label'

/**
 * One annotation target drawn on the graph (`docs/design/code-refs-and-annotations.md` §4): a method's note on its
 * node, a call's note on its edge. The annotation's title is untrusted: the canvas renders it as text only.
 */
export interface GraphMark {
  annotation: Annotation
  /** The index of the target in `annotation.targets` that put it here. */
  target: number
  surface: MarkSurface
}

export interface FlowEdge {
  id: string
  source: string
  target: string
  kind: EdgeKind
  change: EdgeChange
  confidence?: Confidence
  refKind?: ReferenceKind
  /** For a dispatch edge, the method the source actually calls. */
  via?: string
  /** Where the call is, when an answer named its site: the file and line in the caller. */
  site?: { path: string; line: number }
  /** Annotations on the call (REF-5): its graph notes and stage notes as labels. */
  marks?: GraphMark[]
}

/** One traced path, from an entry point down to the symbol it was traced to. */
export interface FlowPath {
  id: string
  entry: EntryPoint
  /** Entry point first. */
  symbols: string[]
  sites: CallSite[]
}

export interface FlowGraph {
  focus: string
  nodes: FlowNode[]
  edges: FlowEdge[]
  paths: FlowPath[]
  /** Findings whose anchor falls in no node: listed, never dropped. */
  elsewhere: NodeFinding[]
  /** Some answer stopped at a limit. */
  truncated: boolean
}

/** One answer of the code API, about one symbol, in the order the view asked. */
export type GraphAnswer =
  | { kind: 'entryPaths'; symbol: string; answer: EntryPaths }
  | { kind: 'callers'; symbol: string; answer: CallSites }
  | { kind: 'callees'; symbol: string; answer: CallSites }

export interface GraphInput {
  focus: string
  answers: readonly GraphAnswer[]
  diff?: GraphDiff
  /** Change kinds per symbol, from the plan when it has them. Win over the graph diff's guess. */
  changeKinds?: Readonly<Record<string, ChangeKind>>
  findings?: readonly Finding[]
  /** Symbol ranges when the host knows them. Used for findings and for the diff pane. */
  locations?: Readonly<Record<string, SymbolLocation>>
  /** What GRF-2 said of symbols asked about apart from the drawing, such as a wrapper's count. */
  crossCutting?: Readonly<Record<string, CrossCutting>>
}

/**
 * GRF-2's `crossCutting` of an answer (`EntryPaths` and `CallSites`), read defensively. `symbol` is the
 * cross-cutting symbol it names: for an entry-paths answer that may be the nearest one above the symbol asked about,
 * the search having climbed into it and stopped there.
 */
export function crossCuttingOf(
  answer: EntryPaths | CallSites,
  asked: string,
): CrossCuttingAnswer | undefined {
  const value: unknown = answer.crossCutting
  if (value === null || typeof value !== 'object') return undefined
  const { wraps, kind, symbol, note } = value as Record<string, unknown>
  return {
    symbol: typeof symbol === 'string' && symbol !== '' ? symbol : asked,
    ...(typeof wraps === 'number' ? { wraps } : {}),
    ...(typeof kind === 'string' ? { kind } : {}),
    ...(typeof note === 'string' && note !== '' ? { note } : {}),
  }
}

/** What a cross-cutting symbol affects, in words. */
export function crossCuttingText(cut: CrossCutting): string {
  const kind = cut.kind ?? ''
  if (/FILTER|ERROR|HANDLER/i.test(kind)) return 'affects every matching request'
  const count = cut.wraps !== undefined ? ` (${cut.wraps})` : ''
  if (/GRAPHQL|WRAPPER/i.test(kind) || kind === '')
    return `affects every GraphQL field it wraps${count}`
  return `affects every entry point it wraps${count}`
}

const edgeId = (source: string, target: string, kind: EdgeKind) => `${kind}:${source}->${target}`

const IGNORED_STATUSES: ReadonlySet<Finding['status']> = new Set(['VOIDED', 'NOT_RELEVANT'])

/** Builds the graph from the answers in order, then applies the diff, the change kinds and the findings. */
export function buildGraph(input: GraphInput): FlowGraph {
  const nodes = new Map<string, FlowNode>()
  const edges = new Map<string, FlowEdge>()
  const paths: FlowPath[] = []
  const pathIds = new Set<string>()
  const crossCut = new Map<string, CrossCutting>()
  let truncated = false

  const node = (id: string): FlowNode => {
    let n = nodes.get(id)
    if (!n) {
      const label = shortSymbol(id)
      n = {
        id,
        label,
        symbolLabel: label,
        focus: id === input.focus,
        change: 'unchanged',
        findings: [],
        loaded: { callers: false, callees: false },
      }
      nodes.set(id, n)
    }
    return n
  }

  const markCut = (id: string, cut: CrossCutting) => {
    const known = crossCut.get(id) ?? {}
    crossCut.set(id, {
      ...known,
      ...(cut.wraps !== undefined ? { wraps: cut.wraps } : {}),
      ...(cut.kind !== undefined ? { kind: cut.kind } : {}),
      ...(cut.note !== undefined ? { note: cut.note } : {}),
    })
  }

  const entryNode = (entry: EntryPoint) => {
    const n = node(entry.symbol)
    n.entry = entry
    n.label = entry.displayName
    if (entry.crossCutting) markCut(entry.symbol, { kind: entry.kind })
    // GraphQL kinds name their registration call in `at`, the others their declaration
    const at = entry.detail?.at
    if (at && !entry.kind.startsWith('GRAPHQL') && !n.location) {
      const colon = at.lastIndexOf(':')
      const line = Number(at.slice(colon + 1))
      if (colon > 0 && Number.isInteger(line)) n.location = { path: at.slice(0, colon), line }
    }
    const wrapper = entry.detail?.wrapper
    if (wrapper && wrapper !== entry.symbol) {
      node(wrapper)
      markCut(wrapper, { kind: 'GRAPHQL_WRAPPER' })
      edge(wrapper, entry.symbol, 'wraps')
    }
    return n
  }

  const edge = (source: string, target: string, kind: EdgeKind, site?: CallSite) => {
    const id = edgeId(source, target, kind)
    if (!edges.has(id)) {
      edges.set(id, {
        id,
        source,
        target,
        kind,
        change: 'same',
        ...(site ? { confidence: site.confidence, refKind: site.kind } : {}),
        ...(site?.via ? { via: site.via } : {}),
        ...(site ? { site: { path: site.path, line: site.line } } : {}),
      })
    }
  }

  const addSite = (site: CallSite) => {
    const caller = node(site.caller)
    node(site.callee)
    if (site.callerEntryPoint) entryNode(site.callerEntryPoint)
    // The call is inside the caller: its file, and a line inside it
    if (!caller.location) caller.location = { path: site.path, line: site.line }
    edge(site.caller, site.callee, 'call', site)
  }

  node(input.focus)
  for (const { kind, symbol, answer } of input.answers) {
    truncated ||= answer.truncated
    const cut = crossCuttingOf(answer, symbol)
    const target = node(symbol)
    if (cut) {
      node(cut.symbol)
      markCut(cut.symbol, cut)
      // The search climbed into a cross-cutting symbol and stopped there: the symbol runs under it
      if (cut.symbol !== symbol) edge(cut.symbol, symbol, 'wraps')
    }
    if (kind === 'entryPaths') {
      for (const path of answer.paths) {
        entryNode(path.entryPoint)
        path.steps.forEach(addSite)
        const symbols = [path.entryPoint.symbol, ...path.steps.map((s) => s.callee)]
        const id = `${path.entryPoint.symbol} > ${symbols[symbols.length - 1]}`
        if (!pathIds.has(id)) {
          pathIds.add(id)
          paths.push({ id, entry: path.entryPoint, symbols, sites: path.steps })
        }
      }
      target.loaded.callers = true
    } else if (kind === 'callers') {
      // A cross-cutting symbol is never traced below: its count stands for its callers (GRF-2)
      if (!cut || cut.symbol !== symbol) answer.sites.forEach(addSite)
      target.loaded.callers = true
    } else {
      answer.sites.forEach(addSite)
      target.loaded.callees = true
    }
  }

  applyDiff(input.diff, nodes, edges, node, edge)
  for (const [id, cut] of Object.entries(input.crossCutting ?? {})) {
    if (nodes.has(id)) markCut(id, cut)
  }

  for (const [id, cut] of crossCut) {
    const n = nodes.get(id)
    if (n) n.crossCutting = cut
  }

  // Change kinds: the plan's when given, else the graph diff's guess (a symbol whose calls changed was modified)
  const guessed = new Set<string>()
  for (const e of edges.values())
    if (e.change !== 'same' && e.kind === 'call') guessed.add(e.source)
  for (const n of nodes.values()) {
    const given = input.changeKinds?.[n.id]
    n.change = given ?? (guessed.has(n.id) ? 'modified' : 'unchanged')
    const location = input.locations?.[n.id]
    if (location) n.location = location
  }

  const elsewhere = placeFindings(input.findings ?? [], nodes)
  return {
    focus: input.focus,
    nodes: [...nodes.values()],
    edges: [...edges.values()],
    paths,
    elsewhere,
    truncated,
  }
}

function applyDiff(
  diff: GraphDiff | undefined,
  nodes: Map<string, FlowNode>,
  edges: Map<string, FlowEdge>,
  node: (id: string) => FlowNode,
  edge: (source: string, target: string, kind: EdgeKind) => void,
) {
  if (!diff || diff.notReady.length > 0) return
  const mark = (list: GraphDiff['added'], change: EdgeChange) => {
    for (const e of list) {
      // Only edges that touch what is drawn: the graph diff is not the graph
      if (!nodes.has(e.from) && !nodes.has(e.to)) continue
      node(e.from)
      node(e.to)
      edge(e.from, e.to, 'call')
      const drawn = edges.get(edgeId(e.from, e.to, 'call'))!
      drawn.change = change
      drawn.refKind ??= e.kind
    }
  }
  mark(diff.added, 'added')
  mark(diff.removed, 'removed')
}

const within = (line: number, range: LineRange) => line >= range.start && line <= range.end
const overlaps = (a: LineRange, b: LineRange) => a.start <= b.end && b.start <= a.end

/**
 * Puts each finding on the node its primary anchor falls in (explain-mode §4): a node whose range holds the
 * anchor, else a node a flow step of the finding names at the anchor's lines. Anything else is returned, to be
 * listed as "elsewhere", never dropped.
 */
function placeFindings(findings: readonly Finding[], nodes: Map<string, FlowNode>): NodeFinding[] {
  const elsewhere: NodeFinding[] = []
  for (const finding of findings) {
    if (IGNORED_STATUSES.has(finding.status)) continue
    const badge: NodeFinding = {
      key: finding.key,
      ...(finding.fileId ? { fileId: finding.fileId } : {}),
      severity: finding.severity,
      title: finding.title,
    }
    const anchor = finding.anchors.find((a) => a.role === 'PRIMARY') ?? finding.anchors[0]
    let home: FlowNode | undefined
    if (anchor) {
      home = [...nodes.values()].find(
        (n) =>
          n.location?.lines !== undefined &&
          n.location.path === anchor.path &&
          overlaps(n.location.lines, anchor.lines),
      )
      if (!home) {
        const step = finding.flow.find(
          (s) =>
            s.symbol !== undefined &&
            nodes.has(s.symbol) &&
            s.path === anchor.path &&
            s.line !== undefined &&
            within(s.line, anchor.lines),
        )
        home = step?.symbol !== undefined ? nodes.get(step.symbol) : undefined
      }
    }
    if (home) home.findings.push(badge)
    else elsewhere.push(badge)
  }
  return elsewhere
}

// ------------------------------------------------------------------ annotations (REF-5)

/** The graph with its annotations: the marks on nodes and edges, and the ones whose symbol or call is not drawn. */
export interface MarkedGraph extends FlowGraph {
  /** Notes on a symbol or call the graph does not draw: listed beside it, never dropped. */
  unplaced: GraphMark[]
}

/**
 * Puts each annotation target on the graph (§3.2, §4): one on a symbol (a method's note, a stage note, an impacted
 * point) on its node, one on a call (`symbol` calling `callee`) on its edge, one on lines on the node whose range holds
 * them. `surfaceOf` is the registry's drawing per kind: a kind it says is off is not drawn (findings have their own
 * severity chips, story nodes are the nodes). A target the code moved is drawn where it is now, one gone is not, and a
 * symbol or call not drawn is returned as unplaced. An annotation shows once per node or edge.
 */
export function placeAnnotations(
  graph: FlowGraph,
  items: readonly Annotation[],
  surfaceOf: (kind: string) => MarkSurface | 'off',
): MarkedGraph {
  const nodes = new Map(graph.nodes.map((n) => [n.id, { ...n, marks: [] as GraphMark[] }]))
  const edges = new Map(graph.edges.map((e) => [e.id, { ...e, marks: [] as GraphMark[] }]))
  const unplaced: GraphMark[] = []
  for (const annotation of items) {
    const surface = surfaceOf(annotation.kind)
    if (surface === 'off') continue
    const placed = new Set<string>()
    let missed: GraphMark | undefined
    annotation.targets.forEach((target, index) => {
      if (target.resolved.state === 'LOST') return
      const at = target.resolved.at ?? target.ref
      const symbol = at.symbol ?? target.ref.symbol
      const callee = at.callee ?? target.ref.callee
      const mark: GraphMark = { annotation, target: index, surface }
      if (symbol !== undefined && callee !== undefined) {
        const edge = edges.get(edgeId(symbol, callee, 'call'))
        if (edge) {
          if (!placed.has(edge.id)) edge.marks.push(mark)
          placed.add(edge.id)
        } else missed ??= mark
        return
      }
      if (symbol !== undefined) {
        const node = nodes.get(symbol)
        if (node) {
          if (!placed.has(node.id)) node.marks.push(mark)
          placed.add(node.id)
        } else missed ??= mark
        return
      }
      const lines = at.lines
      if (!at.path || !lines) return
      for (const node of nodes.values()) {
        const range = node.location?.lines
        if (range && node.location!.path === at.path && overlaps(range, lines)) {
          if (!placed.has(node.id)) node.marks.push(mark)
          placed.add(node.id)
        }
      }
    })
    if (placed.size === 0 && missed) unplaced.push(missed)
  }
  return {
    ...graph,
    nodes: graph.nodes.map((n) => {
      const marked = nodes.get(n.id)!
      return marked.marks.length > 0 ? marked : n
    }),
    edges: graph.edges.map((e) => {
      const marked = edges.get(e.id)!
      return marked.marks.length > 0 ? marked : e
    }),
    unplaced,
  }
}

/** The labels of a node or edge (graph and stage notes), in the order the page gave them. */
export const labelsOf = (marks: readonly GraphMark[] | undefined) =>
  (marks ?? []).filter((m) => m.surface === 'label')

/** The chips of a node: one per kind, with how many of that kind are on it. */
export function chipsOf(
  marks: readonly GraphMark[] | undefined,
): { kind: string; marks: GraphMark[] }[] {
  const byKind = new Map<string, GraphMark[]>()
  for (const m of marks ?? []) {
    if (m.surface !== 'chip') continue
    byKind.set(m.annotation.kind, [...(byKind.get(m.annotation.kind) ?? []), m])
  }
  return [...byKind].map(([kind, list]) => ({ kind, marks: list }))
}

/** The most label rows a node shows under its name: one or two notes, or one and "N more". */
export const MAX_LABEL_ROWS = 2

/** How many label rows a node shows: its height grows by one row each (`layout.ts`). */
export const labelRows = (node: Pick<FlowNode, 'marks'>) =>
  Math.min(MAX_LABEL_ROWS, labelsOf(node.marks).length)

// ------------------------------------------------------------------ states

export type FlowState =
  | { kind: 'loading' }
  | { kind: 'error'; text: string }
  | { kind: 'not-ready'; state: 'NOT_INDEXED' | 'INDEXING' | 'FAILED' | 'UNKNOWN'; text: string }
  | { kind: 'cross-cutting'; text: string }
  | { kind: 'empty'; title: string; reasons: string[] }
  | { kind: 'paths'; count: number }

/** Why an empty search is not dead code, when the app sent no reasons of its own (DESIGN §9.4). */
export const FALLBACK_REASONS = [
  'Not proof of dead code: the index sees only calls written in Java source at this commit.',
  'Reflection, Spring or framework wiring and unresolved types all call code without a call edge.',
]

export const TRUNCATED_NOTE =
  'The search stopped at its size or time limit, so more entry points may reach this symbol than are shown.'

export const MAIN_ONLY_NOTE =
  'Only main entry points are recorded at this commit, so GraphQL, REST and the other server entry points are missing.'

/**
 * What the canvas says about the focus symbol's entry paths, before anything is drawn. Never an empty canvas
 * without a reason.
 */
export function flowState(answer: EntryPaths | undefined, symbol: string): FlowState {
  if (!answer) return { kind: 'loading' }
  const commit = answer.index.commit.slice(0, 10)
  switch (answer.index.state) {
    case 'NOT_INDEXED':
      return {
        kind: 'not-ready',
        state: 'NOT_INDEXED',
        text: `Commit ${commit} is not indexed, so there is no call graph to draw. This says nothing about the code.`,
      }
    case 'INDEXING':
      return {
        kind: 'not-ready',
        state: 'INDEXING',
        text: `Commit ${commit} is being indexed. The flow appears when it finishes.`,
      }
    case 'FAILED':
      return {
        kind: 'not-ready',
        state: 'FAILED',
        text: `Indexing commit ${commit} failed, so there is no call graph to draw.`,
      }
    case 'UNKNOWN':
      return {
        kind: 'not-ready',
        state: 'UNKNOWN',
        text: 'The index was too busy to answer. Try again in a moment.',
      }
    case 'READY':
      break
  }
  const cut = crossCuttingOf(answer, symbol)
  if (cut && cut.symbol === symbol) {
    return {
      kind: 'cross-cutting',
      text: `${shortSymbol(symbol)} is cross-cutting: it ${crossCuttingText(cut)}. Paths through it are not traced.`,
    }
  }
  if (cut && answer.paths.length === 0) {
    return { kind: 'cross-cutting', text: runsUnderText(symbol, cut) }
  }
  if (answer.paths.length === 0) {
    return {
      kind: 'empty',
      title: 'No entry point reaches this symbol',
      reasons:
        answer.emptyReasons && answer.emptyReasons.length > 0
          ? answer.emptyReasons
          : FALLBACK_REASONS,
    }
  }
  return { kind: 'paths', count: answer.paths.length }
}

/** Notes to show beside the paths: truncation, a main-only index and its coverage notes. */
export function flowNotes(answer: EntryPaths | undefined, graph?: FlowGraph): string[] {
  if (!answer || answer.index.state !== 'READY') return []
  const notes: string[] = []
  if (answer.truncated || graph?.truncated) notes.push(TRUNCATED_NOTE)
  const kinds = answer.entryPointKinds
  const mainOnly = kinds !== undefined && kinds.every((k) => k === 'MAIN')
  if (mainOnly || (answer.coverageNotes?.length ?? 0) > 0) notes.push(MAIN_ONLY_NOTE)
  notes.push(...(answer.coverageNotes ?? []))
  const cut = crossCuttingOf(answer, answer.symbol)
  if (cut && cut.symbol !== answer.symbol && answer.paths.length > 0)
    notes.push(runsUnderText(answer.symbol, cut))
  return notes
}

/** A symbol below a cross-cutting one: the search stopped there (GRF-2). */
function runsUnderText(symbol: string, cut: CrossCuttingAnswer): string {
  return `${shortSymbol(symbol)} runs inside ${shortSymbol(cut.symbol)}, which ${crossCuttingText(cut)}. The search stopped there, so those entry points are counted, not traced.`
}

/** "GraphQL mutation" for an entry node's kind, for its subtitle. */
export const entryKind = (entry: EntryPoint) => entryKindLabel(entry.kind)

// ------------------------------------------------------------------ Explain: one story

export type RunItem = { symbol: string } | { run: string[] }

/**
 * A path with runs of more than `keep` unchanged symbols in a row folded into one item (explain-mode §3): the entry
 * point and the last symbol always stay.
 */
export function foldRuns(
  symbols: readonly string[],
  changed: (symbol: string) => boolean,
  keep = 2,
): RunItem[] {
  const items: RunItem[] = []
  let run: string[] = []
  const flush = () => {
    if (run.length > keep) items.push({ run })
    else run.forEach((symbol) => items.push({ symbol }))
    run = []
  }
  symbols.forEach((symbol, i) => {
    const end = i === 0 || i === symbols.length - 1
    if (!end && !changed(symbol)) {
      run.push(symbol)
      return
    }
    flush()
    items.push({ symbol })
  })
  flush()
  return items
}

/**
 * One path of the graph as its own graph, for Explain's map: its nodes with their badges, unchanged runs folded
 * into one node ("3 calls"), edges between consecutive items. Lay it out with direction `DOWN`.
 */
export function storyGraph(graph: FlowGraph, pathId: string, keep = 2): FlowGraph | undefined {
  const path = graph.paths.find((p) => p.id === pathId)
  if (!path) return undefined
  const byId = new Map(graph.nodes.map((n) => [n.id, n]))
  const changed = (s: string) => {
    const n = byId.get(s)
    return n !== undefined && (n.change !== 'unchanged' || n.focus || n.findings.length > 0)
  }
  const items = foldRuns(path.symbols, changed, keep)
  const nodes: FlowNode[] = items.map((item) => {
    if ('symbol' in item) return { ...byId.get(item.symbol)! }
    return {
      id: `run:${item.run[0]}`,
      label: `${item.run.length} calls`,
      symbolLabel: item.run.map(shortSymbol).join(' > '),
      focus: false,
      change: 'unchanged',
      findings: [],
      loaded: { callers: true, callees: true },
      run: item.run,
    }
  })
  const edgeOf = new Map(graph.edges.map((e) => [`${e.source}->${e.target}`, e]))
  const edges: FlowEdge[] = []
  for (let i = 1; i < nodes.length; i++) {
    const source = nodes[i - 1]
    const target = nodes[i]
    const real =
      source.run === undefined && target.run === undefined
        ? edgeOf.get(`${source.id}->${target.id}`)
        : undefined
    edges.push(
      real ?? {
        id: edgeId(source.id, target.id, 'call'),
        source: source.id,
        target: target.id,
        kind: 'call',
        change: 'same',
      },
    )
  }
  return { focus: graph.focus, nodes, edges, paths: [path], elsewhere: [], truncated: false }
}

// ------------------------------------------------------------------ Record this path

export const NOTE_MAX = 200
export const TITLE_MAX = 200

/** The module a path belongs to: its first directory, `polymon` for `polymon/src/...`. */
export function moduleOf(path: string): string {
  const slash = path.indexOf('/')
  return slash > 0 ? path.slice(0, slash) : ''
}

/** The module to prefill for a path: the module of the entry point's file, else of the first step. */
export function pathModule(path: FlowPath): string {
  return path.sites.length > 0 ? moduleOf(path.sites[0].path) : ''
}

export interface RecordForm {
  title: string
  module: string
  /** One per symbol of the path, entry point first. */
  notes: string[]
}

/**
 * The `NewFlow` for a path: one step per symbol, entry point first. A step is at the call it makes, so the last
 * step, the symbol the path was traced to, has a location only when the graph knows its range.
 */
export function toNewFlow(
  path: FlowPath,
  form: RecordForm,
  commit: string,
  locations: (symbol: string) => SymbolLocation | undefined = () => undefined,
) {
  const steps = path.symbols.map((symbol, i) => {
    const site = path.sites[i]
    const note = (form.notes[i] ?? '').trim()
    if (site) return { symbol, path: site.path, line: site.line, note, computed: true }
    const at = locations(symbol)
    const line = at?.lines?.start ?? at?.line
    return {
      symbol,
      ...(at ? { path: at.path } : {}),
      ...(line !== undefined ? { line } : {}),
      note,
      computed: true,
    }
  })
  return { module: form.module.trim(), title: form.title.trim(), commit, steps }
}

/** What is wrong with the form before it is sent, in plain words. The server checks again. */
export function formErrors(path: FlowPath, form: RecordForm): string[] {
  const errors: string[] = []
  const title = form.title.trim()
  if (title.length === 0) errors.push('The question needs a title.')
  if (title.length > TITLE_MAX) errors.push(`The title is over ${TITLE_MAX} characters.`)
  if (form.module.trim().length === 0) errors.push('Choose a module.')
  if (path.symbols.length < 2) errors.push('A flow needs at least two steps.')
  form.notes.forEach((note, i) => {
    if (note.trim().length > NOTE_MAX)
      errors.push(`Step ${i + 1}'s note is over ${NOTE_MAX} characters.`)
  })
  return errors
}
