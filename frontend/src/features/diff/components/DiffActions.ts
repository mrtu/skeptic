import { createContext, useContext } from 'react'

export interface DiffActions {
  selectedFindingKey?: string
  openFinding: (key: string) => void
}

const noop: DiffActions = { openFinding: () => {} }

/** Shared with zones rendered in Monaco view zones, which React reaches through portals. */
export const DiffActionsContext = createContext<DiffActions>(noop)

export function useDiffActions(): DiffActions {
  return useContext(DiffActionsContext)
}
