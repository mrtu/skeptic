import createClient from 'openapi-fetch'
import type { paths } from './schema'

export const apiClient = createClient<paths>({ baseUrl: '' })

apiClient.use({
  onRequest({ request }) {
    if (request.method !== 'GET' && request.method !== 'HEAD' && request.method !== 'OPTIONS') {
      request.headers.set('X-Skeptic', '1')
    }
    return request
  },
})
