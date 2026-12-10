import type { HttpHandler } from 'msw'

/**
 * Mocks for the GitHub review draft, `GET|PUT /api/prs/{n}/draft` and `POST /api/prs/{n}/draft/regenerate`
 * (`ReviewDraft`, `DraftComment` in contracts/openapi.yaml). Empty until UX-10 fills them.
 */
export const draftsHandlers: HttpHandler[] = []
