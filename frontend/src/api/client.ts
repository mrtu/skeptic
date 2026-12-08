import createClient from 'openapi-fetch'
import type { paths } from './schema'

export const apiClient = createClient<paths>({ baseUrl: '' })

/** The header the backend's SessionTokenFilter checks on every mutating request (contract: `/api/session`). */
export const SESSION_HEADER = 'X-Skeptic-Session'

let cached: { token: string; expiresAt: number } | undefined
let inFlight: Promise<string> | undefined

/** The session token, kept in memory only. Fetched once and again after `expiresAt`. Concurrent callers share one request. */
export async function clientSessionToken(now: () => number = Date.now): Promise<string> {
  if (cached && cached.expiresAt > now()) return cached.token
  if (!inFlight) {
    inFlight = (async () => {
      // Plain fetch, not apiClient: this request is the one mutating call that needs no token
      const response = await fetch('/api/session', {
        method: 'POST',
        headers: { 'X-Skeptic': '1' },
      })
      const body = (await response.json().catch(() => undefined)) as
        { token?: string; expiresAt?: string } | undefined
      if (!response.ok || !body?.token)
        throw new Error('Could not get a session token from the app')
      const expiresAt = Date.parse(body.expiresAt ?? '')
      cached = { token: body.token, expiresAt: Number.isNaN(expiresAt) ? 0 : expiresAt }
      return body.token
    })().finally(() => {
      inFlight = undefined
    })
  }
  return inFlight
}

/** Forgets the token, so the next mutating call asks for a new one (after an app restart, and in tests). */
export function forgetClientSessionToken(): void {
  cached = undefined
}

function isMutating(method: string): boolean {
  return method !== 'GET' && method !== 'HEAD' && method !== 'OPTIONS'
}

apiClient.use({
  async onRequest({ request }) {
    if (!isMutating(request.method)) return request
    request.headers.set('X-Skeptic', '1')
    const path = new URL(request.url, 'http://localhost').pathname
    if (path !== '/api/session' && !request.headers.has(SESSION_HEADER)) {
      request.headers.set(SESSION_HEADER, await clientSessionToken())
    }
    return request
  },
  async onResponse({ request, response }) {
    // An app restart issues a new token: forget the old one so the next call fetches it
    if (response.status === 403 && isMutating(request.method)) forgetClientSessionToken()
    return response
  },
})
