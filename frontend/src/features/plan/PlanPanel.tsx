import './plan.css'
import { useQueryClient } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Button, EmptyState, Icon, JobStatusBadge, RelativeTime, Sha, Tooltip } from '../../ui'
import { usePrFindings, usePrHints } from '../diff/api'
import { useWorkspaceJump, type WorkspaceJump } from '../workspace'
import { LIVE_JOB, planKeys, useLatestAnalyse, usePlan, usePr } from './api'
import { HintsSection } from './HintsSection'
import { findingsByUnit, planIsBehind, type Hint, type Plan } from './model'
import { StoryList } from './StoryList'
import { SignalList, UnitItem, type ShowLines } from './UnitItem'
import { revealBidi } from '../review/markdown'

/** What the Plan panel and the Flow tab share: the unit in focus and the symbol selected. */
export interface PlanFocus {
  unit?: string
  /** The symbol selected, in the plan and on the graph. */
  symbol?: string
  /** The symbol the Flow view traces. Left out, it traces the unit's first symbol. */
  trace?: string
}

export type PlanView = 'units' | 'stories'

export interface PlanPanelProps {
  pr: number
  focus?: PlanFocus
  /** A unit or symbol was chosen. `flow` when the user asked to see it in the Flow view. */
  onFocus?: (focus: PlanFocus, flow: boolean) => void
  /** The workspace's jumps: from the workspace by default. */
  jump?: WorkspaceJump
  /** Starts collapsed to its header. */
  defaultCollapsed?: boolean
}

function AnalyseJob({ pr, what }: { pr: number; what: 'none' | 'behind' }) {
  const job = useLatestAnalyse(pr)
  if (job.isLoading) return null
  const latest = job.data
  if (!latest) {
    return (
      <p className="plan-meta">
        {what === 'none'
          ? 'No analyse job yet. It runs after a sync, once the base and the head are indexed.'
          : 'No analyse job for the latest head yet.'}
      </p>
    )
  }
  return (
    <p className="plan-job">
      <span className="plan-meta">Latest analyse job</span>
      <JobStatusBadge status={latest.status} />
      <RelativeTime date={latest.finishedAt ?? latest.startedAt ?? latest.createdAt} />
      {latest.head && <Sha sha={latest.head} />}
      <Link to="/jobs/$id" params={{ id: latest.id }} className="plan-job-link">
        View
      </Link>
      {latest.error && <span className="plan-job-error">{revealBidi(latest.error)}</span>}
    </p>
  )
}

/**
 * The Plan panel of the PR workspace (DESIGN §11.2): the review units in risk order with their signals, finding
 * badges and bundles, PR-wide signals, the user's pending decisions and the agent's hints, so the PR is read in the
 * order the analysis suggests. The stories are a second view of the same units (explain-mode.md §5).
 */
export function PlanPanel({ pr, focus, onFocus, jump, defaultCollapsed = false }: PlanPanelProps) {
  const fromWorkspace = useWorkspaceJump()
  const jumps = jump ?? fromWorkspace
  const client = useQueryClient()
  const prQuery = usePr(pr)
  const head = prQuery.data?.head ?? prQuery.data?.heads?.[0]?.head
  const plan = usePlan(pr)
  const findings = usePrFindings(pr)
  const hints = usePrHints(pr, head)
  const analyse = useLatestAnalyse(pr)
  const [collapsed, setCollapsed] = useState(defaultCollapsed)
  const [view, setView] = useState<PlanView>('units')
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(() => new Set())
  const listRef = useRef<HTMLDivElement>(null)

  // A finished analyse job may have stored a new plan: read it again
  const wasLive = useRef(false)
  const live = analyse.data ? LIVE_JOB.has(analyse.data.status) : false
  useEffect(() => {
    if (wasLive.current && !live) void client.invalidateQueries({ queryKey: planKeys.plan(pr) })
    wasLive.current = live
  }, [live, client, pr])

  const found = plan.data?.kind === 'found' ? plan.data.plan : undefined
  const units = useMemo(
    () => [...(found?.units ?? [])].sort((a, b) => a.position - b.position),
    [found],
  )
  const byUnit = useMemo(() => findingsByUnit(units, findings.data ?? []), [units, findings.data])

  const show: ShowLines = useCallback(
    (path, side, start, end) => {
      jumps?.toLines(path, side, { start, end })
    },
    [jumps],
  )
  const showHint = useCallback(
    (hint: Hint) => {
      if (hint.anchor) jumps?.toLines(hint.anchor.path, hint.anchor.side, hint.anchor.lines)
    },
    [jumps],
  )

  const toggle = (id: string) => {
    const opening = !expanded.has(id)
    setExpanded((was) => {
      const next = new Set(was)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
    if (opening) onFocus?.({ unit: id }, false)
  }
  const goToUnit = (id: string) => {
    setView('units')
    setExpanded((was) => new Set(was).add(id))
    onFocus?.({ unit: id }, false)
    // After the units view renders
    setTimeout(() =>
      listRef.current
        ?.querySelector(`[data-unit="${CSS.escape(id)}"]`)
        ?.scrollIntoView?.({ block: 'nearest' }),
    )
  }
  const showSymbol = (symbol: string, unit: string | undefined) =>
    onFocus?.({ symbol, trace: symbol, ...(unit ? { unit } : {}) }, true)

  const count = found ? found.units.length : undefined
  return (
    <section className="plan-panel" aria-label="Plan" data-collapsed={collapsed || undefined}>
      <div className="pane-toolbar plan-toolbar">
        <button
          type="button"
          className="plan-collapse"
          aria-expanded={!collapsed}
          onClick={() => setCollapsed(!collapsed)}
        >
          <Icon name={collapsed ? 'chevron-right' : 'chevron-down'} size={12} />
          <h2 className="pane-title">Plan</h2>
          {count !== undefined && <span className="sk-counter">{count}</span>}
        </button>
        <span className="pane-toolbar-spacer" />
        {found && !collapsed && (
          <div className="plan-views" role="group" aria-label="Plan view">
            <Tooltip content="Review units in risk order">
              <button
                type="button"
                className="plan-view"
                aria-pressed={view === 'units'}
                onClick={() => setView('units')}
              >
                Units
              </button>
            </Tooltip>
            <Tooltip content="The same units as flows from their entry points">
              <button
                type="button"
                className="plan-view"
                aria-pressed={view === 'stories'}
                onClick={() => setView('stories')}
              >
                Stories
              </button>
            </Tooltip>
          </div>
        )}
      </div>
      {!collapsed && (
        <div className="plan-body" ref={listRef}>
          {plan.isLoading ? (
            <p className="plan-meta plan-pad" role="status">
              Loading the plan...
            </p>
          ) : plan.isError ? (
            <p className="pane-error" role="alert">
              Could not load the plan.{' '}
              <Button size="sm" variant="invisible" onClick={() => void plan.refetch()}>
                Try again
              </Button>
            </p>
          ) : !found ? (
            <EmptyState title="Analysis has not run" icon="workflow" compact>
              <p>No plan for this PR yet: the analysis orders the changes by risk once it runs.</p>
              <AnalyseJob pr={pr} what="none" />
            </EmptyState>
          ) : (
            <PlanContent
              pr={pr}
              plan={found}
              head={head}
              view={view}
              units={units}
              byUnit={byUnit}
              hints={hints.data ?? []}
              expanded={expanded}
              focus={focus}
              onToggle={toggle}
              onUnit={goToUnit}
              onSymbol={showSymbol}
              onShow={show}
              onHint={showHint}
            />
          )}
        </div>
      )}
    </section>
  )
}

interface PlanContentProps {
  pr: number
  plan: Plan
  head: string | undefined
  view: PlanView
  units: Plan['units']
  byUnit: ReturnType<typeof findingsByUnit>
  hints: readonly Hint[]
  expanded: ReadonlySet<string>
  focus?: PlanFocus
  onToggle: (unit: string) => void
  onUnit: (unit: string) => void
  onSymbol: (symbol: string, unit: string | undefined) => void
  onShow: ShowLines
  onHint: (hint: Hint) => void
}

function PlanContent({
  pr,
  plan,
  head,
  view,
  units,
  byUnit,
  hints,
  expanded,
  focus,
  onToggle,
  onUnit,
  onSymbol,
  onShow,
  onHint,
}: PlanContentProps) {
  const behind = planIsBehind(plan, head)
  return (
    <>
      {behind && (
        <div className="plan-behind" role="status">
          <p>
            <Icon name="alert" size={12} />
            <span>
              This plan is for an older head, <Sha sha={plan.head} />. Analysis has not run for the
              latest head yet.
            </span>
          </p>
          <AnalyseJob pr={pr} what="behind" />
        </div>
      )}
      {plan.signals.length > 0 && (
        <details className="plan-section">
          <summary className="plan-section-title">
            PR-wide signals <span className="sk-counter">{plan.signals.length}</span>
          </summary>
          <SignalList signals={plan.signals} onShow={onShow} label="PR-wide signals" />
        </details>
      )}
      {plan.pendingDecisions.length > 0 && (
        <details className="plan-section" open>
          <summary className="plan-section-title">
            Your pending decisions{' '}
            <span className="sk-counter">{plan.pendingDecisions.length}</span>
          </summary>
          <ul className="plan-list plan-decisions">
            {plan.pendingDecisions.map((d, i) => (
              <li key={i}>{revealBidi(d)}</li>
            ))}
          </ul>
        </details>
      )}
      {view === 'units' ? (
        units.length === 0 ? (
          <EmptyState title="No review units" icon="check" compact>
            The analysis found no changed code to review in this PR.
          </EmptyState>
        ) : (
          <ol className="plan-units" aria-label="Review units">
            {units.map((unit) => (
              <UnitItem
                key={unit.id}
                unit={unit}
                findings={byUnit.get(unit.id) ?? []}
                expanded={expanded.has(unit.id)}
                selected={focus?.unit === unit.id}
                selectedSymbol={focus?.symbol}
                onToggle={() => onToggle(unit.id)}
                onSymbol={(symbol) => onSymbol(symbol, unit.id)}
                onShow={onShow}
              />
            ))}
          </ol>
        )
      ) : (
        <StoryList
          stories={plan.stories ?? []}
          hints={hints}
          selectedUnit={focus?.unit}
          selectedSymbol={focus?.symbol}
          onUnit={onUnit}
          onSymbol={onSymbol}
        />
      )}
      <HintsSection hints={hints} selectedUnit={focus?.unit} onUnit={onUnit} onAnchor={onHint} />
    </>
  )
}
