import { apiClient } from '../../api/client'

/** The header the backend's SessionTokenFilter checks on every mutating request. */
export const SESSION_HEADER = 'X-Skeptic-Session'

interface CachedToken {
  token: string
  expiresAt: number
}

let cached: CachedToken | undefined
let inFlight: Promise<string> | undefined

/**
 * The session token for mutating calls, kept in memory only (contract: `/api/session`).
 *
 * Asks again when there is none or when `expiresAt` has passed. Concurrent callers share one request.
 */
export async function sessionToken(now: () => number = Date.now): Promise<string> {
  if (cached && cached.expiresAt > now()) return cached.token
  if (!inFlight) {
    inFlight = fetchToken().finally(() => {
      inFlight = undefined
    })
  }
  return inFlight
}

async function fetchToken(): Promise<string> {
  const { data, error } = await apiClient.POST('/api/session')
  if (error || !data?.token) {
    throw new Error('Could not get a session token from the app')
  }
  const expiresAt = Date.parse(data.expiresAt)
  cached = { token: data.token, expiresAt: Number.isNaN(expiresAt) ? 0 : expiresAt }
  return data.token
}

/** Forgets the token, so the next call asks for a new one. Used after a 403 and by tests. */
export function forgetSessionToken(): void {
  cached = undefined
}

/**
 * Runs a mutating call with the session token. On a 403 the token may be stale (the app restarted), so it
 * asks for a new token and tries once more.
 */
export async function withSession<T extends { response: Response }>(
  call: (headers: Record<string, string>) => Promise<T>,
): Promise<T> {
  const first = await call({ [SESSION_HEADER]: await sessionToken() })
  if (first.response.status !== 403) return first
  forgetSessionToken()
  return call({ [SESSION_HEADER]: await sessionToken() })
}
