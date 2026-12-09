import { createContext, useContext } from 'react'
import type { CodeAction } from '../../code/monaco/navigation'
import type { CodeLocation, CodePosition } from '../../code/types'
import type { Side } from '../types'

/** Lines of one side of the focused file, for "Add finding here". */
export interface DiffSelection {
  path: string
  side: Side
  lines: { start: number; end: number }
  head?: string
}

export interface DiffActions {
  selectedFindingKey?: string
  openFinding: (key: string) => void
  /** Go to a place in the code: the PR page links to the code screen (UI-4). */
  navigateCode?: (location: CodeLocation) => void
  /** Show a view of the symbol panel for the symbol at a position (DESIGN §11.3). */
  showSymbol?: (action: CodeAction, position: CodePosition) => void
  /** The user moved the cursor: the workspace's symbol panel follows it once it rests (UI4-4). */
  followCursor?: (position: CodePosition) => void
  /** "Add finding here", offered only when given: the workspace's add-finding form. */
  addFinding?: (selection: DiffSelection) => void
}

const noop: DiffActions = { openFinding: () => {} }

/** Shared with zones rendered in Monaco view zones, which React reaches through portals. */
export const DiffActionsContext = createContext<DiffActions>(noop)

export function useDiffActions(): DiffActions {
  return useContext(DiffActionsContext)
}
