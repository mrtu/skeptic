import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import { setupServer } from 'msw/node'
import type { ReactNode } from 'react'
import { afterAll, afterEach, beforeAll, beforeEach } from 'vitest'
import { apiClient } from '../../api/client'
import { createEditsHandlers, type EditsMockOptions, type EditsMockState } from '../../mocks/edits'
import { findingsKey } from './hooks'
import { forgetSessionToken } from '../../api/client'
import type { Finding } from './api'

/**
 * An MSW server with the edits mocks, fresh state per test. Call once at the top of a test file.
 * `configure(options)` starts the current test over with other mock options, before anything renders.
 * `mock().state` is the current test's state.
 */
export function useEditsServer() {
  const server = setupServer()
  let current: ReturnType<typeof createEditsHandlers> | undefined

  function configure(options: EditsMockOptions) {
    server.resetHandlers()
    current = createEditsHandlers(options)
    server.use(...current.handlers)
  }

  beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
  beforeEach(() => {
    forgetSessionToken()
    configure({})
  })
  afterEach(() => server.resetHandlers())
  afterAll(() => server.close())

  return {
    server,
    configure,
    mock(): { state: EditsMockState } {
      if (!current) throw new Error('No mock state outside a test')
      return current
    },
  }
}

/** Loads the PR's findings with the route's query key and hands them to the children. */
export function WithFindings({
  pr,
  children,
}: {
  pr: number
  children: (findings: Finding[]) => ReactNode
}) {
  const { data } = useQuery({
    queryKey: findingsKey(pr),
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/findings', {
        params: { path: { n: pr } },
      })
      return data ?? []
    },
  })
  return data ? <>{children(data)}</> : <div>Loading</div>
}

export function renderWithClient(ui: ReactNode) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  return { client, ...render(<QueryClientProvider client={client}>{ui}</QueryClientProvider>) }
}
