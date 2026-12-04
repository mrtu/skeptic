import { http, HttpResponse } from 'msw'

export const metaHandlers = [
  http.get('/api/meta', () => {
    return HttpResponse.json({
      name: 'skeptic',
      version: '0.1.0-dev',
      features: {
        'example-feature': true,
      },
    })
  }),
]
