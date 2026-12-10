import type { CallSite, Confidence, EntryPoint, IndexState } from './types'

const simple = (qualified: string) => qualified.slice(qualified.lastIndexOf('.') + 1).trim()

/**
 * A short label for a symbol id (`fqn#method(paramErasures)`, DESIGN §9.3): the simple type name, then the
 * member with simple parameter types. `io.x.ExperimentService#findById(long,io.x.Org)` becomes
 * `ExperimentService.findById(long, Org)`. Ids are untrusted text and are shown as text only.
 */
export function shortSymbol(id: string): string {
  const hash = id.indexOf('#')
  if (hash < 0) return simple(id)
  const owner = simple(id.slice(0, hash))
  const member = id.slice(hash + 1)
  const open = member.indexOf('(')
  const close = member.indexOf(')', open)
  if (open < 0 || close < 0) return `${owner}.${member}`
  const params = member
    .slice(open + 1, close)
    .split(',')
    .map(simple)
    .filter((p) => p !== '')
    .join(', ')
  return `${owner}.${member.slice(0, open)}(${params})${member.slice(close + 1)}`
}

const CONFIDENCE: Record<Confidence, string> = {
  RESOLVED: 'resolved by the compiler',
  DISPATCH: 'possible call through an override',
  NAME: 'matched by name only',
}

export function confidenceLabel(confidence: Confidence): string {
  return CONFIDENCE[confidence]
}

/** The "via" mark of a dispatch edge: the method the source actually calls. */
export function viaLabel(site: Pick<CallSite, 'via' | 'confidence'>): string | undefined {
  if (!site.via) return undefined
  return `via ${shortSymbol(site.via)}`
}

const ENTRY_KIND: Record<EntryPoint['kind'], string> = {
  GRAPHQL_QUERY: 'GraphQL query',
  GRAPHQL_MUTATION: 'GraphQL mutation',
  GRAPHQL_FIELD: 'GraphQL field',
  REST: 'REST',
  SERVLET_FILTER: 'Filter',
  ERROR_HANDLER: 'Error handler',
  MIGRATION: 'Migration',
  BACKGROUND: 'Background',
  LIFECYCLE: 'Lifecycle',
  MAIN: 'Main',
  TEST: 'Test',
}

export function entryKindLabel(kind: EntryPoint['kind']): string {
  return ENTRY_KIND[kind]
}

/**
 * What an index state means for the answer, in plain words, or undefined when the index is ready and whole.
 * Anything but `READY` means an empty list says nothing about the code.
 */
export function indexProblem(
  index: IndexState,
): { level: 'none' | 'partial'; text: string } | undefined {
  const commit = index.commit.slice(0, 10)
  switch (index.state) {
    case 'NOT_INDEXED':
      return {
        level: 'none',
        text: `Commit ${commit} is not indexed, so code navigation has nothing to show here. Empty lists say nothing about the code.`,
      }
    case 'INDEXING':
      return {
        level: 'none',
        text: `Commit ${commit} is being indexed. Code navigation works once it finishes.`,
      }
    case 'FAILED':
      return {
        level: 'none',
        text: `Indexing commit ${commit} failed, so code navigation has nothing to show here.`,
      }
    case 'UNKNOWN':
      // FIX-22: the file was served while every read connection of the index stayed busy
      return {
        level: 'none',
        text: `The index was too busy to say whether commit ${commit} is indexed. Asking again shortly.`,
      }
    case 'READY': {
      const notes: string[] = []
      if (index.resolutionRate !== undefined && index.resolutionRate < PARTIAL_BELOW) {
        const rate = (index.resolutionRate * 100).toFixed(1)
        notes.push(
          `Partial index: ${rate}% of call sites resolved at commit ${commit}, so some calls are missing or matched by name only.`,
        )
      }
      const skipped = index.skippedUnits ?? 0
      if (skipped > 0) {
        // FIX-20: a ready index that skipped files may list less than there is, even when a list is not empty
        notes.push(
          `${skipped} source ${skipped === 1 ? 'file' : 'files'} at commit ${commit} could not be indexed, so lists may be incomplete.`,
        )
      }
      return notes.length > 0 ? { level: 'partial', text: notes.join(' ') } : undefined
    }
  }
}

/** Below this resolution rate the index is called partial (netspring master resolves 99.8%, S1). */
export const PARTIAL_BELOW = 0.95
