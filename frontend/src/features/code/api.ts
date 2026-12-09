import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type {
  CallSites,
  CodePosition,
  Definition,
  EntryPaths,
  HoverResult,
  Overrides,
  References,
  SourceFile,
} from './types'

/**
 * A failed `/api/code` read. `status` 404 means the commit is not one a synced PR pinned, or the index does not
 * know the symbol. The problem's own text is untrusted and is not kept.
 */
export class CodeError extends Error {
  readonly status: number

  constructor(message: string, status: number) {
    super(message)
    this.name = 'CodeError'
    this.status = status
  }
}

interface Answer<T> {
  data?: T
  error?: unknown
  response: Response
}

function unwrap<T>(answer: Answer<T>, message: string): T {
  if (answer.error !== undefined || answer.data === undefined) {
    throw new CodeError(message, answer.response.status)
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

/** A 404 is an answer, not a hiccup: it is not retried. */
const retry = (count: number, error: Error) =>
  !(error instanceof CodeError && error.status < 500) && count < 2

export function useSourceFile(sha: string, path: string) {
  return useQuery({
    queryKey: codeKeys.file(sha, path),
    queryFn: () => fetchFile(sha, path),
    retry,
    staleTime: Infinity,
  })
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
