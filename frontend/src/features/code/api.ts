import { useQuery, useQueryClient, type Query } from '@tanstack/react-query'
import { useEffect, useRef } from 'react'
import { apiClient } from '../../api/client'
import type {
  CallSites,
  CodePosition,
  Definition,
  EntryPaths,
  HoverResult,
  IndexState,
  Overrides,
  References,
  SourceFile,
} from './types'

/**
 * A failed `/api/code` read. `status` 404 means the commit is not one a synced PR pinned, or the index does not
 * know the symbol. `code` is the problem's stable code, compared and never shown. The problem's own text is
 * untrusted and is not kept.
 */
export class CodeError extends Error {
  readonly status: number
  readonly code: string | undefined

  constructor(message: string, status: number, code?: string) {
    super(message)
    this.name = 'CodeError'
    this.status = status
    this.code = code
  }

  /**
   * The index's read connections all stayed busy (FIX-20): a 503 `INDEX_BUSY`, which says nothing about the code.
   * It is never an empty answer: the user is told to try again.
   */
  get busy(): boolean {
    return this.status === 503 && this.code === 'INDEX_BUSY'
  }
}

/** How a busy index is said, in the panel and in Monaco's widgets. */
export const BUSY_TEXT =
  'The index is busy with other queries, so this is no answer: try again in a moment.'

interface Answer<T> {
  data?: T
  error?: unknown
  response: Response
}

function problemCode(error: unknown): string | undefined {
  if (error === null || typeof error !== 'object' || !('code' in error)) return undefined
  return typeof error.code === 'string' ? error.code : undefined
}

function unwrap<T>(answer: Answer<T>, message: string): T {
  if (answer.error !== undefined || answer.data === undefined) {
    throw new CodeError(message, answer.response.status, problemCode(answer.error))
  }
  return answer.data
}

const at = ({ path, line, column }: CodePosition) => ({ path, line, col: column })

export async function fetchFile(sha: string, path: string): Promise<SourceFile> {
  const answer = await apiClient.GET('/api/code/{sha}/file', {
    params: { path: { sha }, query: { path } },
  })
  return unwrap(answer, 'Could not load the file')
}

export async function fetchDefinition(position: CodePosition): Promise<Definition> {
  const answer = await apiClient.GET('/api/code/{sha}/definition', {
    params: { path: { sha: position.sha }, query: at(position) },
  })
  return unwrap(answer, 'Could not find the definition')
}

export async function fetchHover(position: CodePosition): Promise<HoverResult> {
  const answer = await apiClient.GET('/api/code/{sha}/hover', {
    params: { path: { sha: position.sha }, query: at(position) },
  })
  return unwrap(answer, 'Could not load the docs')
}

export async function fetchReferences(position: CodePosition): Promise<References> {
  const answer = await apiClient.GET('/api/code/{sha}/references', {
    params: { path: { sha: position.sha }, query: at(position) },
  })
  return unwrap(answer, 'Could not find the references')
}

export async function fetchCallers(sha: string, symbol: string, depth = 1): Promise<CallSites> {
  const answer = await apiClient.GET('/api/code/{sha}/callers', {
    params: { path: { sha }, query: { symbol, depth } },
  })
  return unwrap(answer, 'Could not find the callers')
}

export async function fetchCallees(sha: string, symbol: string): Promise<CallSites> {
  const answer = await apiClient.GET('/api/code/{sha}/callees', {
    params: { path: { sha }, query: { symbol } },
  })
  return unwrap(answer, 'Could not find the callees')
}

export async function fetchOverrides(sha: string, symbol: string): Promise<Overrides> {
  const answer = await apiClient.GET('/api/code/{sha}/overrides', {
    params: { path: { sha }, query: { symbol } },
  })
  return unwrap(answer, 'Could not find the overrides')
}

export async function fetchEntryPaths(sha: string, symbol: string): Promise<EntryPaths> {
  const answer = await apiClient.GET('/api/code/{sha}/entry-paths', {
    params: { path: { sha }, query: { symbol } },
  })
  return unwrap(answer, 'Could not trace the entry points')
}

export const codeKeys = {
  file: (sha: string, path: string) => ['code', 'file', sha, path] as const,
  definition: (p: CodePosition) => ['code', 'definition', p.sha, p.path, p.line, p.column] as const,
  references: (p: CodePosition) => ['code', 'references', p.sha, p.path, p.line, p.column] as const,
  callers: (sha: string, symbol: string) => ['code', 'callers', sha, symbol] as const,
  callees: (sha: string, symbol: string) => ['code', 'callees', sha, symbol] as const,
  overrides: (sha: string, symbol: string) => ['code', 'overrides', sha, symbol] as const,
  entryPaths: (sha: string, symbol: string) => ['code', 'entryPaths', sha, symbol] as const,
}

/**
 * A 404 is an answer, not a hiccup: it is not retried. Nor is a busy index, which already waited for a connection:
 * the user asks again.
 */
const retry = (count: number, error: Error) =>
  !(error instanceof CodeError && (error.status < 500 || error.busy)) && count < 2

/** How often a file whose commit is being indexed is asked for again, so the screen sees the index finish. */
export const INDEX_POLL_MS = 5000

/** States the file is asked for again in: the index is running, or was too busy to say (FIX-22). */
const UNSETTLED: ReadonlySet<IndexState['state']> = new Set(['INDEXING', 'UNKNOWN'])

/** A query of `/api/code` about a commit, but the files: what the panel, hovers and the hierarchy asked. */
const answersAbout = (sha: string) => (query: Query) =>
  query.queryKey[0] === 'code' && query.queryKey[1] !== 'file' && query.queryKey.includes(sha)

/**
 * A file at a commit with its commit's index state (UI4-1). The content never changes but the state does, so the
 * answer is not kept for good: it is asked for again when the screen opens, and every `pollMs` while indexing,
 * while the state is unknown, and while `follow` says an index was asked for. When the state changes, every
 * answer about the commit is asked for again (wave M3b review, N21-2): the panel said "being indexed" after the
 * notice over the editor had cleared.
 */
export function useSourceFile(sha: string, path: string, pollMs = INDEX_POLL_MS, follow = false) {
  const client = useQueryClient()
  const file = useQuery({
    queryKey: codeKeys.file(sha, path),
    queryFn: () => fetchFile(sha, path),
    retry,
    refetchInterval: (query) => {
      const state = query.state.data?.index?.state
      if (state === undefined) return false
      return UNSETTLED.has(state) || (follow && state !== 'READY') ? pollMs : false
    },
  })
  const state = file.data?.index?.state
  // The last state the app knew, for this commit. UNKNOWN says nothing about it
  const known = useRef<{ sha: string; state: IndexState['state'] }>(undefined)
  useEffect(() => {
    if (state === undefined || state === 'UNKNOWN') return
    const was = known.current
    known.current = { sha, state }
    if (was && was.sha === sha && was.state !== state) {
      void client.invalidateQueries({ predicate: answersAbout(sha) })
    }
  }, [client, sha, state])
  return file
}

const LIVE_JOB = new Set(['QUEUED', 'RUNNING'])

/**
 * Follows the INDEX job "Index again" queued (wave UXa review, F23-2): asked for every `pollMs` until it ends.
 * True while it is queued or running, or not read yet. Once it ends the commit's file is asked for once more, and
 * nothing is asked for after that, whether the index is READY or failed again.
 */
export function useIndexJobRunning(
  job: string | undefined,
  sha: string,
  pollMs = INDEX_POLL_MS,
): boolean {
  const client = useQueryClient()
  const status = useQuery({
    // Its own key: the jobs screens keep the job's whole detail under ['jobs', id]
    queryKey: ['code', 'index-job', job ?? 'none'],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}', {
        params: { path: { id: job! } },
      })
      // A job the app no longer knows is over for this screen
      if (error || !data) return 'GONE'
      return data.status
    },
    enabled: job !== undefined,
    refetchInterval: (query) =>
      query.state.data === undefined || LIVE_JOB.has(query.state.data) ? pollMs : false,
  }).data
  const running = job !== undefined && (status === undefined || LIVE_JOB.has(status))
  const ended = job !== undefined && status !== undefined && !LIVE_JOB.has(status)
  useEffect(() => {
    if (ended) {
      void client.invalidateQueries({
        predicate: (query) => query.queryKey[0] === 'code' && query.queryKey[2] === sha,
      })
    }
  }, [client, ended, sha])
  return running
}

export function useDefinition(position: CodePosition | undefined) {
  return useQuery({
    queryKey: position ? codeKeys.definition(position) : ['code', 'definition', 'none'],
    queryFn: () => fetchDefinition(position!),
    enabled: position !== undefined,
    retry,
  })
}

export function useReferences(position: CodePosition | undefined, enabled = true) {
  return useQuery({
    queryKey: position ? codeKeys.references(position) : ['code', 'references', 'none'],
    queryFn: () => fetchReferences(position!),
    enabled: enabled && position !== undefined,
    retry,
  })
}

export function useCallers(sha: string, symbol: string | undefined, enabled = true) {
  return useQuery({
    queryKey: codeKeys.callers(sha, symbol ?? ''),
    queryFn: () => fetchCallers(sha, symbol!),
    enabled: enabled && symbol !== undefined,
    retry,
  })
}

export function useCallees(sha: string, symbol: string | undefined, enabled = true) {
  return useQuery({
    queryKey: codeKeys.callees(sha, symbol ?? ''),
    queryFn: () => fetchCallees(sha, symbol!),
    enabled: enabled && symbol !== undefined,
    retry,
  })
}

export function useOverrides(sha: string, symbol: string | undefined) {
  return useQuery({
    queryKey: codeKeys.overrides(sha, symbol ?? ''),
    queryFn: () => fetchOverrides(sha, symbol!),
    enabled: symbol !== undefined,
    retry,
  })
}

export function useEntryPaths(sha: string, symbol: string | undefined) {
  return useQuery({
    queryKey: codeKeys.entryPaths(sha, symbol ?? ''),
    queryFn: () => fetchEntryPaths(sha, symbol!),
    enabled: symbol !== undefined,
    retry,
  })
}
