// The Flow feature's public face. Nothing here loads React Flow or ELK: the canvas is a lazy chunk.
export { FLOW_FLAG, FlowPanel, type FlowPanelProps } from './FlowPanel'
export type { ExpandSide, FlowCanvasProps, FlowHandle } from './FlowCanvas'
export type { Direction } from './layout'
export {
  buildGraph,
  foldRuns,
  storyGraph,
  type ChangeKind,
  type FlowEdge,
  type FlowGraph,
  type FlowNode,
  type FlowPath,
  type GraphAnswer,
  type NodeFinding,
  type SymbolLocation,
} from './model'

/**
 * The canvas alone, for a host that builds its own graph (Explain's story map: `storyGraph` laid out `DOWN`).
 * A lazy chunk with React Flow and ELK: wrap its default export in `React.lazy`.
 */
export const loadFlowCanvas = () => import('./FlowCanvas')
