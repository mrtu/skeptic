import { useMemo } from 'react'
import { EmptyState, Tooltip } from '../../ui'
import { shortSymbol } from '../code/symbols'
import { FlowPanel, type SymbolLocation } from '../flow'
import { revealBidi } from '../review/markdown'
import { buildCodeRef, useCodeRefResolver } from '../refs'
import { usePlan, usePr } from './api'
import { flowChangeKinds, symbolLocations, unitOfSymbol, type ReviewUnit } from './model'
import type { PlanFocus } from './PlanPanel'

export interface PlanFlowProps {
  pr: number
  focus?: PlanFocus
  onFocus: (focus: PlanFocus) => void
  /** For tests: passed to the Flow panel. */
  flowProps?: Partial<Parameters<typeof FlowPanel>[0]>
}

/** The symbol the Flow view traces: the one asked for, else the focused unit's first, else the riskiest unit's. */
function traced(units: readonly ReviewUnit[], focus: PlanFocus | undefined) {
  if (focus?.trace) {
    const owner = units.find((u) => u.id === focus.unit && u.symbols.includes(focus.trace!))
    return { unit: owner ?? unitOfSymbol(units, focus.trace), symbol: focus.trace }
  }
  const unit = units.find((u) => u.id === focus?.unit)
  if (unit) return { unit, symbol: unit.symbols[0] }
  const first = units.find((u) => u.symbols.length > 0)
  return { unit: first, symbol: first?.symbols[0] }
}

/**
 * The Flow tab of the PR workspace (UI-5's `FlowPanel`, DESIGN §11.2): the call graph around the plan's unit in
 * focus, at the plan's head, with the plan's change kinds and symbol ranges. A node chosen in the graph selects its
 * unit in the Plan panel and takes the diff to its lines.
 */
export function PlanFlow({ pr, focus, onFocus, flowProps }: PlanFlowProps) {
  const resolver = useCodeRefResolver()
  const plan = usePlan(pr)
  const prQuery = usePr(pr)
  const found = plan.data?.kind === 'found' ? plan.data.plan : undefined
  const units = useMemo(
    () => [...(found?.units ?? [])].sort((a, b) => a.position - b.position),
    [found],
  )
  const changeKinds = useMemo(() => flowChangeKinds(units), [units])
  const locations = useMemo(() => symbolLocations(units), [units])

  if (plan.isLoading || prQuery.isLoading) {
    return <p className="plan-meta plan-pad">Loading the plan...</p>
  }
  if (!found) {
    return (
      <EmptyState title="No plan to trace" icon="workflow" compact>
        The Flow view traces the plan&apos;s units. The analysis has not run for this PR yet.
      </EmptyState>
    )
  }
  const { unit, symbol } = traced(units, focus)
  if (!unit || !symbol) {
    return (
      <EmptyState title="Nothing to trace" icon="workflow" compact>
        {unit
          ? 'This unit names no symbols: the index was not ready, or it changes files without a call graph.'
          : 'No unit of this plan names a symbol to trace.'}
      </EmptyState>
    )
  }
  const mergeBase = prQuery.data?.heads?.find((h) => h.head === found.head)?.mergeBase
  const select = (id: string, location: SymbolLocation | undefined) => {
    // Selecting keeps the graph: it traces the same symbol, and the plan marks the node's unit
    const owner = unit.symbols.includes(id) ? unit : unitOfSymbol(units, id)
    onFocus({ symbol: id, trace: symbol, ...(owner ? { unit: owner.id } : {}) })
    if (!location) return
    const lines =
      location.lines ?? (location.line ? { start: location.line, end: location.line } : undefined)
    // The node's code, as every reference opens (REF-2): its declaration at the plan's head
    const ref = buildCodeRef({
      commit: found.head,
      side: 'HEAD',
      path: location.path,
      ...(lines ? { lines } : {}),
      symbol: id,
    })
    if (ref) void resolver.open(ref)
  }

  return (
    <div className="plan-flow">
      <div className="plan-flow-head">
        <span className="plan-unit-pos">{unit.position}</span>
        <Tooltip content={unit.title}>
          <span className="plan-flow-title" tabIndex={0}>
            {revealBidi(unit.title)}
          </span>
        </Tooltip>
        {unit.symbols.length > 1 && (
          <div className="plan-views" role="group" aria-label="Symbol to trace">
            {unit.symbols.map((id) => (
              <Tooltip key={id} content={id}>
                <button
                  type="button"
                  className="plan-view"
                  aria-pressed={id === symbol}
                  onClick={() => onFocus({ unit: unit.id, symbol: id, trace: id })}
                >
                  {revealBidi(shortSymbol(id))}
                </button>
              </Tooltip>
            ))}
          </div>
        )}
      </div>
      <FlowPanel
        sha={found.head}
        symbol={symbol}
        {...(mergeBase ? { base: mergeBase } : {})}
        pr={pr}
        changeKinds={changeKinds}
        locations={locations}
        selectedSymbolId={focus?.symbol ?? symbol}
        onSelect={select}
        {...flowProps}
      />
    </div>
  )
}
