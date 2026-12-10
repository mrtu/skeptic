import { createContext, useContext } from 'react'
import type { components } from '../../api/schema'

type Side = components['schemas']['Side']
type LineRange = components['schemas']['LineRange']

/** Jumps a right-pane tab can ask of the workspace (P9). */
export interface WorkspaceJump {
  /**
   * Shows the lines: in the diff when the PR changes the file, else the file read-only at the head. False when there
   * is nowhere to show them (a base-side line of a file the PR does not change).
   */
  toLines: (path: string, side: Side, lines: LineRange) => boolean
}

export const WorkspaceJumpContext = createContext<WorkspaceJump | undefined>(undefined)

/** The workspace's jumps, or undefined outside a workspace. */
export function useWorkspaceJump(): WorkspaceJump | undefined {
  return useContext(WorkspaceJumpContext)
}
