import type { HttpHandler } from 'msw'

/**
 * Mocks for the lazy repository tree, `GET /api/code/{sha}/tree` (`TreeListing` in contracts/openapi.yaml). Empty
 * until UX-8 fills them.
 */
export const treeHandlers: HttpHandler[] = []
