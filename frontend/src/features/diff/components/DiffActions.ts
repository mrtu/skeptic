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

/** Lines flashed for a moment when a finding or hint is jumped to (P9): 1.5 s. */
export interface FlashTarget {
  path: string
  side: Side
  start: number
  end: number
  /** A new one for every jump, so the same lines flash again. */
  nonce: number
}

/** How long the jumped-to lines flash. */
export const FLASH_MS = 1500

/** Where the diff is told to go: a file, and a finding or hint in it, from the tree, the findings pane or the URL. */
export interface RevealRequest {
  path: string
  /** A zone to land on: `finding:<key>` or `hint:<id>` or `thread:<id>`, as `data-zone` names it. */
  zone?: string
  /** The lines to flash, once the zone is shown. */
  lines?: { side: Side; start: number; end: number }
  /** Opens the file in the editor too (S2's focused file): a click on it in the tree. */
  focus?: boolean
  nonce: number
}

/** Who selected a finding: the diff (a click or focus in a zone) does not scroll the diff again. */
export type SelectionSource = 'diff' | 'pane'

export interface DiffActions {
  selectedFindingKey?: string
  openFinding: (key: string, from?: SelectionSource) => void
  /** The lines to flash now, if any. */
  flash?: FlashTarget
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
