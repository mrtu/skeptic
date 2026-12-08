import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { apiClient, sessionToken } from '../../api/client'
import { editFinding, EditError, exportPr } from './api'
import { useEditsServer } from './test-utils'

const { server, mock } = useEditsServer()

/**
 * The one session-token path of the shared client (U6-2), as edits use it: the mock app checks the token and
 * plays an app restart by changing it.
 */
describe('session token', () => {
  it('is fetched once and shared by concurrent callers', async () => {
    const [a, b] = await Promise.all([sessionToken(), sessionToken()])
    expect(a).toBe(mock().state.token)
    expect(b).toBe(a)
    await sessionToken()
    expect(mock().state.sessions).toBe(1)
  })

  it('is fetched again once it has expired', async () => {
    const expiry = Date.parse('2099-01-01T00:00:00Z')
    await sessionToken(() => 0)
    await sessionToken(() => expiry - 1)
    expect(mock().state.sessions).toBe(1)
    await sessionToken(() => expiry)
    expect(mock().state.sessions).toBe(2)
  })

  it('fails clearly when the app gives no token', async () => {
    server.use(http.post('/api/session', () => new HttpResponse(null, { status: 500 })))
    await expect(sessionToken()).rejects.toThrow('Could not get a session token')
  })

  it('is carried by edit and export calls in the session header', async () => {
    await editFinding('01JDED1T000000000000000001', { severity: 'NIT' })
    await exportPr(18287)
    expect(mock().state.requests.map((r) => [r.path, r.token])).toEqual([
      ['/api/findings/01JDED1T000000000000000001', mock().state.token],
      ['/api/prs/18287/export', mock().state.token],
    ])
    expect(mock().state.sessions).toBe(1)
  })

  it('after an app restart, an edit is sent once more with a new token and succeeds', async () => {
    await editFinding('01JDED1T000000000000000001', { severity: 'NIT' })
    mock().state.token = 'a-new-token-after-restart-00000000000'

    const finding = await editFinding('01JDED1T000000000000000001', { severity: 'WARNING' })

    expect(finding.severity).toBe('WARNING')
    expect(mock().state.requests.map((r) => r.token)).toEqual([
      'mock-edits-session-token-0000000000000001',
      'mock-edits-session-token-0000000000000001',
      'a-new-token-after-restart-00000000000',
    ])
    expect(mock().state.requests[2].body).toEqual({ severity: 'WARNING' })
  })

  it('any mutating call through the shared client retries the same way', async () => {
    await sessionToken()
    mock().state.token = 'a-new-token-after-restart-00000000000'
    const { response } = await apiClient.POST('/api/prs/{n}/export', {
      params: { path: { n: 18287 } },
    })
    expect(response.status).toBe(202)
    expect(mock().state.sessions).toBe(2)
  })

  it('is retried once after a 403 and then gives up with the problem', async () => {
    server.use(
      http.post('/api/session', () =>
        HttpResponse.json({
          token: 'never-accepted-token-000000000000000',
          expiresAt: '2099-01-01T00:00:00Z',
        }),
      ),
    )
    const error = await editFinding('01JDED1T000000000000000001', { severity: 'NIT' }).catch(
      (e: unknown) => e,
    )
    expect(error).toBeInstanceOf(EditError)
    expect((error as EditError).status).toBe(403)
    expect((error as EditError).message).toContain('X-Skeptic-Session')
    expect(mock().state.requests).toHaveLength(2)
  })
})
