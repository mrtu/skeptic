import { describe, it, expect, beforeAll, afterEach, afterAll } from 'vitest'
import { setupServer } from 'msw/node'
import { http, HttpResponse } from 'msw'
import { apiClient } from './client'

const server = setupServer()

beforeAll(() => server.listen())
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

describe('API Client', () => {
  it('adds X-Skeptic header to POST requests', async () => {
    let receivedHeaders: Headers | undefined

    server.use(
      http.post('/api/test', ({ request }) => {
        receivedHeaders = request.headers
        return HttpResponse.json({ ok: true })
      }),
    )

    await apiClient.POST('/api/test' as never, { body: { test: true } } as never)

    expect(receivedHeaders?.get('X-Skeptic')).toBe('1')
  })

  it('adds X-Skeptic header to PUT requests', async () => {
    let receivedHeaders: Headers | undefined

    server.use(
      http.put('/api/test', ({ request }) => {
        receivedHeaders = request.headers
        return HttpResponse.json({ ok: true })
      }),
    )

    await apiClient.PUT('/api/test' as never, { body: { test: true } } as never)

    expect(receivedHeaders?.get('X-Skeptic')).toBe('1')
  })

  it('adds X-Skeptic header to DELETE requests', async () => {
    let receivedHeaders: Headers | undefined

    server.use(
      http.delete('/api/test', ({ request }) => {
        receivedHeaders = request.headers
        return HttpResponse.json({ ok: true })
      }),
    )

    await apiClient.DELETE('/api/test' as never)

    expect(receivedHeaders?.get('X-Skeptic')).toBe('1')
  })

  it('does not add X-Skeptic header to GET requests', async () => {
    let receivedHeaders: Headers | undefined

    server.use(
      http.get('/api/test', ({ request }) => {
        receivedHeaders = request.headers
        return HttpResponse.json({ ok: true })
      }),
    )

    await apiClient.GET('/api/test' as never)

    expect(receivedHeaders?.get('X-Skeptic')).toBeNull()
  })

  it('does not add X-Skeptic header to HEAD requests', async () => {
    let receivedHeaders: Headers | undefined

    server.use(
      http.head('/api/test', ({ request }) => {
        receivedHeaders = request.headers
        return new HttpResponse(null, { status: 200 })
      }),
    )

    await apiClient.HEAD('/api/test' as never)

    expect(receivedHeaders?.get('X-Skeptic')).toBeNull()
  })
})
