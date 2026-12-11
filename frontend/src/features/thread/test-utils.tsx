import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { act, render } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import type { ReactNode } from 'react'
import { afterAll, afterEach, beforeAll, beforeEach, vi } from 'vitest'
import { apiClient, forgetSessionToken } from '../../api/client'
import { createActivityHandlers } from '../../mocks/activity'
import { findingsHandlers } from '../../mocks/findings'
import { MOCK_META } from '../../mocks/meta'
import { prsHandlers } from '../../mocks/prs'
import { sessionHandlers } from '../../mocks/session'
import { createThreadHandlers, type ThreadMockOptions } from '../../mocks/threads'
import type { Finding } from './api'
import { forgetDrafts } from './drafts'

/** `/api/meta` with the reply settings the contract adds (THR §10). */
export const ASK_META = {
  ...MOCK_META,
  askModel: 'claude-opus-5-5',
  askEffort: 'medium',
  askBudgetUsd: 2,
}

/**
 * An MSW server with the thread mocks over the app's findings, PRs and session mocks, fresh per test.
 * `configure(options)` starts the test over with other options, before anything renders.
 */
export function useThreadServer() {
  const server = setupServer()
  let current: ReturnType<typeof createThreadHandlers> | undefined

  function configure(options: ThreadMockOptions) {
    server.resetHandlers()
    current = createThreadHandlers(options)
    server.use(
      ...current.handlers,
      // The opened finding reads its history too
      ...createActivityHandlers().handlers,
      http.get('/api/meta', () => HttpResponse.json(ASK_META)),
      ...sessionHandlers,
      ...prsHandlers,
      ...findingsHandlers,
    )
  }

  beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
  beforeEach(() => {
    forgetSessionToken()
    forgetDrafts()
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    configure({})
  })
  afterEach(() => {
    server.resetHandlers()
    vi.unstubAllGlobals()
  })
  afterAll(() => server.close())

  return {
    server,
    configure,
    mock() {
      if (!current) throw new Error('No mock state outside a test')
      return current
    },
  }
}

/** A stand-in for the browser's EventSource: the test sends what the job's stream would. */
export class FakeEventSource {
  static instances: FakeEventSource[] = []
  readonly listeners = new Map<string, ((e: MessageEvent) => void)[]>()
  onerror: (() => void) | null = null
  closed = false
  readonly url: string
  constructor(url: string) {
    this.url = url
    FakeEventSource.instances.push(this)
  }
  addEventListener(type: string, listener: (e: MessageEvent) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener])
  }
  close() {
    this.closed = true
  }
  emit(type: string, data: unknown) {
    act(() => {
      for (const l of this.listeners.get(type) ?? []) {
        l(new MessageEvent(type, { data: JSON.stringify(data) }))
      }
    })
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
    queryKey: ['findings', pr],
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

/** Pastes plain text into a CodeMirror editor, at its cursor (the editor reads text/plain only). */
export async function pasteInto(label: string, text: string) {
  const { waitFor } = await import('@testing-library/react')
  const content = await waitFor(() => {
    const found = document.querySelector<HTMLElement>(`.cm-content[aria-label="${label}"]`)
    if (!found) throw new Error(`No editor ${label}`)
    return found
  })
  const event = new Event('paste', { bubbles: true, cancelable: true })
  Object.defineProperty(event, 'clipboardData', {
    value: { getData: (type: string) => (type === 'text/plain' ? text : '') },
  })
  act(() => {
    content.dispatchEvent(event)
  })
  return content
}
