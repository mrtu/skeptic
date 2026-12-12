import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { useCallback, useEffect, useMemo, useSyncExternalStore } from 'react'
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
  /** The page narrowed to one file at the PR's current head, for the code screen (§3.4: "the code screen asks for one path"). */
  file: (pr: number, path: string) => ['annotations', pr, '', 'file', path] as const,
}

/**
 * `GET /api/prs/{n}/annotations?paths=<path>` at the PR's current head: the annotations with a target in one file, its
 * merge-base side included. Anything but a page is an error, which the code screen says plainly.
 */
export async function fetchFileAnnotations(pr: number, path: string): Promise<AnnotationPage> {
  const { data, response } = await apiClient.GET('/api/prs/{n}/annotations', {
    params: { path: { n: pr }, query: { paths: [path] } },
    // The page changes when a note is added: never an answer from the browser's cache
    cache: 'no-store',
  })
  if (!response.ok || !data || !Array.isArray(data.items) || !Array.isArray(data.sources)) {
    throw new Error('Could not load the annotations')
  }
  return data
}

/** The newest page of a PR any surface holds, whatever head it was asked at. */
function heldPage(client: QueryClient, pr: number): AnnotationPage | undefined {
  let best: { page: AnnotationPage; at: number } | undefined
  for (const query of client.getQueryCache().findAll({ queryKey: annotationKeys.all(pr) })) {
    const data = query.state.data as HeldPage | undefined
    if (query.queryKey[3] !== 'page' || !data?.page) continue
    if (!best || query.state.dataUpdatedAt > best.at)
      best = { page: data.page, at: query.state.dataUpdatedAt }
  }
  return best?.page
}

/**
 * The PR's annotation page as the workspace already holds it, read without asking for it (REF-5): the time lines show
 * the notes of the page the diff fetched, and follow it when it is fetched again. Undefined until some surface holds
 * one.
 */
export function useHeldAnnotationPage(pr: number): AnnotationPage | undefined {
  const client = useQueryClient()
  const subscribe = useCallback(
    (onChange: () => void) => client.getQueryCache().subscribe(onChange),
    [client],
  )
  return useSyncExternalStore(subscribe, () => heldPage(client, pr))
}

/** One file's annotations in a PR, for the code screen. Off without a PR. */
export function useFileAnnotations(pr: number | undefined, path: string) {
  const query = useQuery({
    queryKey: annotationKeys.file(pr ?? 0, path),
    queryFn: () => fetchFileAnnotations(pr!, path),
    enabled: pr !== undefined,
    staleTime: STALE_MS,
    retry: false,
  })
  return {
    page: query.data,
    isPending: pr !== undefined && query.isPending,
    isError: query.isError,
  }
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
    // The page keeps its own ETag: the browser's cache never answers for it, so a 304 is the app's own
    cache: 'no-store',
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
export function useAnnotationPage(
  pr: number,
  head: string | undefined,
  { enabled = true }: { enabled?: boolean } = {},
) {
  const client = useQueryClient()
  const options = useMemo(() => pageQuery(client, pr, head), [client, pr, head])
  const query = useQuery({ ...options, enabled })

  // The code locator's own query of the page waits for this one rather than asking again (REF-2's resolver mounts
  // after this hook in the workspace, and a query in flight is joined, not repeated)
  useEffect(() => {
    if (head === undefined || !enabled) return
    const key = annotationKeys.resolutions(pr, head)
    const state = client.getQueryState(key)
    if (state?.data !== undefined || state?.fetchStatus === 'fetching') return
    void client.prefetchQuery({
      queryKey: key,
      queryFn: async () => pageResolutions((await client.fetchQuery(options)).page),
      staleTime: STALE_MS,
    })
  }, [client, options, pr, head, enabled])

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
