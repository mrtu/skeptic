import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { renderHook, waitFor } from '@testing-library/react'
import type { ReactNode } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { apiClient } from '../../api/client'
import { annotationPage, ANNOTATION_MOCK_PR } from '../../mocks/annotations'
import { annotationKeys, fetchAnnotationPage, useAnnotationPage } from './api'

const HEAD = 'c0ffee0000000000000000000000000000018340'

interface Sent {
  path: string
  head?: string
  ifNoneMatch?: string
}

// The app's annotation endpoint, with an ETag it honours: the API client answered here, not through MSW, so each
// call is seen once and answered by this test alone
const sent: Sent[] = []
let etag = '"v1"'
let answer: 'page' | 'garbage' | 'error' = 'page'

beforeEach(() => {
  vi.spyOn(apiClient, 'GET').mockImplementation((async (path: string, init: unknown) => {
    const params = (
      init as { params: { query?: { head?: string }; header?: Record<string, string> } }
    ).params
    const ifNoneMatch = params.header?.['If-None-Match']
    sent.push({
      path,
      ...(params.query?.head ? { head: params.query.head } : {}),
      ...(ifNoneMatch ? { ifNoneMatch } : {}),
    })
    if (answer === 'error') return { error: {}, response: new Response(null, { status: 500 }) }
    if (answer === 'garbage')
      return { data: { items: 'no' }, response: new Response('{}', { status: 200 }) }
    if (ifNoneMatch === etag)
      return { error: '', response: new Response(null, { status: 304, headers: { ETag: etag } }) }
    return {
      data: annotationPage(ANNOTATION_MOCK_PR, new URL('http://localhost/')),
      response: new Response('{}', { status: 200, headers: { ETag: etag } }),
    }
  }) as never)
})
afterEach(() => {
  vi.restoreAllMocks()
  sent.length = 0
  etag = '"v1"'
  answer = 'page'
})

function client() {
  return new QueryClient({ defaultOptions: { queries: { retry: false } } })
}

describe('fetchAnnotationPage', () => {
  it('sends the held page’s ETag and keeps the page on a 304', async () => {
    const qc = client()
    const first = await fetchAnnotationPage(qc, ANNOTATION_MOCK_PR, HEAD)
    expect(first.etag).toBe('"v1"')
    expect(sent[0]).toEqual({ path: '/api/prs/{n}/annotations', head: HEAD })
    qc.setQueryData(annotationKeys.page(ANNOTATION_MOCK_PR, HEAD), first)

    const again = await fetchAnnotationPage(qc, ANNOTATION_MOCK_PR, HEAD)
    expect(sent[1]!.ifNoneMatch).toBe('"v1"')
    expect(again).toBe(first)

    etag = '"v2"'
    const changed = await fetchAnnotationPage(qc, ANNOTATION_MOCK_PR, HEAD)
    expect(changed).not.toBe(first)
    expect(changed.etag).toBe('"v2"')
  })

  it('fills the code locator’s resolutions from the same page', async () => {
    const qc = client()
    await fetchAnnotationPage(qc, ANNOTATION_MOCK_PR, HEAD)
    const map = qc.getQueryData<Map<string, unknown>>(
      annotationKeys.resolutions(ANNOTATION_MOCK_PR, HEAD),
    )
    expect(map?.size).toBeGreaterThan(100)
  })

  it('throws for anything but a page', async () => {
    answer = 'garbage'
    await expect(fetchAnnotationPage(client(), ANNOTATION_MOCK_PR, HEAD)).rejects.toThrow(
      /Could not load the annotations/,
    )
    answer = 'error'
    await expect(fetchAnnotationPage(client(), ANNOTATION_MOCK_PR, HEAD)).rejects.toThrow(
      /Could not load the annotations/,
    )
  })
})

describe('useAnnotationPage', () => {
  it('asks once for every caller of a head, and again with the ETag when the findings refresh', async () => {
    const qc = client()
    const wrapper = ({ children }: { children: ReactNode }) => (
      <QueryClientProvider client={qc}>{children}</QueryClientProvider>
    )
    const a = renderHook(() => useAnnotationPage(ANNOTATION_MOCK_PR, HEAD), { wrapper })
    renderHook(() => useAnnotationPage(ANNOTATION_MOCK_PR, HEAD), { wrapper })
    await waitFor(() => expect(a.result.current.page).toBeDefined())
    expect(sent).toHaveLength(1)
    // The code locator's own query of the page is answered from it, with no request of its own
    expect(qc.getQueryData(annotationKeys.resolutions(ANNOTATION_MOCK_PR, HEAD))).toBeInstanceOf(
      Map,
    )

    // A finding edited: /findings is fetched again, and the page is asked for with its ETag
    await qc.fetchQuery({ queryKey: ['findings', ANNOTATION_MOCK_PR], queryFn: () => [] })
    expect(sent).toHaveLength(1)
    await qc.fetchQuery({
      queryKey: ['findings', ANNOTATION_MOCK_PR],
      queryFn: () => [],
      staleTime: 0,
    })
    await waitFor(() => expect(sent).toHaveLength(2))
    expect(sent[1]!.ifNoneMatch).toBe('"v1"')
    // Another PR's findings do not touch it
    await qc.fetchQuery({ queryKey: ['findings', 1], queryFn: () => [] })
    await qc.fetchQuery({ queryKey: ['findings', 1], queryFn: () => [], staleTime: 0 })
    await new Promise((r) => setTimeout(r, 20))
    expect(sent).toHaveLength(2)
  })

  it('says when the page could not load', async () => {
    answer = 'error'
    const qc = client()
    const { result } = renderHook(() => useAnnotationPage(ANNOTATION_MOCK_PR, HEAD), {
      wrapper: ({ children }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>,
    })
    await waitFor(() => expect(result.current.isError).toBe(true))
    expect(result.current.page).toBeUndefined()
  })
})
