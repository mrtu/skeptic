import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { useRouter } from '@tanstack/react-router'
import { createContext, useCallback, useContext, useMemo } from 'react'
import { apiClient } from '../../api/client'
import { buildCodeRef, type CodeRef, type CodeRefFields, type Side } from './codeRef'
import {
  codeScreenHref,
  resolveRef,
  type Declaration,
  type ResolveContext,
  type Resolution,
} from './resolve'

export interface OpenOptions {
  /** The code screen, whatever the place (⌘-click, "Open in code screen"): in a new tab. */
  codeScreen?: boolean
  /** A zone of the diff to land on (`finding:<key>:<n>`, `hint:<id>`, `thread:<id>`). */
  zone?: string
  /** Replaces the URL rather than adding a history entry: a jump the URL itself asked for. */
  replace?: boolean
}

/**
 * The one place that decides where a code reference goes (§2.4, §2.5). Every rendered reference asks it, through
 * `<CodeRefLink>`, so they all act the same when clicked. The PR workspace provides one, the code screen another, and
 * anywhere else a fallback opens the code screen.
 */
export interface CodeRefResolver {
  /** What is known of the ref now. */
  resolve: (ref: CodeRef) => Resolution
  /** Looks up what `resolve` could not tell yet (a symbol's declaration), then resolves. */
  lookup: (ref: CodeRef) => Promise<Resolution>
  /** The link's `href`: what a middle-click or a copied link opens. Undefined when there is none yet. */
  href: (ref: CodeRef, resolution: Resolution) => string | undefined
  /** The code screen's link for a resolution, for ⌘-click and "Open in code screen". */
  codeScreenHref: (resolution: Resolution) => string | undefined
  /** Opens the ref. Resolves with what it did. */
  open: (ref: CodeRef, options?: OpenOptions) => Promise<Resolution>
  /** Symbol-only refs are looked up as soon as they show, when the link has no other `href`. */
  eager: boolean
  /** The side a commit is on here: the merge-base is the base side of the PR's diff. HEAD when not given. */
  sideOf?: (commit: string) => Side
}

export const CodeRefResolverContext = createContext<CodeRefResolver | undefined>(undefined)

// ---------------------------------------------------------------- declarations of symbol-only refs

export const refKeys = {
  declaration: (commit: string, symbol: string) => ['refs', 'declaration', commit, symbol] as const,
}

/** A symbol's declaration through `GET /api/code/{sha}/symbol` (§2.4, step 4). Never throws. */
export async function fetchDeclaration(commit: string, symbol: string): Promise<Declaration> {
  try {
    const { data, error } = await apiClient.GET('/api/code/{sha}/symbol', {
      params: { path: { sha: commit }, query: { symbol } },
    })
    if (error || !data) return { kind: 'none', reason: 'The index did not answer for this commit' }
    if (data.symbol) return { kind: 'found', path: data.symbol.path, lines: data.symbol.lines }
    return {
      kind: 'none',
      reason:
        data.index.state === 'READY'
          ? 'The index has no declaration of this symbol'
          : 'The index is not ready for this commit',
    }
  } catch {
    return { kind: 'none', reason: 'The index did not answer for this commit' }
  }
}

function declarationQuery(commit: string, symbol: string) {
  return {
    queryKey: refKeys.declaration(commit, symbol),
    queryFn: () => fetchDeclaration(commit, symbol),
    staleTime: 5 * 60_000,
  }
}

/** The declarations already looked up, for `ResolveContext.declaration`. */
export function cachedDeclarations(client: QueryClient): ResolveContext['declaration'] {
  return (commit, symbol) => client.getQueryData<Declaration>(refKeys.declaration(commit, symbol))
}

/** Looks the declaration up when it is not known yet, so `resolve` knows it next time. */
export async function lookUp(
  client: QueryClient,
  ref: CodeRef,
  resolve: (ref: CodeRef) => Resolution,
): Promise<Resolution> {
  const now = resolve(ref)
  if (now.state !== 'symbol' || ref.symbol === undefined) return now
  await client.fetchQuery(declarationQuery(ref.commit, ref.symbol))
  return resolve(ref)
}

/** Watches a symbol-only ref's declaration once `enabled`, so the link shows what the lookup found. */
export function useDeclaration(ref: CodeRef | undefined, enabled: boolean) {
  const symbolOnly = ref !== undefined && !ref.path && ref.symbol !== undefined
  return useQuery({
    ...declarationQuery(ref?.commit ?? '', ref?.symbol ?? ''),
    enabled: enabled && symbolOnly,
  })
}

// ---------------------------------------------------------------- outside a workspace

/**
 * Outside a workspace (the code screen's own resolver aside, the Flow route): every ref opens the code screen at its
 * place, and a symbol-only ref once its declaration is found.
 */
export function useFallbackResolver(): CodeRefResolver {
  const client = useQueryClient()
  const router = useRouter({ warn: false })
  const go = useCallback(
    (href: string, newTab: boolean) => {
      if (newTab) window.open(href, '_blank', 'noopener,noreferrer')
      else if (router) void router.navigate({ href })
      else window.location.assign(href)
    },
    [router],
  )
  return useMemo<CodeRefResolver>(() => {
    const resolve = (ref: CodeRef) => resolveRef(ref, { declaration: cachedDeclarations(client) })
    const screen = (r: Resolution) => (r.at ? codeScreenHref(r.at) : undefined)
    return {
      resolve,
      lookup: (ref) => lookUp(client, ref, resolve),
      href: (_ref, r) => screen(r),
      codeScreenHref: screen,
      eager: true,
      open: async (ref, options) => {
        const r = await lookUp(client, ref, resolve)
        const href = screen(r)
        if (href) go(href, options?.codeScreen === true)
        return r
      },
    }
  }, [client, go])
}

/**
 * Builds the ref of a place an index answer names at a commit (a call site, a reference, a declaration), on the side
 * that commit is on here. Undefined when the fields make no ref.
 */
export function useRefAt(): (
  commit: string,
  fields: Omit<CodeRefFields, 'commit' | 'side'>,
) => CodeRef | undefined {
  const resolver = useCodeRefResolver()
  return (commit, fields) =>
    buildCodeRef({ ...fields, commit, side: resolver.sideOf?.(commit) ?? 'HEAD' })
}

/** The resolver of the place the reference is rendered in: the workspace's, the code screen's, or the fallback. */
export function useCodeRefResolver(): CodeRefResolver {
  const provided = useContext(CodeRefResolverContext)
  const fallback = useFallbackResolver()
  return provided ?? fallback
}
