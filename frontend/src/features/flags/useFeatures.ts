import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'

/** How often `/api/meta` is asked again while it says the linter is being probed (F17-1). */
export const PROBE_POLL_MS = 3000

/**
 * `/api/meta`, for the feature flags and the edits switch. Fetched once, and again every `pollMs` while it says the
 * linter's answer is not known yet, so edits open once the probe has answered.
 */
function useMeta<T>(select: (meta: Awaited<ReturnType<typeof fetchMeta>>) => T, pollMs?: number) {
  return useQuery({
    queryKey: ['meta'],
    queryFn: fetchMeta,
    select,
    refetchInterval: (query) =>
      pollMs !== undefined && query.state.data?.editsProbing ? pollMs : false,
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
export function useEditsBlocked(pollMs = PROBE_POLL_MS): string | undefined {
  return useMeta((meta) => meta.editsBlocked, pollMs).data
}
