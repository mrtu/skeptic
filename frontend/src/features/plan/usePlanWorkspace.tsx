import './placeholder.css'
import { lazy, Suspense, useCallback, useState, type ReactNode } from 'react'
import type { TabItem } from '../../ui'
import { useFeatures } from '../flags/useFeatures'
import type { WorkspaceSearch } from '../workspace'
import type { PlanFocus } from './PlanPanel'

// The plan UI, its call trees and the Flow view load in their own chunks once the flag is on and they render, never
// with the PR workspace (its load budget, e2e/bundle.spec.ts). This module stays light: types, the flag and the hook
const PlanPanel = lazy(() => import('./PlanPanel').then((m) => ({ default: m.PlanPanel })))
const PlanFlow = lazy(() => import('./PlanFlow').then((m) => ({ default: m.PlanFlow })))

/** The feature flag the plan and the Flow view are behind, as `FLOW_FLAG` in features/flow. */
export const PLAN_FLAG = 'impact'

/** The right-pane tab the Flow view takes in the PR workspace. */
export const FLOW_TAB = 'flow'

export interface PlanWorkspace {
  /** The Plan panel, for the left pane above the files. Undefined while the flag is off. */
  sidebar: ReactNode | undefined
  /** The Flow tab, for the right pane. Empty while the flag is off. */
  tabs: TabItem[]
}

/** The Plan panel's header while its chunk loads: the same height, so the files below never jump. */
function PlanPlaceholder() {
  return (
    <section className="plan-placeholder" aria-label="Plan" aria-busy="true">
      <div className="pane-toolbar plan-placeholder-bar">
        <h2 className="pane-title">Plan</h2>
      </div>
      <p className="plan-placeholder-text" role="status">
        Loading the plan...
      </p>
    </section>
  )
}

/**
 * The Plan panel and the Flow tab of the PR workspace, behind the `impact` flag, sharing one focus: a unit chosen in
 * the plan is traced in the Flow view, and a node chosen in the graph marks its unit in the plan.
 */
export function usePlanWorkspace(
  pr: number,
  search: WorkspaceSearch,
  onSearch: (next: WorkspaceSearch, options?: { replace?: boolean }) => void,
): PlanWorkspace {
  const features = useFeatures()
  const on = features.data?.[PLAN_FLAG] === true
  const [focus, setFocus] = useState<PlanFocus>({})
  const onPlanFocus = useCallback(
    (next: PlanFocus, flow: boolean) => {
      setFocus(next)
      if (flow && (search.tab as string | undefined) !== FLOW_TAB) {
        onSearch({ ...search, tab: FLOW_TAB as WorkspaceSearch['tab'] }, { replace: true })
      }
    },
    [onSearch, search],
  )
  if (!on) return { sidebar: undefined, tabs: [] }
  return {
    sidebar: (
      <Suspense fallback={<PlanPlaceholder />}>
        <PlanPanel key={pr} pr={pr} focus={focus} onFocus={onPlanFocus} />
      </Suspense>
    ),
    tabs: [
      {
        id: FLOW_TAB,
        label: 'Flow',
        content: (
          <Suspense
            fallback={
              <p className="plan-placeholder-text" role="status">
                Loading the Flow view...
              </p>
            }
          >
            <PlanFlow key={pr} pr={pr} focus={focus} onFocus={setFocus} />
          </Suspense>
        ),
      },
    ],
  }
}
