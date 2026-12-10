import { useCallback, useEffect, useSyncExternalStore } from 'react'
import { sameDraft, type ReviewDraft } from './model'

/**
 * The draft being edited, per PR: `base` is the saved draft the edits started from (its `version` goes with the
 * save), `local` the edits. Kept in memory outside the Review tab, so switching tabs keeps unsaved text, and never in
 * browser storage: agent text is untrusted and the server holds the draft.
 */
export interface DraftSession {
  base: ReviewDraft
  local: ReviewDraft
  /** The current draft from a 409 DRAFT_CONFLICT, until the user reapplies or discards. */
  conflict?: ReviewDraft
}

const sessions = new Map<number, DraftSession>()
const listeners = new Set<() => void>()

function emit() {
  for (const listener of listeners) listener()
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

/** For tests: forgets every session. */
export function resetDraftSessions(): void {
  sessions.clear()
  emit()
}

export function isDirty(session: DraftSession | undefined): boolean {
  return session !== undefined && !sameDraft(session.base, session.local)
}

/**
 * The PR's session, started from `server` (the draft the app served) and following it while nothing is edited. With
 * edits, a newer server draft waits: the save sends the base's version and a 409 brings the conflict.
 */
export function useDraftSession(pr: number, server: ReviewDraft | undefined) {
  const session = useSyncExternalStore(subscribe, () => sessions.get(pr))

  useEffect(() => {
    if (!server) return
    const was = sessions.get(pr)
    if (!was || (!was.conflict && !isDirty(was) && was.base !== server)) {
      sessions.set(pr, { base: server, local: server })
      emit()
    }
  }, [pr, server])

  const update = useCallback(
    (change: (was: DraftSession) => DraftSession) => {
      const was = sessions.get(pr)
      if (!was) return
      sessions.set(pr, change(was))
      emit()
    },
    [pr],
  )

  const dirty = isDirty(session)
  // Leaving the page with unsaved edits asks first
  useEffect(() => {
    if (!dirty) return
    const warn = (event: BeforeUnloadEvent) => event.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [dirty])

  return { session, update, dirty }
}
