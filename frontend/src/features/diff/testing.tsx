import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import type { ReactElement } from 'react'

export function renderWithQueries(ui: ReactElement) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  return { client, ...render(<QueryClientProvider client={client}>{ui}</QueryClientProvider>) }
}

/**
 * A stand-in IntersectionObserver the test drives by hand, so lazy mounting is tested without
 * layout or timers. `reveal` reports the given elements, or all observed ones, as intersecting.
 */
export class FakeIntersectionObserver {
  static instances = new Set<FakeIntersectionObserver>()
  static revealOnObserve = false
  readonly observed = new Set<Element>()
  private readonly callback: IntersectionObserverCallback

  constructor(callback: IntersectionObserverCallback) {
    this.callback = callback
    FakeIntersectionObserver.instances.add(this)
  }

  observe(element: Element) {
    this.observed.add(element)
    if (FakeIntersectionObserver.revealOnObserve) this.fire([element])
  }

  unobserve(element: Element) {
    this.observed.delete(element)
  }

  disconnect() {
    this.observed.clear()
    FakeIntersectionObserver.instances.delete(this)
  }

  takeRecords(): IntersectionObserverEntry[] {
    return []
  }

  private fire(elements: Element[], isIntersecting = true) {
    const entries = elements.map(
      (target) => ({ target, isIntersecting }) as unknown as IntersectionObserverEntry,
    )
    this.callback(entries, this as unknown as IntersectionObserver)
  }

  static reveal(match: (element: Element) => boolean = () => true) {
    FakeIntersectionObserver.report(match, true)
  }

  /** Reports the matching observed elements as far from the viewport again. */
  static hide(match: (element: Element) => boolean = () => true) {
    FakeIntersectionObserver.report(match, false)
  }

  private static report(match: (element: Element) => boolean, isIntersecting: boolean) {
    // A copy: firing can disconnect an observer, which removes it from the set
    for (const observer of Array.from(FakeIntersectionObserver.instances)) {
      const hits = [...observer.observed].filter(match)
      if (hits.length > 0) observer.fire(hits, isIntersecting)
    }
  }

  static reset() {
    FakeIntersectionObserver.instances.clear()
    FakeIntersectionObserver.revealOnObserve = false
  }
}
