import type { HttpHandler } from 'msw'

/**
 * Mocks for re-reviews on the PR page, `GET /api/prs/{n}/since` (`SinceLastReview` in contracts/openapi.yaml).
 * Empty until UX-9 fills them. The review history, `GET /api/prs/{n}/reviews`, belongs with the PR mocks in
 * `prs.ts` (UX-7).
 */
export const rereviewHandlers: HttpHandler[] = []
