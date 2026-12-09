import { useCallback, useEffect, useRef } from 'react'

/** How long the cursor rests before the symbol panel follows it. */
export const FOLLOW_MS = 250

/**
 * Applies the latest of a run of values once they stop coming for `ms`: the symbol panel follows the cursor only
 * where it rests, so holding an arrow key asks the app nothing on the way (UI4-4). `cancel` drops a pending value,
 * for an explicit action that takes over.
 */
export function useFollow<T>(apply: (value: T) => void, ms = FOLLOW_MS) {
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const latest = useRef(apply)
  useEffect(() => {
    latest.current = apply
  })
  useEffect(() => () => clearTimeout(timer.current), [])
  const follow = useCallback(
    (value: T) => {
      clearTimeout(timer.current)
      timer.current = setTimeout(() => latest.current(value), ms)
    },
    [ms],
  )
  const cancel = useCallback(() => clearTimeout(timer.current), [])
  return { follow, cancel }
}
