import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, expect, test } from 'vitest'
import { apiClient, forgetClientSessionToken, SESSION_HEADER } from './client'

const seen: Record<string, string | null> = {}
// The global MSW server in test-setup also intercepts, so a request can reach a handler twice: count ids
const sessionCalls = new Set<string>()
const server = setupServer(
  http.post('/api/session', ({ requestId }) => {
    sessionCalls.add(requestId)
    return HttpResponse.json({ token: 't'.repeat(43), expiresAt: '2999-01-01T00:00:00Z' })
  }),
  http.post('/api/jobs/:id/cancel', ({ request }) => {
    seen.cancel = request.headers.get(SESSION_HEADER)
    return HttpResponse.json({}, { status: 202 })
  }),
  http.get('/api/jobs', ({ request }) => {
    seen.list = request.headers.get(SESSION_HEADER)
    return HttpResponse.json({ items: [] })
  }),
)

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterAll(() => server.close())
beforeEach(() => {
  forgetClientSessionToken()
  sessionCalls.clear()
})
afterEach(() => server.resetHandlers())

test('mutating calls through the shared client carry the session token', async () => {
  await apiClient.POST('/api/jobs/{id}/cancel', {
    params: { path: { id: '01M98QP1HHEZ4361MSQVK79TDJ' } },
  })
  expect(seen.cancel).toBe('t'.repeat(43))
})

test('reads carry no session token and the token is fetched once', async () => {
  await apiClient.GET('/api/jobs', {})
  expect(seen.list).toBeNull()
  await apiClient.POST('/api/jobs/{id}/cancel', {
    params: { path: { id: '01M98QP1HHEZ4361MSQVK79TDJ' } },
  })
  await apiClient.POST('/api/jobs/{id}/cancel', {
    params: { path: { id: '01M98QP1HHEZ4361MSQVK79TDJ' } },
  })
  expect(sessionCalls.size).toBe(1)
})
