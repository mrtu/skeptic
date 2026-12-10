// Wave UXb review, U8-5: a change of the PR's findings makes the PR's header counts and the queue's rows stale
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, renderHook, waitFor } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import type { ReactNode } from 'react'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import { sessionHandlers } from '../../mocks/session'
import type { Finding, NewFinding } from './api'
import { useAddFinding, useEditFinding } from './hooks'

const server = setupServer(...sessionHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => {
  server.resetHandlers()
  forgetSessionToken()
})
afterAll(() => server.close())

const PR = 18315
const FINDING = {
  key: '01JDFINDING0000000000000009',
  pr: PR,
  title: 'Added by hand',
  severity: 'WARNING',
  status: 'OPEN',
  anchors: [],
} as unknown as Finding

function wrapper() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  client.setQueryData(['pr', PR], { number: PR })
  client.setQueryData(['prs'], [])
  const Wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  )
  return { client, Wrapper }
}

describe('a change of the findings', () => {
  it('an added finding makes the PR and the queue stale, for their counts', async () => {
    server.use(http.post('/api/prs/:n/findings', () => HttpResponse.json(FINDING, { status: 201 })))
    const { client, Wrapper } = wrapper()
    const { result } = renderHook(() => useAddFinding(PR), { wrapper: Wrapper })
    await act(async () => {
      await result.current.mutateAsync({} as NewFinding)
    })
    await waitFor(() => expect(client.getQueryState(['pr', PR])?.isInvalidated).toBe(true))
    expect(client.getQueryState(['prs'])?.isInvalidated).toBe(true)
  })

  it('an edited finding does too', async () => {
    server.use(http.patch('/api/findings/:key', () => HttpResponse.json(FINDING)))
    const { client, Wrapper } = wrapper()
    const { result } = renderHook(() => useEditFinding(PR, FINDING.key), { wrapper: Wrapper })
    await act(async () => {
      await result.current.mutateAsync({ action: 'VOID' } as never)
    })
    await waitFor(() => expect(client.getQueryState(['pr', PR])?.isInvalidated).toBe(true))
  })
})
