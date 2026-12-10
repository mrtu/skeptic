import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../../api/client'
import type { TreeListing } from './model'

/**
 * How long a folder's listing stays cached once nothing shows it (P5): a folder collapsed for a minute drops its
 * children, and opening it again asks again.
 */
export const COLLAPSED_CACHE_MS = 60_000

export const treeKeys = {
  listing: (sha: string, path: string) => ['tree', sha, path] as const,
}

/** No listing: the folder is not at the commit, as a folder that held only deleted files. */
export const ABSENT: TreeListing = { commit: '', path: '', entries: [], truncated: false }

export class TreeError extends Error {
  readonly status: number
  constructor(status: number) {
    super('Could not list this folder')
    this.name = 'TreeError'
    this.status = status
  }
}

/** One folder of the repository at a commit, asked for only while it is open. A commit never changes. */
export function useTreeListing(sha: string | undefined, path: string, enabled: boolean) {
  return useQuery({
    queryKey: treeKeys.listing(sha ?? '', path),
    enabled: enabled && sha !== undefined,
    staleTime: Infinity,
    gcTime: COLLAPSED_CACHE_MS,
    queryFn: async (): Promise<TreeListing> => {
      const { data, error, response } = await apiClient.GET('/api/code/{sha}/tree', {
        params: { path: { sha: sha! }, query: path === '' ? {} : { path } },
      })
      // A folder that is not at the commit holds only what the PR deleted. The root missing is the commit missing
      if (response.status === 404 && path !== '') return ABSENT
      if (error || !data) throw new TreeError(response.status)
      return data
    },
  })
}
