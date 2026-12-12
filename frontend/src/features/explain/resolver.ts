import { useEffect, useMemo, useRef } from 'react'
import { buildCodeRef, type CodeRef } from '../refs/codeRef'
import type { CodeRefResolver } from '../refs/resolver'
import type { Located } from './model'

/** A symbol's place at the plan's head, as a code reference with its lines: what the diff can show. */
export function locatedRef(
  head: string | undefined,
  symbol: string | undefined,
  at: Located | undefined,
  mergeBase?: string,
): CodeRef | undefined {
  if (!head || (!symbol && !at)) return undefined
  const commit = at?.side === 'BASE' ? mergeBase : head
  if (!commit) return symbol ? buildCodeRef({ commit: head, side: 'HEAD', symbol }) : undefined
  return buildCodeRef({
    commit,
    side: at?.side ?? 'HEAD',
    ...(at ? { path: at.path } : {}),
    ...(at?.lines ? { lines: at.lines } : {}),
    ...(symbol ? { symbol } : {}),
  })
}

/**
 * The workspace's resolver as Explain hands it to its references (§7, three-way sync): every reference still opens
 * through the one resolver (REF-2), and Explain hears about it. A symbol-only reference to a symbol whose place the
 * plan knows (the call tree's nodes, a cited symbol) resolves to that place, so it opens on the symbol's lines in the
 * diff without a lookup. Opening one selects its node in the tree and on the map.
 */
export function useExplainResolver(
  outer: CodeRefResolver,
  locate: (symbol: string) => CodeRef | undefined,
  onOpen: (ref: CodeRef) => void,
  inDiff: (ref: CodeRef) => Promise<CodeRef> = async (ref) => ref,
): CodeRefResolver {
  const opened = useRef(onOpen)
  useEffect(() => {
    opened.current = onOpen
  })
  return useMemo<CodeRefResolver>(() => {
    const placed = (ref: CodeRef) =>
      !ref.path && ref.symbol && !ref.callee ? (locate(ref.symbol) ?? ref) : ref
    return {
      ...outer,
      resolve: (ref) => outer.resolve(placed(ref)),
      lookup: (ref) => outer.lookup(placed(ref)),
      href: (ref, resolution) => outer.href(placed(ref), resolution),
      open: async (ref, options) => {
        opened.current(ref)
        const at = placed(ref)
        // A place Explain found for a symbol stays in the workspace: on its hunks, or on its file in the diff
        return outer.open(at === ref ? ref : await inDiff(at), options)
      },
    }
  }, [outer, locate, inDiff])
}
