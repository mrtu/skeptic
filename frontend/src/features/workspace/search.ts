import { normaliseFilterText } from '../annotations/filter'
import { formatCodeRef, parseCodeRef } from '../refs/codeRef'

/**
 * The PR workspace's state in the URL search (UX §1.1, P9): the file shown, a line in it, the finding selected, the
 * right pane's tab, and a code reference opened. Back and forward walk it, and a link to it opens the same place.
 */

/**
 * The right pane's tabs. `activity` is the PR's time line (THR-7), opened with `6` whatever tabs come before it.
 * `explain` is Explain mode (UI-9, explain-mode.md §3), opened with `x`.
 */
export const RIGHT_TABS = [
  'findings',
  'review',
  'since',
  'agent',
  'flow',
  'explain',
  'symbol',
  'activity',
] as const
export type RightTab = (typeof RIGHT_TABS)[number]

export interface WorkspaceSearch {
  /** A repository path: a changed file is shown in the diff, any other file read-only in the centre pane. */
  file?: string
  line?: number
  /** A finding's key. */
  finding?: string
  tab?: RightTab
  /**
   * A code reference's canonical text form (`docs/design/code-refs-and-annotations.md` §2.5): every rendered
   * reference links here, so a copied link reopens the same place. Kept only when it parses.
   */
  ref?: string
  /**
   * The annotation filter's URL form (REF-3, §3.2): kinds and where they show, hidden sources. Absent for the defaults,
   * kept only in its canonical form.
   */
  ann?: string
  /** Explain's story (`Story.id`, UI-9): a link reopens the same story. */
  story?: string
  /** The node of the story's call tree (`StoryNode.index`) Explain is on. Only with a story. */
  node?: number
}

const MAX_PATH = 4096
/** Above this, a number is no node of a story's tree. */
const MAX_NODE = 10_000
const KEY = /^[0-9A-Za-z_-]{1,64}$/

/** A repository-relative path, or undefined for anything that could leave the repository. */
export function safeRepoPath(value: unknown): string | undefined {
  if (typeof value !== 'string' || value === '' || value.length > MAX_PATH) return undefined
  if (value.startsWith('/') || value.includes('\0')) return undefined
  if (value.split('/').some((part) => part === '..' || part === '')) return undefined
  return value
}

/** TanStack Router's `validateSearch`: anything malformed is dropped, never an error page. */
export function validateWorkspaceSearch(search: Record<string, unknown>): WorkspaceSearch {
  const out: WorkspaceSearch = {}
  const file = safeRepoPath(search.file)
  if (file) out.file = file
  const line = typeof search.line === 'string' ? Number(search.line) : search.line
  if (file && typeof line === 'number' && Number.isSafeInteger(line) && line >= 1) out.line = line
  if (typeof search.finding === 'string' && KEY.test(search.finding)) out.finding = search.finding
  if (typeof search.tab === 'string' && (RIGHT_TABS as readonly string[]).includes(search.tab)) {
    out.tab = search.tab as RightTab
  }
  if (typeof search.ref === 'string') {
    const ref = parseCodeRef(search.ref)
    if (ref) out.ref = formatCodeRef(ref)
  }
  const ann = normaliseFilterText(search.ann)
  if (ann) out.ann = ann
  if (typeof search.story === 'string' && KEY.test(search.story)) {
    out.story = search.story
    const node = nodeIndex(search.node)
    if (node !== undefined) out.node = node
  }
  return out
}

/** A tree node's index from the URL: a whole number, written as digits only when it came as text. */
function nodeIndex(value: unknown): number | undefined {
  if (typeof value === 'string' && !/^\d{1,5}$/.test(value)) return undefined
  const node = typeof value === 'string' ? Number(value) : value
  if (typeof node !== 'number' || !Number.isSafeInteger(node)) return undefined
  return node >= 0 && node < MAX_NODE ? node : undefined
}
