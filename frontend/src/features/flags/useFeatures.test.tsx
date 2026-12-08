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
})
