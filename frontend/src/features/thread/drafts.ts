import { useCallback, useSyncExternalStore } from 'react'

/** What the user typed in a finding's reply box: the message, and the context box when it is open. */
export interface Draft {
  text: string
  context?: string
}

const EMPTY: Draft = { text: '' }

// Kept per finding key outside the composer, so a draft outlives the box: another tab, "All findings", Escape, or
// another finding selected meanwhile (wave THR review, T6-3). Never shared between findings (T6-1).
const drafts = new Map<string, Draft>()
const listeners = new Set<() => void>()

function changed() {
  for (const listener of listeners) listener()
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/** The finding's draft, or an empty one. */
export function draftOf(findingKey: string): Draft {
  return drafts.get(findingKey) ?? EMPTY
}

/** Keeps the finding's draft, or forgets it when it is empty. */
export function keepDraft(findingKey: string, draft: Draft): void {
  if (draft.text === '' && draft.context === undefined) drafts.delete(findingKey)
  else drafts.set(findingKey, draft)
  changed()
}

/** For tests: every draft forgotten. */
export function forgetDrafts(): void {
  drafts.clear()
  changed()
}

/**
 * The finding's draft as state: what was kept for this finding, and a setter that keeps every change. A box handed
 * another finding shows that finding's draft, never carrying this one's over.
 */
export function useDraft(findingKey: string): [Draft, (change: Partial<Draft>) => void] {
  const draft = useSyncExternalStore(subscribe, () => draftOf(findingKey))
  const update = useCallback(
    (change: Partial<Draft>) => {
      const next: Draft = { ...draftOf(findingKey), ...change }
      if (next.context === undefined) delete next.context
      keepDraft(findingKey, next)
    },
    [findingKey],
  )
  return [draft, update]
}
