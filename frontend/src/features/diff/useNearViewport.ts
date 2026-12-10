import { useEffect, useRef, useState, type RefObject } from 'react'

/**
 * Whether the element is near the viewport, following it as the page scrolls, so a file's light diff mounts
 * as it comes near and unmounts once it is far again (U3-1: the DOM holds only the files around the viewport).
 * It turns true within `margin` of the viewport and false only beyond `keepMargin`, so a file that mounting
 * its neighbours pushes a little way off does not flip back and forth. `onLeave` runs just before it turns
 * false, while the content is still mounted, so the caller can measure it. Without IntersectionObserver
 * everything counts as near. The margins count from the nearest scroll container marked `data-scroll-root` (the
 * workspace's diff pane), or from the viewport when there is none. While the element is in a hidden subtree it
 * stays as it is.
 */
export function useNearViewport(
  ref: RefObject<Element | null>,
  margin = '800px',
  keepMargin = '3200px',
  onLeave?: () => void,
): boolean {
  const [near, setNear] = useState(() => typeof IntersectionObserver === 'undefined')
  const leave = useRef(onLeave)
  useEffect(() => {
    leave.current = onLeave
  })
  useEffect(() => {
    const element = ref.current
    if (!element || typeof IntersectionObserver === 'undefined') return
    const root = element.closest('[data-scroll-root]')
    const latest = (entries: IntersectionObserverEntry[]) =>
      entries.filter((e) => e.target === element).at(-1)
    const enter = new IntersectionObserver(
      (entries) => {
        if (latest(entries)?.isIntersecting) setNear(true)
      },
      { root, rootMargin: margin },
    )
    const exit = new IntersectionObserver(
      (entries) => {
        const entry = latest(entries)
        if (!entry || entry.isIntersecting) return
        // A hidden pane (an unchanged file in the centre) is not far away: its files stay as they were, so the
        // same scroll shows the same file when it comes back (wave UXb review, U8-3)
        if ((element as HTMLElement).closest?.('[hidden]')) return
        leave.current?.()
        setNear(false)
      },
      { root, rootMargin: keepMargin },
    )
    enter.observe(element)
    exit.observe(element)
    return () => {
      enter.disconnect()
      exit.disconnect()
    }
  }, [ref, margin, keepMargin])
  return near
}
