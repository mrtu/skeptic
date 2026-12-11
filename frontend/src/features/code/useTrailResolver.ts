import { useQueryClient } from '@tanstack/react-query'
import { useMemo } from 'react'
import {
  cachedDeclarations,
  codeScreenHref,
  lookUp,
  resolveRef,
  type CodeRef,
  type CodeRefResolver,
  type Resolution,
} from '../refs'
import { fileName } from './location'
import { shortSymbol } from './symbols'
import type { TrailEntry } from './trail'

/** The trail's label for a place: its symbol, else its file. */
function labelOf(ref: CodeRef): string {
  return ref.symbol !== undefined ? shortSymbol(ref.symbol) : fileName(ref.path ?? '')
}

/**
 * The code screen's resolver (REF-2): every reference there (call sites, references, overrides, entry paths, the
 * declaration) goes to its place through the trail, so Back walks it as before. ⌘-click opens a new tab. A ref at
 * `base` is on the base side.
 */
export function useTrailResolver(go: (entry: TrailEntry) => void, base?: string): CodeRefResolver {
  const client = useQueryClient()
  return useMemo<CodeRefResolver>(() => {
    const resolve = (ref: CodeRef) => resolveRef(ref, { declaration: cachedDeclarations(client) })
    const screen = (r: Resolution) => (r.at ? codeScreenHref(r.at) : undefined)
    return {
      resolve,
      lookup: (ref) => lookUp(client, ref, resolve),
      href: (_ref, r) => screen(r),
      codeScreenHref: screen,
      eager: true,
      sideOf: (commit) => (base !== undefined && commit === base ? 'BASE' : 'HEAD'),
      open: async (ref, options) => {
        const r = await lookUp(client, ref, resolve)
        const at = r.at
        if (!at?.path) return r
        if (options?.codeScreen) {
          const href = screen(r)
          if (href) window.open(href, '_blank', 'noopener,noreferrer')
          return r
        }
        go({
          sha: at.commit,
          path: at.path,
          ...(at.lines ? { line: at.lines.start } : {}),
          label: labelOf(at),
        })
        return r
      },
    }
  }, [client, go, base])
}
