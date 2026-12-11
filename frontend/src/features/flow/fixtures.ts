import type { CallSite, CallSites, EntryPaths, EntryPoint, IndexState } from './types'

/** Small hand-made answers for the model and layout tests. Not shipped: only tests import this file. */

export const SHA = 'a'.repeat(40)

export const READY: IndexState = {
  commit: SHA,
  state: 'READY',
  files: 10,
  resolutionRate: 1,
  unresolvedTypes: {},
  skippedUnits: 0,
}

export const entryPoint = (
  symbol: string,
  kind: EntryPoint['kind'] = 'GRAPHQL_QUERY',
  extra: Partial<EntryPoint> = {},
): EntryPoint => ({ symbol, kind, displayName: `${kind} ${symbol}`, crossCutting: false, ...extra })

export const site = (caller: string, callee: string, extra: Partial<CallSite> = {}): CallSite => ({
  caller,
  callee,
  path: `mod/src/${caller}.java`,
  line: 10,
  kind: 'CALL',
  confidence: 'RESOLVED',
  depth: 1,
  ...extra,
})

/** An entry-paths answer with one path per chain, each chain entry point first. */
export function pathsAnswer(
  symbol: string,
  chains: string[][],
  extra: Partial<EntryPaths> = {},
): EntryPaths {
  return {
    index: READY,
    symbol,
    paths: chains.map((chain) => ({
      entryPoint: entryPoint(chain[0]),
      steps: chain.slice(1).map((callee, i) => site(chain[i], callee, { depth: i + 1 })),
    })),
    truncated: false,
    entryPointKinds: ['GRAPHQL_QUERY', 'MAIN'],
    testsFrom: 'ENTRY_POINTS',
    ...extra,
  }
}

export function sitesAnswer(
  symbol: string,
  sites: CallSite[],
  extra: Partial<CallSites> = {},
): CallSites {
  return { index: READY, symbol, sites, truncated: false, declared: true, ...extra }
}
