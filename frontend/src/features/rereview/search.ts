import { validateWorkspaceSearch } from '../workspace'
import type { RereviewSearch } from './RereviewPage'

/** The workspace's search, plus the "Since review" tab, which the workspace's list of tabs does not name yet. */
export function validateRereviewSearch(search: Record<string, unknown>): RereviewSearch {
  const out: RereviewSearch = validateWorkspaceSearch(search)
  if (search.tab === 'since') out.tab = 'since'
  return out
}
