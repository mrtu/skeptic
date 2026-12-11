/**
 * The history's query keys, apart from the hooks so the edits and the thread can make the history stale without
 * importing it (wave THR review, T7-4). No imports here.
 */

/** Every finding's history: the prefix of `eventsKey`. */
export const FINDING_EVENTS = 'finding-events'
/** Every PR's activity: the prefix of `activityKey`. */
export const PR_ACTIVITY = 'pr-activity'

export function eventsKey(key: string) {
  return [FINDING_EVENTS, key] as const
}

export function activityKey(pr: number) {
  return [PR_ACTIVITY, pr] as const
}
