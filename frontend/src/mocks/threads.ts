import type { HttpHandler } from 'msw'

/**
 * Mocks for a finding's thread and its proposals (`/api/findings/{key}/thread`, `/thread/messages`,
 * `/api/edits/{id}/accept` and `/reject`). Empty until THR-6, which serves `MOCK_THREAD` from `findings.ts` here.
 */
export const threadsHandlers: HttpHandler[] = []
