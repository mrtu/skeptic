import { useQueries, useQuery } from '@tanstack/react-query'
import {
  Suspense,
  lazy,
  useCallback,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
  type Ref,
} from 'react'
import { Button, EmptyState } from '../../ui'
import { useFeatures } from '../flags/useFeatures'
import { shortSymbol } from '../code/symbols'
import {
  BUSY_TEXT,
  CodeError,
  fetchCallees,
  fetchCallers,
  fetchEntryPaths,
  fetchFindings,
  fetchGraphDiff,
} from './api'
import type { ExpandSide, FlowHandle } from './FlowCanvas'
import type { Direction, ElkLike } from './layout'
import {
  buildGraph,
  crossCuttingOf,
  entryKind,
  flowNotes,
  flowState,
  type ChangeKind,
  type CrossCutting,
  type FlowPath,
  type GraphAnswer,
  type SymbolLocation,
} from './model'
import { CodeRefLink, useRefAt } from '../refs'
import { RecordPathDialog } from './RecordPathDialog'
import './flow.css'

// React Flow and ELK load with the first canvas, never with the entry bundle
const FlowCanvas = lazy(() => import('./FlowCanvas'))

/** The feature flag the Flow view is behind. */
export const FLOW_FLAG = 'impact'

export interface FlowPanelProps {
  /** The commit to trace at, a PR's head. */
  sha: string
  /** The symbol id to trace. */
  symbol: string
  /** The merge-base, for the graph diff. */
  base?: string
  /** The PR, for its findings. */
  pr?: number
  /** Change kinds per symbol, from the plan when the host has them. Else the graph diff's guess. */
  changeKinds?: Readonly<Record<string, ChangeKind>>
  /** Symbol ranges when the host knows them, for findings and for moving the diff pane. */
  locations?: Readonly<Record<string, SymbolLocation>>
  /** The selected node, controlled. Left out, the panel keeps its own. */
  selectedSymbolId?: string
  onSelect?: (symbolId: string, location: SymbolLocation | undefined) => void
  /** `DOWN` for Explain's single story. */
  direction?: Direction
  ref?: Ref<FlowHandle>
  /** ELK to lay out with, for tests: the app uses a web worker. */
  elk?: ElkLike
}

type Expansion = { kind: GraphAnswer['kind']; symbol: string }

const sameExpansion = (a: Expansion, b: Expansion) => a.kind === b.kind && a.symbol === b.symbol

function errorText(error: unknown, what: string): string {
  if (error instanceof CodeError) {
    if (error.busy) return BUSY_TEXT
    if (error.status === 404) return `The index does not know ${what} at this commit.`
  }
  return `Could not load ${what}. Try again.`
}

const queryOf = (sha: string, e: Expansion) => ({
  queryKey: ['flow', e.kind, sha, e.symbol] as const,
  queryFn: async (): Promise<GraphAnswer> => {
    if (e.kind === 'entryPaths')
      return { kind: e.kind, symbol: e.symbol, answer: await fetchEntryPaths(sha, e.symbol) }
    if (e.kind === 'callers')
      return { kind: e.kind, symbol: e.symbol, answer: await fetchCallers(sha, e.symbol, 1) }
    return { kind: e.kind, symbol: e.symbol, answer: await fetchCallees(sha, e.symbol) }
  },
  retry: false,
  staleTime: Infinity,
})

/** The selected node's place as a code reference (REF-2): its declaration, or a line inside it. */
function SelectedPlace({
  sha,
  id,
  location,
}: {
  sha: string
  id: string
  location: SymbolLocation
}) {
  const refAt = useRefAt()
  const lines =
    location.lines ?? (location.line ? { start: location.line, end: location.line } : undefined)
  return (
    <CodeRefLink
      codeRef={refAt(sha, { path: location.path, ...(lines ? { lines } : {}), symbol: id })}
      compact
      what="Declaration"
    />
  )
}

/**
 * The Flow view (DESIGN §11.2): the entry points that reach a symbol, the paths down to it, its callees and the
 * PR's call graph changes, laid out left to right. Nodes expand on demand, and any traced path can be recorded as an
 * overlay flow proposal. For the PR workspace's right pane and the `/flow/$sha` route.
 */
export function FlowPanel(props: FlowPanelProps) {
  const features = useFeatures()
  if (features.isPending) return <p className="flow-canvas-loading">Loading...</p>
  if (!features.data?.[FLOW_FLAG]) {
    return (
      <EmptyState title="The Flow view is off" icon="workflow" compact>
        It is behind the <code>{FLOW_FLAG}</code> feature flag. Turn it on in the app&apos;s
        settings to see call graphs.
      </EmptyState>
    )
  }
  return <FlowView key={`${props.sha} ${props.symbol}`} {...props} />
}

function FlowView({
  sha,
  symbol,
  base,
  pr,
  changeKinds,
  locations,
  selectedSymbolId,
  onSelect,
  direction = 'RIGHT',
  ref,
  elk,
}: FlowPanelProps) {
  const [expansions, setExpansions] = useState<Expansion[]>([
    { kind: 'entryPaths', symbol },
    { kind: 'callees', symbol },
  ])
  const [ownSelection, setOwnSelection] = useState<string>()
  const [recording, setRecording] = useState<FlowPath>()
  const canvas = useRef<FlowHandle>(null)
  const selected = selectedSymbolId ?? ownSelection

  const results = useQueries({ queries: expansions.map((e) => queryOf(sha, e)) })
  const diff = useQuery({
    queryKey: ['flow', 'graphDiff', sha, base, symbol],
    queryFn: () => fetchGraphDiff(sha, base!, symbol),
    enabled: base !== undefined,
    retry: false,
    staleTime: Infinity,
  })
  const findings = useQuery({
    queryKey: ['flow', 'findings', pr],
    queryFn: () => fetchFindings(pr!),
    enabled: pr !== undefined,
    retry: false,
  })

  // Results change identity every render: the graph is rebuilt only when an answer arrives
  const stamp = results.map((r) => r.dataUpdatedAt).join(',')
  const answers = useMemo(
    () => results.flatMap((r) => (r.data ? [r.data] : [])),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [stamp],
  )

  // Wrappers named by entry points: GRF-2 says how much each wraps through `callers`. Asked apart from the graph,
  // so a wrapper's callers (wiring) are never drawn
  const wrappers = useMemo(() => {
    const ids = new Set<string>()
    for (const a of answers) {
      if (a.kind !== 'entryPaths') continue
      for (const p of a.answer.paths) {
        const w = p.entryPoint.detail?.wrapper
        if (w) ids.add(w)
      }
    }
    return [...ids].slice(0, 10)
  }, [answers])
  const probes = useQueries({
    queries: wrappers.map((w) => ({
      queryKey: ['flow', 'callers', sha, w, 'probe'] as const,
      queryFn: () => fetchCallers(sha, w, 1),
      retry: false,
      staleTime: Infinity,
    })),
  })
  const probeStamp = probes.map((p) => p.dataUpdatedAt).join(',')
  const cuts = useMemo(() => {
    const out: Record<string, CrossCutting> = {}
    probes.forEach((p, i) => {
      const cut = p.data ? crossCuttingOf(p.data, wrappers[i]) : undefined
      if (cut) out[wrappers[i]] = cut
    })
    return out
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [probeStamp, wrappers])

  const graph = useMemo(
    () =>
      buildGraph({
        focus: symbol,
        answers,
        ...(diff.data ? { diff: diff.data } : {}),
        ...(changeKinds ? { changeKinds } : {}),
        ...(findings.data ? { findings: findings.data } : {}),
        ...(locations ? { locations } : {}),
        crossCutting: cuts,
      }),
    [symbol, answers, diff.data, changeKinds, findings.data, locations, cuts],
  )

  const nodeById = useMemo(() => new Map(graph.nodes.map((n) => [n.id, n])), [graph])
  const select = useCallback(
    (id: string) => {
      setOwnSelection(id)
      onSelect?.(id, nodeById.get(id)?.location)
    },
    [onSelect, nodeById],
  )

  const expand = useCallback((id: string, side: ExpandSide | 'entryPaths') => {
    setExpansions((list) => {
      const next = { kind: side, symbol: id }
      return list.some((e) => sameExpansion(e, next)) ? list : [...list, next]
    })
  }, [])

  const pending = useMemo(
    () => new Set(expansions.flatMap((e, i) => (results[i]?.isFetching ? [e.symbol] : []))),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [expansions, results.map((r) => r.isFetching).join(',')],
  )

  useImperativeHandle(
    ref,
    () => ({
      reveal: (id) => canvas.current?.reveal(id) ?? false,
      fit: () => canvas.current?.fit(),
    }),
    [],
  )

  const main = results[0]
  const mainAnswer = main?.data?.kind === 'entryPaths' ? main.data.answer : undefined
  const state = main?.error
    ? ({ kind: 'error', text: errorText(main.error, shortSymbol(symbol)) } as const)
    : flowState(mainAnswer, symbol)
  const notes = flowNotes(mainAnswer, graph)
  const failures = expansions.flatMap((e, i) =>
    i > 0 && results[i]?.error
      ? [
          errorText(
            results[i].error,
            `the ${e.kind === 'entryPaths' ? 'entry paths' : e.kind} of ${shortSymbol(e.symbol)}`,
          ),
        ]
      : [],
  )
  if (diff.error)
    notes.push('The graph diff could not be loaded, so added and removed calls are not shown.')
  if (diff.data && diff.data.notReady.length > 0)
    notes.push('The graph diff is not ready: one of the two commits is not indexed yet.')
  if (diff.data?.truncated)
    notes.push(
      'The graph diff stopped at its limit, so more calls may have changed than are shown.',
    )
  if (findings.error)
    notes.push('The findings could not be loaded, so nodes carry no finding badges.')

  const selectedNode = selected ? nodeById.get(selected) : undefined
  const showCanvas =
    state.kind === 'paths' || state.kind === 'cross-cutting' || state.kind === 'empty'

  return (
    <section className="flow-panel" aria-label="Flow">
      <header className="flow-header">
        <h2 className="flow-title" title={symbol}>
          {shortSymbol(symbol)}
        </h2>
      </header>
      <ul className="flow-legend" aria-label="Legend">
        <li>
          <span className="flow-legend-line flow-legend-added" /> added call
        </li>
        <li>
          <span className="flow-legend-line flow-legend-removed" /> removed call
        </li>
        <li>
          <span className="flow-legend-line flow-legend-name" /> matched by name
        </li>
        <li>
          <span className="flow-legend-line flow-legend-wraps" /> wrapped by a cross-cutting symbol
        </li>
      </ul>

      {(state.kind === 'loading' || state.kind === 'paths') && notes.length === 0 ? null : (
        <ul className="flow-notes">
          {state.kind === 'cross-cutting' && (
            <li className="flow-note flow-note-info" role="status">
              {state.text}
            </li>
          )}
          {state.kind === 'empty' && (
            <li className="flow-note flow-note-info" role="status">
              <strong>{state.title}.</strong> This is not proof the code is unreachable:
              <ul className="flow-reasons">
                {state.reasons.map((reason, i) => (
                  <li key={i}>{reason}</li>
                ))}
              </ul>
            </li>
          )}
          {notes.map((note, i) => (
            <li key={i} className="flow-note">
              {note}
            </li>
          ))}
        </ul>
      )}
      {failures.length > 0 && (
        <ul className="flow-notes">
          {failures.map((f, i) => (
            <li key={i} className="flow-note flow-error" role="alert">
              {f}
            </li>
          ))}
        </ul>
      )}

      {state.kind === 'loading' && (
        <div className="flow-canvas-slot">
          <p className="flow-canvas-loading" role="status">
            Tracing the entry points of {shortSymbol(symbol)}...
          </p>
        </div>
      )}
      {state.kind === 'error' && (
        <EmptyState title="No flow to show" icon="alert" compact>
          {state.text}
        </EmptyState>
      )}
      {state.kind === 'not-ready' && (
        <EmptyState
          title={state.state === 'INDEXING' ? 'Indexing' : 'No call graph'}
          icon={state.state === 'INDEXING' ? 'hourglass' : 'alert'}
          compact
        >
          {state.text}
        </EmptyState>
      )}

      {showCanvas && (
        <div className="flow-canvas-slot">
          <Suspense
            fallback={
              <p className="flow-canvas-loading" role="status">
                Loading the graph...
              </p>
            }
          >
            <FlowCanvas
              ref={canvas}
              graph={graph}
              direction={direction}
              {...(selected ? { selectedSymbolId: selected } : {})}
              onSelect={select}
              onExpand={expand}
              pending={pending}
              {...(elk ? { elk } : {})}
            />
          </Suspense>
        </div>
      )}

      {showCanvas && selectedNode && (
        <div className="flow-details" aria-label="Selected symbol">
          <span className="flow-details-id" title={selectedNode.id}>
            {selectedNode.id}
          </span>
          {selectedNode.location && (
            <span className="flow-details-where">
              <SelectedPlace sha={sha} id={selectedNode.id} location={selectedNode.location} />
            </span>
          )}
          {!selectedNode.crossCutting && !selectedNode.focus && !selectedNode.entry && (
            <Button
              size="sm"
              icon="workflow"
              onClick={() => expand(selectedNode.id, 'entryPaths')}
              disabled={expansions.some((e) =>
                sameExpansion(e, { kind: 'entryPaths', symbol: selectedNode.id }),
              )}
            >
              Trace to entry points
            </Button>
          )}
        </div>
      )}

      {showCanvas && (graph.paths.length > 0 || graph.elsewhere.length > 0) && (
        <details className="flow-paths" open>
          <summary>
            Paths <span className="flow-path-steps">{graph.paths.length}</span>
          </summary>
          <ul className="flow-path-list">
            {graph.paths.map((path) => (
              <li key={path.id} className="flow-path" data-path={path.id}>
                <button
                  type="button"
                  className="flow-path-select"
                  title={path.symbols.join('\n')}
                  onClick={() => {
                    select(path.entry.symbol)
                    canvas.current?.reveal(path.entry.symbol)
                  }}
                >
                  <span className="flow-path-name">{path.entry.displayName}</span>
                  <span className="flow-path-steps">
                    {entryKind(path.entry)} · {path.symbols.length} steps to{' '}
                    {shortSymbol(path.symbols[path.symbols.length - 1])}
                  </span>
                </button>
                <Button size="sm" onClick={() => setRecording(path)}>
                  Record this path
                </Button>
              </li>
            ))}
          </ul>
          {graph.elsewhere.length > 0 && (
            <p className="flow-elsewhere">
              Not on any node:{' '}
              {graph.elsewhere.map((f) => `${f.fileId ?? f.severity} ${f.title}`).join(', ')}
            </p>
          )}
        </details>
      )}

      {recording && (
        <RecordPathDialog
          path={recording}
          sha={sha}
          labelOf={(s) => nodeById.get(s)?.label ?? shortSymbol(s)}
          locationOf={(s) => nodeById.get(s)?.location}
          onClose={() => setRecording(undefined)}
        />
      )}
    </section>
  )
}
