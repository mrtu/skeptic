import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'

/** `/api/meta`, fetched once for the feature flags and the edits switch. */
function useMeta<T>(select: (meta: Awaited<ReturnType<typeof fetchMeta>>) => T) {
  return useQuery({ queryKey: ['meta'], queryFn: fetchMeta, select })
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
export function useEditsBlocked(): string | undefined {
  return useMeta((meta) => meta.editsBlocked).data
}
