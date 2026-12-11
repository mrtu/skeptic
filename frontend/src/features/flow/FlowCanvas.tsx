import {
  Controls,
  Handle,
  MarkerType,
  Position,
  ReactFlow,
  ReactFlowProvider,
  useReactFlow,
  type Edge,
  type Node,
  type NodeProps,
} from '@xyflow/react'
import '@xyflow/react/dist/base.css'
import {
  createContext,
  useContext,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
  type Ref,
} from 'react'
import { CountChips, describeCounts, IconButton, useTheme, type SeverityCounts } from '../../ui'
import { shortSymbol } from '../code/symbols'
import { workerElk } from './elk'
import {
  NODE_HEIGHT,
  NODE_WIDTH,
  layoutGraph,
  type Direction,
  type ElkLike,
  type Positions,
} from './layout'
import {
  crossCuttingText,
  entryKind,
  type ChangeKind,
  type FlowEdge,
  type FlowGraph,
  type FlowNode,
} from './model'
import './flow.css'

/** What a host can do to the canvas: Explain's call tree and the diff drive it through this (explain-mode §7). */
export interface FlowHandle {
  /** Pans to the node of `symbolId` and highlights it for a moment. False when it is not drawn. */
  reveal(symbolId: string): boolean
  /** Fits the whole graph in view. */
  fit(): void
}

export type ExpandSide = 'callers' | 'callees'

export interface FlowCanvasProps {
  graph: FlowGraph
  direction?: Direction
  /** The selected node, controlled by the host. */
  selectedSymbolId?: string
  onSelect?: (symbolId: string) => void
  onExpand?: (symbolId: string, side: ExpandSide) => void
  /** Symbols whose expansion is loading. */
  pending?: ReadonlySet<string>
  /** ELK to lay out with: the shared worker by default, the bundled ELK in tests. */
  elk?: ElkLike
  ref?: Ref<FlowHandle>
  /** Called once a layout is drawn, with the node count: for tests and the smoke. */
  onLayout?: (nodes: number) => void
}

/** Below this zoom node labels are too small to read. */
const READABLE_ZOOM = 0.6

/** How long a revealed node stays highlighted. */
export const REVEAL_MS = 1500

const CHANGE_LABEL: Record<ChangeKind, string> = {
  added: 'Added',
  modified: 'Changed',
  deleted: 'Deleted',
  unchanged: '',
}

interface Actions {
  onSelect?: (symbolId: string) => void
  onExpand?: (symbolId: string, side: ExpandSide) => void
  pending?: ReadonlySet<string>
  direction: Direction
}

const ActionsContext = createContext<Actions>({ direction: 'RIGHT' })

type SymbolNodeType = Node<{ node: FlowNode }, 'symbol'>

const fileName = (path: string) => path.slice(path.lastIndexOf('/') + 1)

function kicker(node: FlowNode): string {
  const parts: string[] = []
  if (node.entry) parts.push(entryKind(node.entry))
  else if (node.crossCutting) parts.push('Cross-cutting')
  if (node.focus) parts.push('Traced symbol')
  if (node.change !== 'unchanged') parts.push(CHANGE_LABEL[node.change])
  return parts.join(' · ')
}

/** An entry point's display name without the kind the kicker already says: "saveExperiment" under "GraphQL mutation". */
function entryName(node: FlowNode): string {
  if (!node.entry) return node.label
  const kind = entryKind(node.entry)
  const name = node.entry.displayName
  return name.toLowerCase().startsWith(`${kind.toLowerCase()} `)
    ? name.slice(kind.length + 1)
    : name
}

function where(node: FlowNode): string {
  const at = node.location
  if (!at) return ''
  const lines = at.lines ? `:${at.lines.start}-${at.lines.end}` : at.line ? `:${at.line}` : ''
  return `${at.path}${lines}`
}

/** One symbol: its name, what kind of node it is, its findings, and the buttons that expand it. */
function SymbolNode({ data, selected }: NodeProps<SymbolNodeType>) {
  const { node } = data
  const { onSelect, onExpand, pending, direction } = useContext(ActionsContext)
  const counts: SeverityCounts = {}
  for (const f of node.findings) counts[f.severity] = (counts[f.severity] ?? 0) + 1
  const findingsText = [
    `${describeCounts(counts)}:`,
    ...node.findings.map((f) => `${f.fileId ?? f.severity} ${f.title}`),
  ].join(' ')
  const cut = node.crossCutting
  const busy = pending?.has(node.id) ?? false
  const across = direction === 'RIGHT'
  // A cross-cutting symbol stands for its callers: they are never traced (GRF-2)
  const canCallers = !node.loaded.callers && !cut && !node.run
  const canCallees = !node.loaded.callees && !node.run
  const sub =
    node.entry || node.run ? node.symbolLabel : node.location ? fileName(node.location.path) : ''
  return (
    <div
      className={[
        'flow-node',
        `flow-change-${node.change}`,
        node.entry ? 'flow-node-entry' : undefined,
        node.focus ? 'flow-node-focus' : undefined,
        cut ? 'flow-node-cut' : undefined,
        node.run ? 'flow-node-run' : undefined,
        selected ? 'flow-node-selected' : undefined,
      ]
        .filter(Boolean)
        .join(' ')}
      data-symbol={node.id}
    >
      <Handle
        type="target"
        position={across ? Position.Left : Position.Top}
        isConnectable={false}
        className="flow-handle"
      />
      <button
        type="button"
        className="flow-node-main nodrag"
        title={[node.label, node.id, where(node)].filter(Boolean).join('\n')}
        aria-pressed={selected}
        onClick={() => onSelect?.(node.id)}
      >
        <span className="flow-node-kicker">{kicker(node)}</span>
        <span className="flow-node-label">{entryName(node)}</span>
        {sub && <span className="flow-node-sub">{sub}</span>}
      </button>
      {(node.findings.length > 0 || cut) && (
        <span className="flow-node-badges nodrag">
          {node.findings.length > 0 && <CountChips counts={counts} tooltip={findingsText} />}
          {cut && (
            <span
              className="flow-cut-badge"
              title={cut.note ?? crossCuttingText(cut)}
              aria-label={`Cross-cutting: ${crossCuttingText(cut)}`}
              role="img"
            >
              {cut.wraps !== undefined ? `wraps ${cut.wraps}` : 'cross-cutting'}
            </span>
          )}
        </span>
      )}
      {canCallers && onExpand && (
        <IconButton
          icon={busy ? 'hourglass' : 'plus'}
          label={`Show callers of ${node.symbolLabel}`}
          size="sm"
          className="flow-expand flow-expand-callers nodrag"
          disabled={busy}
          onClick={() => onExpand(node.id, 'callers')}
        />
      )}
      {canCallees && onExpand && (
        <IconButton
          icon={busy ? 'hourglass' : 'plus'}
          label={`Show callees of ${node.symbolLabel}`}
          size="sm"
          className="flow-expand flow-expand-callees nodrag"
          disabled={busy}
          onClick={() => onExpand(node.id, 'callees')}
        />
      )}
      <Handle
        type="source"
        position={across ? Position.Right : Position.Bottom}
        isConnectable={false}
        className="flow-handle"
      />
    </div>
  )
}

const NODE_TYPES = { symbol: SymbolNode }

function edgeClass(edge: FlowEdge): string {
  return [
    'flow-edge',
    `flow-edge-${edge.change}`,
    edge.kind === 'wraps' ? 'flow-edge-wraps' : undefined,
    edge.confidence === 'NAME' ? 'flow-edge-name' : undefined,
    edge.confidence === 'DISPATCH' ? 'flow-edge-dispatch' : undefined,
  ]
    .filter(Boolean)
    .join(' ')
}

function edgeLabel(edge: FlowEdge): string | undefined {
  const parts: string[] = []
  if (edge.change === 'added') parts.push('added')
  if (edge.change === 'removed') parts.push('removed')
  if (edge.via) parts.push(`via ${shortSymbol(edge.via)}`)
  if (edge.confidence === 'NAME') parts.push('by name')
  return parts.length > 0 ? parts.join(' · ') : undefined
}

function Canvas({
  graph,
  direction = 'RIGHT',
  selectedSymbolId,
  onSelect,
  onExpand,
  pending,
  elk,
  ref,
  onLayout,
}: FlowCanvasProps) {
  const flow = useReactFlow()
  const { theme } = useTheme()
  const [positions, setPositions] = useState<Positions>({})
  const [revealed, setRevealed] = useState<string>()
  const previous = useRef<Positions | undefined>(undefined)
  const laidOut = useRef(false)
  const onLayoutRef = useRef(onLayout)
  useEffect(() => {
    onLayoutRef.current = onLayout
  })

  // A new graph is laid out from where the last one was, so an expansion moves what is drawn as little as ELK can
  useEffect(() => {
    let live = true
    void layoutGraph(graph, elk ?? workerElk(), {
      direction,
      ...(previous.current ? { previous: previous.current } : {}),
    }).then((next) => {
      if (!live) return
      previous.current = next
      setPositions(next)
      onLayoutRef.current?.(Object.keys(next).length)
    })
    return () => {
      live = false
    }
  }, [graph, direction, elk])

  const ready = Object.keys(positions).length > 0
  useEffect(() => {
    if (!ready || laidOut.current) return
    laidOut.current = true
    // The first drawing fits the view, later ones leave the reader's view alone. In a narrow pane a whole graph
    // would be too small to read: the view then centres on the traced symbol at a readable zoom
    requestAnimationFrame(() => {
      void flow.fitView({ padding: 0.15, maxZoom: 1 }).then(() => {
        const focus = positions[graph.focus]
        if (flow.getZoom() >= READABLE_ZOOM || !focus) return
        void flow.setCenter(focus.x + NODE_WIDTH / 2, focus.y + NODE_HEIGHT / 2, {
          zoom: READABLE_ZOOM,
        })
      })
    })
    // Only the first drawing
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ready, flow])

  useEffect(() => {
    if (!revealed) return
    const timer = setTimeout(() => setRevealed(undefined), REVEAL_MS)
    return () => clearTimeout(timer)
  }, [revealed])

  useImperativeHandle(
    ref,
    () => ({
      reveal(symbolId) {
        const at = positions[symbolId]
        if (!at) return false
        setRevealed(symbolId)
        void flow.setCenter(at.x + NODE_WIDTH / 2, at.y + NODE_HEIGHT / 2, {
          zoom: Math.max(flow.getZoom(), 0.8),
          duration: 300,
        })
        return true
      },
      fit() {
        void flow.fitView({ padding: 0.15, maxZoom: 1, duration: 300 })
      },
    }),
    [positions, flow],
  )

  const nodes = useMemo<SymbolNodeType[]>(
    () =>
      graph.nodes
        .filter((n) => positions[n.id])
        .map((n) => ({
          id: n.id,
          type: 'symbol',
          position: positions[n.id],
          data: { node: n },
          width: NODE_WIDTH,
          height: NODE_HEIGHT,
          selected: n.id === selectedSymbolId,
          draggable: false,
          connectable: false,
          ...(n.id === revealed ? { className: 'flow-revealed' } : {}),
        })),
    [graph, positions, selectedSymbolId, revealed],
  )

  const edges = useMemo<Edge[]>(
    () =>
      graph.edges
        .filter((e) => positions[e.source] && positions[e.target])
        .map((e) => {
          const label = edgeLabel(e)
          return {
            id: e.id,
            source: e.source,
            target: e.target,
            className: edgeClass(e),
            selectable: false,
            focusable: false,
            markerEnd: { type: MarkerType.ArrowClosed, width: 16, height: 16 },
            ...(label ? { label, labelBgPadding: [4, 2] as [number, number] } : {}),
          }
        }),
    [graph, positions],
  )

  const actions = useMemo(
    () => ({
      ...(onSelect ? { onSelect } : {}),
      ...(onExpand ? { onExpand } : {}),
      ...(pending ? { pending } : {}),
      direction,
    }),
    [onSelect, onExpand, pending, direction],
  )

  return (
    <ActionsContext.Provider value={actions}>
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={NODE_TYPES}
        colorMode={theme}
        nodesDraggable={false}
        nodesConnectable={false}
        elementsSelectable={false}
        onlyRenderVisibleElements={false}
        minZoom={0.2}
        maxZoom={2}
        proOptions={{ hideAttribution: true }}
        aria-label="Call graph"
      >
        <Controls showInteractive={false} position="bottom-left" />
      </ReactFlow>
    </ActionsContext.Provider>
  )
}

/**
 * The call graph on React Flow, laid out by ELK left to right (DESIGN §11.2). A lazy chunk: React Flow and ELK load
 * with the first Flow view, never with the entry bundle. Every name is a text node.
 */
export default function FlowCanvas(props: FlowCanvasProps) {
  return (
    <div className="flow-canvas">
      <ReactFlowProvider>
        <Canvas {...props} />
      </ReactFlowProvider>
    </div>
  )
}
