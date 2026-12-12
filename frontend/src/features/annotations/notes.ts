import { useMutation, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { createContext, useContext } from 'react'
import { apiClient } from '../../api/client'
import { useFeatures } from '../flags/useFeatures'
import { annotationKeys, type HeldPage } from './api'
import type { Annotation, AnnotationPage, Side } from './types'

/**
 * User-written graph notes (`docs/design/code-refs-and-annotations.md` §4, Q6): a condition, guard, effect or plain
 * note on a method or on one call it makes, written by the user (source USER) in the diff, the code screen or the
 * Flow view.
 *
 * The endpoint is not in the contract yet: a later package adds it, and the mock (`mocks/annotations.ts`) answers it
 * as this module sends it. It mirrors the agent's `submit_graph_note`, except that the user names the commit and side
 * the note was written at, since no job scope pins them:
 *
 *     POST /api/prs/{n}/graph-notes
 *     { commit, side, target: { symbol } | { caller, callee, line? }, note, text }
 *     201 → the new `Annotation` (kind `graph-note`, source `USER`)
 *     400 → a problem with `errors`, each a fix-it sentence (the symbol is not in the index, the call is not, ...)
 */
/**
 * The feature flag "Add a note" is behind, until the app serves the endpoint: off unless `/api/meta` turns it on, so
 * the installed app never offers a form whose save would answer 404.
 */
export const USER_NOTES_FLAG = 'user-graph-notes'

/** Whether "Add a note" is offered: the flag on in `/api/meta`. Off while the features load or fail to. */
export function useUserNotes(): boolean {
  return useFeatures().data?.[USER_NOTES_FLAG] === true
}

export const NOTE_KINDS = ['CONDITION', 'GUARD', 'EFFECT', 'NOTE'] as const
export type NoteKind = (typeof NOTE_KINDS)[number]

export const NOTE_KIND_WORDS: Record<NoteKind, string> = {
  CONDITION: 'Condition',
  GUARD: 'Guard',
  EFFECT: 'Effect',
  NOTE: 'Note',
}

/** What a note may say: one line of 1 to 300 characters, as the MCP tool takes it. */
export const NOTE_TEXT_MAX = 300

/** A note's target: a method, or one call a method makes (at a line of the caller's file when known). */
export type NoteTarget = { symbol: string } | { caller: string; callee: string; line?: number }

export interface NewGraphNote {
  /** The commit the target is in: the PR head for HEAD, the merge-base for BASE. */
  commit: string
  side: Side
  target: NoteTarget
  note: NoteKind
  text: string
}

/** The PR a surface writes notes for: the code screen's `?pr=`, the Flow view's PR, the workspace's. */
export interface NoteScope {
  pr: number
}

/** Given by the code screen and the Flow view. Elsewhere the scope is read from the page's address. */
export const NoteScopeContext = createContext<NoteScope | undefined>(undefined)

/** The PR of the page's address: `/prs/<n>`, else a `pr` search parameter (`/code/...?pr=`, `/flow/...?pr=`). */
export function prOfLocation(location: Pick<Location, 'pathname' | 'search'>): number | undefined {
  const path = /^\/prs\/(\d{1,9})(?:\/|$)/.exec(location.pathname)
  const raw = path?.[1] ?? new URLSearchParams(location.search).get('pr') ?? ''
  if (!/^\d{1,9}$/.test(raw)) return undefined
  const pr = Number(raw)
  return pr > 0 ? pr : undefined
}

/** The scope notes are written in here, if any: the surface's own, else the address's PR. */
export function useNoteScope(): NoteScope | undefined {
  const given = useContext(NoteScopeContext)
  if (given) return given
  if (typeof window === 'undefined') return undefined
  const pr = prOfLocation(window.location)
  return pr === undefined ? undefined : { pr }
}

/** Why a note was refused, as the app says it: untrusted text, shown as text. */
export class NoteRefused extends Error {
  readonly errors: string[]

  constructor(errors: string[]) {
    super(errors[0] ?? 'The note was not saved')
    this.name = 'NoteRefused'
    this.errors = errors
  }
}

/** What is wrong with a note before it is sent, in plain words. The app checks again. */
export function noteErrors(text: string): string[] {
  const trimmed = text.trim()
  if (trimmed.length === 0) return ['Write the note.']
  const errors: string[] = []
  if ([...trimmed].length > NOTE_TEXT_MAX)
    errors.push(`The note is over ${NOTE_TEXT_MAX} characters.`)
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u001f\u007f]/.test(trimmed))
    errors.push('The note is one line, with no line breaks.')
  return errors
}

// The endpoint is not in the generated schema yet: the typed client is used with its path as a string, so the
// session header and its retry still apply
interface UntypedClient {
  POST(
    path: string,
    init: { params: { path: { n: number } }; body: NewGraphNote },
  ): Promise<{ data?: unknown; error?: unknown; response: Response }>
}

function problemErrors(error: unknown, status: number): string[] {
  const problem = (error ?? {}) as { errors?: unknown; detail?: unknown }
  const errors = Array.isArray(problem.errors)
    ? problem.errors.filter((e): e is string => typeof e === 'string').slice(0, 10)
    : []
  if (errors.length === 0 && typeof problem.detail === 'string') errors.push(problem.detail)
  if (errors.length === 0) {
    errors.push(
      status === 403
        ? 'The app refused the request: reload the page and try again.'
        : status === 404 || status === 405
          ? 'This version of the app does not take notes yet.'
          : `The app could not save the note (${status}).`,
    )
  }
  return errors
}

/** `POST /api/prs/{n}/graph-notes`: the new note as an annotation, or the app's reasons for refusing it. */
export async function postGraphNote(pr: number, note: NewGraphNote): Promise<Annotation> {
  const client = apiClient as unknown as UntypedClient
  const { data, error, response } = await client.POST('/api/prs/{n}/graph-notes', {
    params: { path: { n: pr } },
    body: note,
  })
  if (response.ok && data && typeof data === 'object' && (data as Annotation).kind === 'graph-note')
    return data as Annotation
  throw new NoteRefused(problemErrors(error, response.status))
}

/**
 * The side and commit a note on a position at `sha` is written at: HEAD at a page's head, BASE at its merge-base,
 * from any page of the PR the app already holds. With none, the position's own commit, on the head side.
 */
export function noteSide(
  client: QueryClient,
  pr: number,
  sha: string,
): { commit: string; side: Side } {
  // The workspace's pages are held with their ETag, the code screen's file pages as they are
  const pages = client
    .getQueriesData<HeldPage | AnnotationPage>({ queryKey: annotationKeys.all(pr) })
    .flatMap(([, held]) =>
      !held || typeof held !== 'object'
        ? []
        : 'page' in held
          ? [held.page]
          : 'head' in held && 'mergeBase' in held
            ? [held]
            : [],
    )
  if (pages.some((p: AnnotationPage) => p.head === sha)) return { commit: sha, side: 'HEAD' }
  if (pages.some((p: AnnotationPage) => p.mergeBase === sha && p.head !== sha))
    return { commit: sha, side: 'BASE' }
  return { commit: sha, side: 'HEAD' }
}

/** Saves a note, then has every annotation page of the PR read again, so each surface shows it. */
export function useAddGraphNote(pr: number) {
  const client = useQueryClient()
  return useMutation<Annotation, Error, NewGraphNote>({
    mutationFn: (note) => postGraphNote(pr, note),
    onSuccess: () => void client.invalidateQueries({ queryKey: annotationKeys.all(pr) }),
  })
}
