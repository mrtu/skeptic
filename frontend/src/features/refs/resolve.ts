import type { components } from '../../api/schema'
import { codeHref } from '../code/location'
import { buildCodeRef, formatCodeRef, parseCodeRef, type CodeRef } from './codeRef'
import { linesText } from './label'

export type ResolvedRef = components['schemas']['ResolvedRef']
export type AnnotationPage = components['schemas']['AnnotationPage']

/**
 * What is known of a ref against the current head (§2.4):
 * - `current` at the head, or carried unchanged
 * - `moved` carried to other lines, `changed` carried into a changed hunk: both act on the carried ref, labelled
 * - `stale` made at another commit that nothing has carried yet: acts on its lines at the head, labelled
 * - `lost` gone at the head: opens at its own commit, labelled
 * - `unresolved` nothing to open: the index has no declaration, or no answer
 * - `symbol` a symbol whose declaration is still to be looked up
 */
export type RefState = 'current' | 'moved' | 'changed' | 'stale' | 'lost' | 'unresolved' | 'symbol'

export interface Resolution {
  state: RefState
  /** The place a click opens, with a path. Absent for `unresolved` and `symbol`. */
  at?: CodeRef
  /** Why, in words, for the tooltip and the notice. Untrusted parts are shown as text. */
  reason?: string
}

/** A symbol's declaration as the code API answered, or why there is none. */
export type Declaration =
  | { kind: 'found'; path: string; lines: { start: number; end: number } }
  | { kind: 'none'; reason: string }

/** What the resolver knows: the commits of the PR, the annotation page's resolutions, the declarations looked up. */
export interface ResolveContext {
  head?: string
  mergeBase?: string
  /** The annotation page's resolutions, by ref text. */
  page?: ReadonlyMap<string, ResolvedRef>
  /** A symbol's declaration at a commit, once looked up. */
  declaration?: (commit: string, symbol: string) => Declaration | undefined
}

const short = (sha: string) => sha.slice(0, 7)

/** The annotation page's resolutions by the text of each target's ref. */
export function pageResolutions(page: AnnotationPage | undefined): Map<string, ResolvedRef> {
  const out = new Map<string, ResolvedRef>()
  for (const item of page?.items ?? []) {
    for (const target of item.targets) out.set(target.ref.text, target.resolved)
  }
  return out
}

function fromContract(ref: components['schemas']['CodeRef'] | undefined): CodeRef | undefined {
  return ref ? parseCodeRef(ref.text) : undefined
}

function fromPage(ref: CodeRef, resolved: ResolvedRef): Resolution {
  const at = fromContract(resolved.at)
  const from = ref.lines ? `:${linesText(ref.lines)} ` : ''
  switch (resolved.state) {
    case 'CURRENT':
    case 'UNCHANGED':
      return at?.path ? { state: 'current', at } : unresolved(resolved.reason)
    case 'MOVED':
      return at?.path
        ? {
            state: 'moved',
            at,
            reason: resolved.reason ?? `Moved from ${from}at ${short(ref.commit)}`,
          }
        : unresolved(resolved.reason)
    case 'CODE_CHANGED':
      return at?.path
        ? {
            state: 'changed',
            at,
            reason: resolved.reason ?? `The code changed since ${short(ref.commit)}`,
          }
        : unresolved(resolved.reason)
    case 'LOST':
      return {
        state: 'lost',
        ...(ref.path ? { at: ref } : {}),
        reason: resolved.reason ?? 'The lines are gone at the current head',
      }
    case 'UNRESOLVED':
    default:
      return unresolved(resolved.reason)
  }
}

function unresolved(reason?: string): Resolution {
  return { state: 'unresolved', reason: reason ?? 'The index has no declaration of this symbol' }
}

/** The commit a side reads at the current head: the head, or the merge-base for the base side. */
function currentCommit(ref: CodeRef, ctx: ResolveContext): string | undefined {
  return ref.side === 'HEAD' ? ctx.head : ctx.mergeBase
}

/**
 * What is known of a ref now (§2.4), in the note's order: the annotation page's resolution (re-mapped, moved, lost),
 * else a symbol's declaration, else the ref against the PR's commits (current, or stale when made at another).
 */
export function resolveRef(ref: CodeRef, ctx: ResolveContext): Resolution {
  const resolved = ctx.page?.get(formatCodeRef(ref))
  if (resolved) return fromPage(ref, resolved)
  if (!ref.path) {
    const decl = ref.symbol !== undefined ? ctx.declaration?.(ref.commit, ref.symbol) : undefined
    if (!decl) return { state: 'symbol' }
    if (decl.kind === 'none') return unresolved(decl.reason)
    const at = buildCodeRef({ ...ref, path: decl.path, lines: decl.lines })
    if (!at) return unresolved('The index answered a place that is not in the repository')
    return resolveRef(at, { ...ctx, page: undefined })
  }
  const commit = currentCommit(ref, ctx)
  if (commit === undefined || commit === ref.commit) return { state: 'current', at: ref }
  const at = buildCodeRef({ ...ref, commit })!
  return {
    state: 'stale',
    at,
    reason: `Made at ${short(ref.commit)}: the lines may have moved since`,
  }
}

/** Where a resolved ref opens in a PR workspace. */
export type Destination =
  | { kind: 'diff'; at: CodeRef }
  | { kind: 'file'; at: CodeRef }
  | { kind: 'code'; at: CodeRef }
  | { kind: 'none' }

/**
 * Where a click lands (§2.4, Q2): a changed file reveals its lines in the PR's diff, an unchanged file at the head
 * opens in the centre pane, a base-side line of an unchanged file opens the code screen at the merge-base, and a lost
 * ref opens the code screen at its own commit.
 */
export function destinationOf(
  resolution: Resolution,
  changed: ReadonlySet<string> | undefined,
): Destination {
  const at = resolution.at
  if (!at?.path) return { kind: 'none' }
  if (resolution.state === 'lost') return { kind: 'code', at }
  if (changed?.has(at.path)) return { kind: 'diff', at }
  return at.side === 'HEAD' ? { kind: 'file', at } : { kind: 'code', at }
}

/** Whether any of a ref's lines, on its side, is a line the hunks of the PR's diff show. */
export function linesInHunks(
  hunks: readonly { lines: readonly { headLine?: number; baseLine?: number }[] }[],
  at: CodeRef,
): boolean {
  if (!at.lines) return true
  const { start, end } = at.lines
  return hunks.some((h) =>
    h.lines.some((l) => {
      const n = at.side === 'HEAD' ? l.headLine : l.baseLine
      return n !== undefined && n >= start && n <= end
    }),
  )
}

/**
 * Where lines of a changed file that the diff does not show open (FIX-36): the code screen at their commit, since the
 * centre pane shows a changed file as its diff.
 */
export function outsideTheDiff(at: CodeRef): Destination {
  return { kind: 'code', at }
}

/** The code screen's link for a place, comparing with the merge-base when it is at the head. */
export function codeScreenHref(at: CodeRef, mergeBase?: string): string | undefined {
  if (!at.path) return undefined
  const base = at.side === 'HEAD' && mergeBase && mergeBase !== at.commit ? mergeBase : undefined
  return codeHref(
    { sha: at.commit, path: at.path, ...(at.lines ? { line: at.lines.start } : {}) },
    base,
  )
}

/**
 * The workspace's link to a ref: `/prs/<n>?ref=<text>`, which reopens the same place (§2.5). A query value is
 * percent-decoded once when read, so the text form's own `%` escapes are written as `%25`: every other character of
 * it (`: / $ ( ) , [ ]` and the unreserved) reads back as itself.
 */
export function workspaceHref(pr: number, ref: CodeRef): string {
  return `/prs/${pr}?ref=${formatCodeRef(ref).replaceAll('%', '%25')}`
}
