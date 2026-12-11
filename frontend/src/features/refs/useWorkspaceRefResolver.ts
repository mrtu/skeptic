import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useCallback, useMemo, useState } from 'react'
import { apiClient } from '../../api/client'
import type { CodeRef } from './codeRef'
import {
  codeScreenHref,
  destinationOf,
  linesInHunks,
  outsideTheDiff,
  pageResolutions,
  resolveRef,
  workspaceHref,
  type Destination,
  type Resolution,
  type ResolvedRef,
} from './resolve'
import { cachedDeclarations, lookUp, type CodeRefResolver, type OpenOptions } from './resolver'
import { diffKeys } from '../diff/api'
import type { FileDiff } from '../diff/types'

/** What the workspace does for a resolved ref. */
export interface WorkspaceRefActions {
  /** Reveals the lines in the PR's diff (FIX-35's reveal by lines), landing on `zone` when given. */
  reveal: (at: CodeRef, zone: string | undefined) => void
  /** Opens a file the PR does not change, read-only in the centre pane, at the head. */
  openFile: (at: CodeRef, replace: boolean) => void
  /** Opens the code screen: in a new tab for ⌘-click, else here with the PR page on the trail. */
  openCodeScreen: (href: string, newTab: boolean, replace: boolean) => void
}

export interface WorkspaceRefOptions {
  pr: number
  head: string | undefined
  mergeBase: string | undefined
  /** The paths the PR changes, once loaded. */
  changed: ReadonlySet<string> | undefined
  actions: WorkspaceRefActions
}

/** The last ref opened, when it needs saying: carried, stale, lost, unresolved, or opened outside the diff. */
export interface RefNoticeState {
  ref: CodeRef
  resolution: Resolution
  destination: Destination
  /** The code screen's link for it, for "Open in code screen". */
  codeScreen?: string
  nonce: number
}

export const annotationKeys = {
  page: (pr: number, head: string | undefined) => ['annotations', pr, head ?? ''] as const,
}

/**
 * The annotation page's resolutions (§3.4), by ref text: re-mapped, moved and lost refs. Until REF-1 serves it, or
 * when the app answers anything but a page, there are none, and refs resolve against the PR's commits.
 */
async function fetchPage(pr: number, head: string | undefined): Promise<Map<string, ResolvedRef>> {
  try {
    const { data } = await apiClient.GET('/api/prs/{n}/annotations', {
      params: { path: { n: pr }, query: head ? { head } : {} },
    })
    return pageResolutions(data && Array.isArray(data.items) ? data : undefined)
  } catch {
    return new Map()
  }
}

/**
 * The PR workspace's resolver (§2.4): the annotation page's resolutions first, then a symbol's declaration, then the
 * ref against the head and the merge-base. A changed file reveals its lines in the diff, an unchanged file opens in the
 * centre pane (Q2), a base-side line of an unchanged file and a lost ref open the code screen.
 */
export function useWorkspaceRefResolver({
  pr,
  head,
  mergeBase,
  changed,
  actions,
}: WorkspaceRefOptions): {
  resolver: CodeRefResolver
  notice: RefNoticeState | undefined
  dismiss: () => void
} {
  const client = useQueryClient()
  const pageQuery = useMemo(
    () => ({
      queryKey: annotationKeys.page(pr, head),
      queryFn: () => fetchPage(pr, head),
      staleTime: 30_000,
    }),
    [pr, head],
  )
  const page = useQuery({ ...pageQuery, enabled: head !== undefined })
  const [notice, setNotice] = useState<RefNoticeState>()
  const dismiss = useCallback(() => setNotice(undefined), [])

  const resolver = useMemo<CodeRefResolver>(() => {
    /** Whether the PR's diff of the file shows any of the ref's lines, or undefined when it cannot tell. */
    const shownInDiff = async (at: CodeRef): Promise<boolean | undefined> => {
      try {
        const diff = await client.fetchQuery({
          queryKey: diffKeys.diff(pr, head, at.path!),
          queryFn: async (): Promise<FileDiff> => {
            const { data, error } = await apiClient.GET('/api/prs/{n}/diff', {
              params: { path: { n: pr }, query: { ...(head ? { head } : {}), path: at.path! } },
            })
            if (error || !data) throw new Error('Could not load the diff')
            return data
          },
        })
        return linesInHunks(diff.hunks, at)
      } catch {
        return undefined
      }
    }
    const context = (map: ReadonlyMap<string, ResolvedRef> | undefined) => ({
      ...(head ? { head } : {}),
      ...(mergeBase ? { mergeBase } : {}),
      ...(map ? { page: map } : {}),
      declaration: cachedDeclarations(client),
    })
    const resolve = (ref: CodeRef) => resolveRef(ref, context(page.data))
    const screen = (r: Resolution) => (r.at ? codeScreenHref(r.at, mergeBase) : undefined)
    return {
      resolve,
      lookup: (ref) => lookUp(client, ref, resolve),
      href: (ref) => workspaceHref(pr, ref),
      codeScreenHref: screen,
      eager: false,
      sideOf: (commit) => (commit === mergeBase && commit !== head ? 'BASE' : 'HEAD'),
      open: async (ref: CodeRef, options: OpenOptions = {}) => {
        // The page decides moved and lost refs: wait for it once, it is cached after
        const map = head !== undefined ? await client.fetchQuery(pageQuery) : undefined
        const now = (r: CodeRef) => resolveRef(r, context(map))
        const resolution = await lookUp(client, ref, now)
        const replace = options.replace === true
        const href = screen(resolution)
        if (options.codeScreen) {
          if (href) actions.openCodeScreen(href, true, false)
          return resolution
        }
        let destination = destinationOf(resolution, changed)
        // Lines of a changed file that no hunk shows open as an unchanged file's would (FIX-36)
        if (destination.kind === 'diff' && destination.at.lines) {
          const shown = await shownInDiff(destination.at)
          if (shown === false) destination = outsideTheDiff(destination.at)
        }
        switch (destination.kind) {
          case 'diff':
            actions.reveal(destination.at, options.zone)
            break
          case 'file':
            actions.openFile(destination.at, replace)
            break
          case 'code':
            if (href) actions.openCodeScreen(href, false, replace)
            break
          case 'none':
            break
        }
        const says = resolution.state !== 'current' || destination.kind !== 'diff'
        setNotice((was) =>
          says && destination.kind !== 'code'
            ? {
                ref,
                resolution,
                destination,
                ...(href ? { codeScreen: href } : {}),
                nonce: (was?.nonce ?? 0) + 1,
              }
            : undefined,
        )
        return resolution
      },
    }
  }, [client, page.data, pageQuery, head, mergeBase, pr, changed, actions])

  return { resolver, notice, dismiss }
}
