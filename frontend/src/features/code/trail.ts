import { useSyncExternalStore } from 'react'
import { sameLocation } from './location'
import type { CodeLocation } from './types'

export interface TrailEntry extends CodeLocation {
  /** What took the user here, for the trail list. Untrusted when it names a symbol: shown as text. */
  label?: string
}

export interface TrailSnapshot {
  entries: readonly TrailEntry[]
  /** The entry the user is on, -1 when the trail is empty. */
  index: number
}

/** The longest trail kept. The oldest entries drop off first. */
export const TRAIL_LIMIT = 100

/**
 * The back and forward stack of navigations (DESIGN §11.2). A visit after going back drops the forward entries,
 * as a browser does. Snapshots are immutable, so React can compare them.
 */
export class Trail {
  private snapshot: TrailSnapshot = { entries: [], index: -1 }
  private readonly listeners = new Set<() => void>()
  private readonly limit: number

  constructor(limit = TRAIL_LIMIT) {
    this.limit = limit
  }

  readonly subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  readonly getSnapshot = (): TrailSnapshot => this.snapshot

  current(): TrailEntry | undefined {
    return this.snapshot.entries[this.snapshot.index]
  }

  canGoBack(): boolean {
    return this.snapshot.index > 0
  }

  canGoForward(): boolean {
    return this.snapshot.index < this.snapshot.entries.length - 1
  }

  /**
   * Records arriving at a place. Arriving where the trail already is changes nothing, so a route that reports
   * every location it shows can call this freely. Returns whether an entry was added.
   */
  visit(entry: TrailEntry): boolean {
    const here = this.current()
    if (here && sameLocation(here, entry)) return false
    const kept = this.snapshot.entries.slice(0, this.snapshot.index + 1)
    kept.push({ ...entry })
    const entries = kept.length > this.limit ? kept.slice(kept.length - this.limit) : kept
    this.set({ entries, index: entries.length - 1 })
    return true
  }

  /** Moves one entry back and returns it, or undefined at the start. */
  back(): TrailEntry | undefined {
    if (!this.canGoBack()) return undefined
    this.set({ ...this.snapshot, index: this.snapshot.index - 1 })
    return this.current()
  }

  /** Moves one entry forward and returns it, or undefined at the end. */
  forward(): TrailEntry | undefined {
    if (!this.canGoForward()) return undefined
    this.set({ ...this.snapshot, index: this.snapshot.index + 1 })
    return this.current()
  }

  /** Jumps to an entry in the list, keeping the entries after it for forward. */
  goTo(index: number): TrailEntry | undefined {
    if (index < 0 || index >= this.snapshot.entries.length) return undefined
    this.set({ ...this.snapshot, index })
    return this.current()
  }

  clear(): void {
    this.set({ entries: [], index: -1 })
  }

  private set(next: TrailSnapshot) {
    this.snapshot = next
    this.listeners.forEach((listener) => listener())
  }
}

/** The app's one trail, in memory for the browser session, shared by the code screen and the PR workspace. */
export const trail = new Trail()

export function useTrail(store: Trail = trail): TrailSnapshot {
  return useSyncExternalStore(store.subscribe, store.getSnapshot)
}
