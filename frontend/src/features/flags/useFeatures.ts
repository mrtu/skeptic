import { useQuery } from '@tanstack/react-query'
import { useRef } from 'react'
import { apiClient } from '../../api/client'

/** How soon `/api/meta` is first asked again while it says the linter's answer is not known (F17-1). */
export const PROBE_POLL_MS = 3000

/**
 * The longest wait between asks (wave M3b review, N21-6). "Not known" also means the linter could not be checked
 * at all, a missing `python3` say, which no wait changes: the asks slow down rather than run every few seconds.
 */
export const PROBE_MAX_POLL_MS = 60_000

/**
 * `/api/meta`, for the feature flags and the edits switch. Fetched once, and again while it says the linter's
 * answer is not known yet, so edits open once the probe has answered: after `pollMs`, then twice as long each time
 * the answer is still not known, up to `maxPollMs`. A known answer starts the waits over.
 */
function useMeta<T>(
  select: (meta: Awaited<ReturnType<typeof fetchMeta>>) => T,
  pollMs?: number,
  maxPollMs = PROBE_MAX_POLL_MS,
) {
  // Answers in a row that said "not known", counted once per answer
  const streak = useRef({ count: 0, at: 0 })
  return useQuery({
    queryKey: ['meta'],
    queryFn: fetchMeta,
    select,
    refetchInterval: (query) => {
      if (pollMs === undefined || !query.state.data?.editsProbing) {
        streak.current = { count: 0, at: query.state.dataUpdatedAt }
        return false
      }
      if (query.state.dataUpdatedAt !== streak.current.at) {
        streak.current = { count: streak.current.count + 1, at: query.state.dataUpdatedAt }
      }
      return Math.min(pollMs * 2 ** Math.max(streak.current.count - 1, 0), maxPollMs)
    },
  })
}

async function fetchMeta() {
  const { data, error } = await apiClient.GET('/api/meta')
  if (error || !data) throw new Error('Failed to fetch features')
  return data
}

export function useFeatures() {
  return useMeta((meta) => meta.features ?? {})
}

/**
 * Why the app takes no human edits and no export, or undefined when it does (W-1): the skill's linter does not
 * accept a human pass yet. The text is the app's, shown as a text node.
 */
export function useEditsBlocked(
  pollMs = PROBE_POLL_MS,
  maxPollMs = PROBE_MAX_POLL_MS,
): string | undefined {
  return useMeta((meta) => meta.editsBlocked, pollMs, maxPollMs).data
}
