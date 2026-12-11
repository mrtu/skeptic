import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import { buildCodeRef, type CodeRef, type LineRange, type Side } from './codeRef'

/** A PR's head and the merge-base of each of its heads, as `GET /api/prs/{n}` has them. */
export interface PrCommits {
  head?: string
  /** The merge-base of a head: the PR's current one when the head is not given. */
  mergeBaseOf: (head?: string) => string | undefined
}

/** The PR's commits, from the query the workspace already holds (`['pr', n]`). */
export function usePrCommits(pr: number): PrCommits {
  const { data } = useQuery({
    queryKey: ['pr', pr],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', { params: { path: { n: pr } } })
      return data ?? null
    },
  })
  const head = data?.head ?? data?.heads?.[0]?.head
  return {
    ...(head ? { head } : {}),
    mergeBaseOf: (at = head) =>
      data?.heads?.find((h) => h.head === at)?.mergeBase ?? data?.mergeBase,
  }
}

/**
 * The ref of lines named without a commit (a draft comment, a signal, a thread): at `head` for the head side, at its
 * merge-base for the base side. Undefined while the commits are not known, or when the fields make no ref.
 */
export function linesRef(
  commits: PrCommits,
  side: Side,
  path: string,
  lines: LineRange | undefined,
  head = commits.head,
): CodeRef | undefined {
  const commit = side === 'HEAD' ? head : commits.mergeBaseOf(head)
  if (!commit) return undefined
  return buildCodeRef({ commit, side, path, ...(lines ? { lines } : {}) })
}
