import { lazy, Suspense, useEffect, useRef, type Ref } from 'react'
import type { FlowHandle } from '../flow/FlowCanvas'
import type { ElkLike } from '../flow/layout'
import type { FlowGraph } from '../flow/model'

// UI-5's canvas with React Flow and ELK, in its own chunk, as features/flow's `loadFlowCanvas` loads it (imported here
// by path, so the Flow panel's own module stays out of Explain's chunk)
const FlowCanvas = lazy(() => import('../flow/FlowCanvas'))

export interface ExplainMapProps {
  graph: FlowGraph | undefined
  /** The map's node id Explain is on. */
  selected: string | undefined
  onSelect: (id: string) => void
  /** ELK to lay out with, for tests. */
  elk?: ElkLike
  /** Called once a layout is drawn, for tests and the smoke. */
  onLayout?: (nodes: number) => void
}

/**
 * The story's map (explain-mode §3, step 2): UI-5's canvas laid out top to bottom, the selection controlled by
 * Explain. When the selection moves (a step, a node in the tree, the diff's cursor), the map pans to it.
 */
export function ExplainMap({ graph, selected, onSelect, elk, onLayout }: ExplainMapProps) {
  const handle = useRef<FlowHandle | null>(null)
  const latest = useRef(selected)
  useEffect(() => {
    latest.current = selected
    if (selected) handle.current?.reveal(selected)
  }, [selected])
  // Once a layout is drawn, the node Explain is on is in view too
  const laidOut = (nodes: number) => {
    if (latest.current) handle.current?.reveal(latest.current)
    onLayout?.(nodes)
  }
  if (!graph) return <p className="explain-meta">This story has no call graph to draw.</p>
  return (
    <div className="explain-map" aria-label="Map of the story">
      <Suspense fallback={<p className="explain-meta">Loading the map...</p>}>
        <FlowCanvas
          graph={graph}
          direction="DOWN"
          {...(selected ? { selectedSymbolId: selected } : {})}
          onSelect={onSelect}
          ref={handle as Ref<FlowHandle>}
          {...(elk ? { elk } : {})}
          onLayout={laidOut}
        />
      </Suspense>
    </div>
  )
}
