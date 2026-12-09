import type { ReactNode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { renderHook, waitFor } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import { metaHandlers } from '../../mocks/meta'
import { useEditsBlocked, useFeatures } from './useFeatures'

const server = setupServer(...metaHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

function wrapper({ children }: { children: ReactNode }) {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: {
        retry: false,
      },
    },
  })
  return <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
}

describe('useFeatures', () => {
  it('fetches feature flags from /api/meta', async () => {
    const { result } = renderHook(() => useFeatures(), { wrapper })

    await waitFor(() => {
      expect(result.current.isSuccess).toBe(true)
    })

    expect(result.current.data).toEqual({
      'example-feature': true,
    })
  })
})

describe('useEditsBlocked', () => {
  it('is undefined while the app takes edits', async () => {
    const { result } = renderHook(() => ({ blocked: useEditsBlocked(), features: useFeatures() }), {
      wrapper,
    })
    await waitFor(() => expect(result.current.features.isSuccess).toBe(true))
    expect(result.current.blocked).toBeUndefined()
  })

  it("is the app's reason while the linter refuses a human pass", async () => {
    server.use(
      http.get('/api/meta', () =>
        HttpResponse.json({
          name: 'skeptic',
          version: 'dev',
          features: {},
          editsBlocked: 'The linter does not accept a human pass yet',
        }),
      ),
    )
    const { result } = renderHook(() => useEditsBlocked(), { wrapper })
    await waitFor(() => expect(result.current).toBe('The linter does not accept a human pass yet'))
  })

  it('asks again while the linter is being probed, so edits open without a reload (F17-1)', async () => {
    let probing = true
    let calls = 0
    server.use(
      http.get('/api/meta', () => {
        calls++
        return HttpResponse.json({
          name: 'skeptic',
          version: 'dev',
          features: {},
          ...(probing
            ? { editsBlocked: 'The linter could not be checked: being probed', editsProbing: true }
            : {}),
        })
      }),
    )
    const { result } = renderHook(() => useEditsBlocked(20), { wrapper })
    await waitFor(() => expect(result.current).toMatch(/being probed/))
    // The probe answers: the next ask opens edits, with no reload and no focus change
    probing = false
    await waitFor(() => expect(result.current).toBeUndefined())
    // Known now: no more asking
    const settled = calls
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(calls).toBe(settled)
  })

  it('does not ask again for a rejection, which only a new linter changes', async () => {
    let calls = 0
    server.use(
      http.get('/api/meta', () => {
        calls++
        return HttpResponse.json({
          name: 'skeptic',
          version: 'dev',
          features: {},
          editsBlocked: 'The linter rejects the human pass',
        })
      }),
    )
    const { result } = renderHook(() => useEditsBlocked(20), { wrapper })
    await waitFor(() => expect(result.current).toMatch(/rejects/))
    const answered = calls
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(calls).toBe(answered)
  })
})
