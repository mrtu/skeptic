import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import {
  createActivityHandlers,
  type ActivityMockOptions,
  type ActivityMockState,
} from '../../mocks/activity'
import { findingsHandlers } from '../../mocks/findings'
import { prsHandlers } from '../../mocks/prs'
import { sessionHandlers } from '../../mocks/session'
import { createThreadHandlers } from '../../mocks/threads'
import { ASK_META } from '../thread/test-utils'

export { renderWithClient, WithFindings } from '../thread/test-utils'

/**
 * An MSW server with the history mocks over the thread, findings, PRs and session mocks, fresh per test (the thread
 * mocks put the findings back as they were). `configure(options)` starts the test over with other options.
 */
export function useHistoryServer() {
  const server = setupServer()
  let state: ActivityMockState | undefined
  /** Every GET of the history the page made, as paths with their query. */
  const reads: string[] = []

  function configure(options: ActivityMockOptions = {}) {
    server.resetHandlers()
    reads.length = 0
    const activity = createActivityHandlers(options)
    state = activity.state
    server.use(
      ...activity.handlers,
      ...createThreadHandlers({}).handlers,
      http.get('/api/meta', () => HttpResponse.json(ASK_META)),
      ...sessionHandlers,
      ...prsHandlers,
      ...findingsHandlers,
      // A note's link looks its symbol up (REF-5): the index of these tests declares none
      http.get('/api/code/:sha/symbol', ({ params }) =>
        HttpResponse.json({ index: { commit: String(params.sha), state: 'READY' } }),
      ),
    )
  }

  beforeAll(() => {
    server.listen({ onUnhandledRequest: 'error' })
    server.events.on('request:start', ({ request }) => {
      const url = new URL(request.url)
      if (
        request.method === 'GET' &&
        (url.pathname.endsWith('/events') || url.pathname.endsWith('/activity'))
      ) {
        reads.push(`${url.pathname}${url.search}`)
      }
    })
  })
  beforeEach(() => {
    forgetSessionToken()
    configure()
  })
  afterEach(() => server.resetHandlers())
  afterAll(() => server.close())

  return {
    server,
    configure,
    reads,
    mock() {
      if (!state) throw new Error('No mock state outside a test')
      return state
    },
  }
}
