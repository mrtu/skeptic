import { http, HttpResponse } from 'msw'

export const sessionHandlers = [
  http.post('/api/session', () => {
    return HttpResponse.json({
      token: 'mock-session-token-' + Math.random().toString(36).substring(2, 15),
      expiresAt: new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString(),
    })
  }),
]
