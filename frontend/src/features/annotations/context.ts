import { createContext, useContext } from 'react'
import type { Finding, Hint, ReviewThread } from './types'

/**
 * What the renderers reach beyond the annotation (§3.3): the kind's own objects, for a zone that shows a finding's
 * whole body or a thread's comments, and the actions that live with them. The annotation locates and labels, the
 * kind's own endpoint keeps the full text and the edits.
 */
export interface AnnotationActions {
  selectedFindingKey?: string
  /** Opens a finding in the right pane, where its edits, its thread and its proposals are. */
  openFinding: (key: string, from?: 'diff' | 'pane') => void
  findings: ReadonlyMap<string, Finding>
  hints: ReadonlyMap<string, Hint>
  threads: ReadonlyMap<string, ReviewThread>
}

const NONE = new Map<string, never>()

const noop: AnnotationActions = {
  openFinding: () => {},
  findings: NONE,
  hints: NONE,
  threads: NONE,
}

/** Shared with zones in Monaco view zones, which React reaches through portals. */
export const AnnotationActionsContext = createContext<AnnotationActions>(noop)

export function useAnnotationActions(): AnnotationActions {
  return useContext(AnnotationActionsContext)
}
