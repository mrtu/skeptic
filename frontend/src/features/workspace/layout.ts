import { useCallback, useState } from 'react'

/** Pane widths in px and their ranges (UX §1.1): left 180-400, right 280-560. */
export const LEFT_RANGE = { min: 180, max: 400, initial: 280 } as const
export const RIGHT_RANGE = { min: 280, max: 560, initial: 360 } as const

export interface PaneLayout {
  left: number
  right: number
  leftCollapsed: boolean
  rightCollapsed: boolean
  /** The tree shows the PR's files only. Off by default: the whole repository (decision of 2026-12-10). */
  changedOnly: boolean
}

export const DEFAULT_LAYOUT: PaneLayout = {
  left: LEFT_RANGE.initial,
  right: RIGHT_RANGE.initial,
  leftCollapsed: false,
  rightCollapsed: false,
  changedOnly: false,
}

export function clamp(value: number, range: { min: number; max: number }): number {
  if (!Number.isFinite(value)) return range.min
  return Math.round(Math.min(range.max, Math.max(range.min, value)))
}

const PREFIX = 'skeptic.panes.'

/**
 * The layout this browser last used for a screen (`pr` or `code`). Storage may throw (private mode, blocked site
 * data) or hold anything: every value is checked and clamped, and the defaults stand in for what is missing.
 */
export function readLayout(screen: string): PaneLayout {
  let raw: string | null = null
  try {
    raw = window.localStorage.getItem(PREFIX + screen)
  } catch {
    return DEFAULT_LAYOUT
  }
  if (!raw) return DEFAULT_LAYOUT
  let parsed: unknown
  try {
    parsed = JSON.parse(raw)
  } catch {
    return DEFAULT_LAYOUT
  }
  if (parsed === null || typeof parsed !== 'object') return DEFAULT_LAYOUT
  const value = parsed as Record<string, unknown>
  const bool = (v: unknown, fallback: boolean) => (typeof v === 'boolean' ? v : fallback)
  return {
    left: typeof value.left === 'number' ? clamp(value.left, LEFT_RANGE) : DEFAULT_LAYOUT.left,
    right: typeof value.right === 'number' ? clamp(value.right, RIGHT_RANGE) : DEFAULT_LAYOUT.right,
    leftCollapsed: bool(value.leftCollapsed, false),
    rightCollapsed: bool(value.rightCollapsed, false),
    changedOnly: bool(value.changedOnly, false),
  }
}

export function writeLayout(screen: string, layout: PaneLayout): void {
  try {
    window.localStorage.setItem(PREFIX + screen, JSON.stringify(layout))
  } catch {
    // Kept for this page only
  }
}

/** The layout, kept per browser and screen. */
export function usePaneLayout(screen: string) {
  const [layout, setLayout] = useState(() => readLayout(screen))
  const update = useCallback(
    (change: Partial<PaneLayout> | ((was: PaneLayout) => Partial<PaneLayout>)) => {
      setLayout((was) => {
        const next = { ...was, ...(typeof change === 'function' ? change(was) : change) }
        next.left = clamp(next.left, LEFT_RANGE)
        next.right = clamp(next.right, RIGHT_RANGE)
        writeLayout(screen, next)
        return next
      })
    },
    [screen],
  )
  return [layout, update] as const
}
