import type { HttpHandler } from 'msw'

/**
 * Mocks for a finding's history, the PR's activity and rollback (`/api/findings/{key}/events`, `/rollback`,
 * `/api/prs/{n}/activity`). Empty until THR-7, which serves `MOCK_FINDING_EVENTS` from `findings.ts` here.
 */
export const activityHandlers: HttpHandler[] = []
