import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { useEffect, useMemo } from 'react'
import { apiClient } from '../../api/client'
import { pageResolutions } from '../refs'
import type { AnnotationPage } from './types'

/** A page and the `ETag` it came with, sent back as `If-None-Match` the next time. */
export interface HeldPage {
  page: AnnotationPage
  etag?: string
}

export const annotationKeys = {
  /** Every annotation query of a PR: the page, and the code locator's resolutions of it. */
  all: (pr: number) => ['annotations', pr] as const,
  page: (pr: number, head: string | undefined) => ['annotations', pr, head ?? '', 'page'] as const,
  /** The code locator's resolutions by ref text (`features/refs`), filled from the same page. */
  resolutions: (pr: number, head: string | undefined) => ['annotations', pr, head ?? ''] as const,
}

/** The kind endpoints whose changes change the page: a finding edited, a job's new hints, a thread sync. */
const SOURCES = new Set(['findings', 'hints', 'threads'])
/** How long a page is fresh: refetches in between ask with its `ETag`, and a 304 costs nothing. */
const STALE_MS = 30_000

/**
 * `GET /api/prs/{n}/annotations` for a head (§3.4), sending the held page's `ETag` as `If-None-Match`: a 304 keeps the
 * page held. Anything but a page is an error, which the diff says plainly.
 */
export async function fetchAnnotationPage(
  client: QueryClient,
  pr: number,
  head: string | undefined,
): Promise<HeldPage> {
  const held = client.getQueryData<HeldPage>(annotationKeys.page(pr, head))
  const { data, response } = await apiClient.GET('/api/prs/{n}/annotations', {
    params: {
      path: { n: pr },
      query: head ? { head } : {},
      ...(held?.etag ? { header: { 'If-None-Match': held.etag } } : {}),
    },
  })
  if (response.status === 304 && held) return held
  if (!response.ok || !data || !Array.isArray(data.items) || !Array.isArray(data.sources)) {
    throw new Error('Could not load the annotations')
  }
  const etag = response.headers.get('ETag')
  const next: HeldPage = { page: data, ...(etag ? { etag } : {}) }
  // The code locator reads the same page's resolutions: given here, it needs no request of its own
  client.setQueryData(annotationKeys.resolutions(pr, head), pageResolutions(data))
  return next
}

function pageQuery(client: QueryClient, pr: number, head: string | undefined) {
  return {
    queryKey: annotationKeys.page(pr, head),
    queryFn: () => fetchAnnotationPage(client, pr, head),
    staleTime: STALE_MS,
  }
}

/**
 * The PR's annotation page at a head: one query per PR and head, whoever asks. It is fetched again, with its `ETag`,
 * when a finding, hint or thread query of the PR refreshes (an edit, a job's end, a sync), as `/findings` is.
 */
export function useAnnotationPage(pr: number, head: string | undefined) {
  const client = useQueryClient()
  const options = useMemo(() => pageQuery(client, pr, head), [client, pr, head])
  const query = useQuery(options)

  // The code locator's own query of the page waits for this one rather than asking again (REF-2's resolver mounts
  // after this hook in the workspace, and a query in flight is joined, not repeated)
  useEffect(() => {
    if (head === undefined) return
    const key = annotationKeys.resolutions(pr, head)
    const state = client.getQueryState(key)
    if (state?.data !== undefined || state?.fetchStatus === 'fetching') return
    void client.prefetchQuery({
      queryKey: key,
      queryFn: async () => pageResolutions((await client.fetchQuery(options)).page),
      staleTime: STALE_MS,
    })
  }, [client, options, pr, head])

  // A kind endpoint that refreshes (not its first load) means the page may have changed
  useEffect(() => {
    return client.getQueryCache().subscribe((event) => {
      if (event.type !== 'updated' || event.action.type !== 'success') return
      const [name, of] = event.query.queryKey as readonly unknown[]
      if (of !== pr || typeof name !== 'string' || !SOURCES.has(name)) return
      if (event.query.state.dataUpdateCount < 2) return
      void client.invalidateQueries(
        { queryKey: annotationKeys.page(pr, head), exact: true },
        { cancelRefetch: false },
      )
    })
  }, [client, pr, head])

  return {
    page: query.data?.page,
    isPending: query.isPending,
    isError: query.isError,
  }
}
