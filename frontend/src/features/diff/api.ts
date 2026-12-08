import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { ChangedFile, FileDiff, Finding, Hint, ReviewThread } from './types'
import { textFromHunks, type TextPair } from './model/text'

/** A failed read with the code and reasons of the app's problem, when it sent one. Text is untrusted. */
export class ProblemError extends Error {
  readonly code: string | undefined
  readonly errors: string[]

  constructor(message: string, problem: unknown) {
    const body =
      problem !== null && typeof problem === 'object' ? (problem as Record<string, unknown>) : {}
    super(message)
    this.name = 'ProblemError'
    this.code = typeof body.code === 'string' ? body.code : undefined
    this.errors = Array.isArray(body.errors)
      ? body.errors.filter((e): e is string => typeof e === 'string')
      : []
  }
}

/** `head` is optional everywhere: the server falls back to the latest synced head. */
const headQuery = (head: string | undefined) => (head ? { head } : {})

export const diffKeys = {
  files: (pr: number, head: string | undefined) => ['prFiles', pr, head ?? 'latest'] as const,
  diff: (pr: number, head: string | undefined, path: string) =>
    ['prDiff', pr, head ?? 'latest', path] as const,
  findings: (pr: number) => ['findings', pr] as const,
  hints: (pr: number, head: string | undefined) => ['hints', pr, head ?? 'latest'] as const,
  threads: (pr: number, head: string | undefined) => ['threads', pr, head ?? 'latest'] as const,
  source: (pr: number, head: string | undefined, path: string) =>
    ['prSource', pr, head ?? 'latest', path] as const,
}

export function usePrFiles(pr: number, head: string | undefined) {
  return useQuery({
    queryKey: diffKeys.files(pr, head),
    queryFn: async (): Promise<ChangedFile[]> => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/files', {
        params: { path: { n: pr }, query: headQuery(head) },
      })
      if (error || !data) throw new ProblemError('Could not load the changed files', error)
      return data
    },
  })
}

export function useFileDiff(pr: number, head: string | undefined, path: string, enabled: boolean) {
  return useQuery({
    queryKey: diffKeys.diff(pr, head, path),
    enabled,
    queryFn: async (): Promise<FileDiff> => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/diff', {
        params: { path: { n: pr }, query: { ...headQuery(head), path } },
      })
      if (error || !data) throw new Error('Could not load the diff')
      return data
    },
  })
}

export function usePrFindings(pr: number) {
  return useQuery({
    queryKey: diffKeys.findings(pr),
    queryFn: async (): Promise<Finding[]> => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/findings', {
        params: { path: { n: pr } },
      })
      if (error || !data) throw new Error('Could not load the findings')
      return data
    },
  })
}

export function usePrHints(pr: number, head: string | undefined) {
  return useQuery({
    queryKey: diffKeys.hints(pr, head),
    queryFn: async (): Promise<Hint[]> => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/hints', {
        params: { path: { n: pr }, query: headQuery(head) },
      })
      if (error || !data) throw new Error('Could not load the hints')
      return data
    },
  })
}

export function usePrThreads(pr: number, head: string | undefined) {
  return useQuery({
    queryKey: diffKeys.threads(pr, head),
    queryFn: async (): Promise<ReviewThread[]> => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/threads', {
        params: { path: { n: pr }, query: headQuery(head) },
      })
      if (error || !data) throw new Error('Could not load the review threads')
      return data
    },
  })
}

/**
 * Marks a file viewed or not viewed at a head. The server keeps the mark until the file's blob
 * changes, so the files list is the source of truth: it is updated at once and refetched after.
 */
export function useSetViewed(pr: number, head: string | undefined) {
  const queryClient = useQueryClient()
  const key = diffKeys.files(pr, head)
  return useMutation({
    mutationFn: async ({ path, viewed }: { path: string; viewed: boolean }) => {
      const { error, response } = await apiClient.PUT('/api/prs/{n}/viewed', {
        params: { path: { n: pr }, query: { ...headQuery(head), path } },
        body: { viewed },
        // The response has no body
        parseAs: 'text',
      })
      if (error !== undefined || !response.ok) throw new Error('Could not save the viewed state')
    },
    onMutate: async ({ path, viewed }) => {
      await queryClient.cancelQueries({ queryKey: key })
      const previous = queryClient.getQueryData<ChangedFile[]>(key)
      queryClient.setQueryData<ChangedFile[]>(key, (files) =>
        files?.map((file) => (file.path === path ? { ...file, viewed } : file)),
      )
      return { previous }
    },
    onError: (_error, _vars, context) => {
      if (context?.previous) queryClient.setQueryData(key, context.previous)
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: key }),
  })
}

export interface SourceTexts extends TextPair {
  /** `files` when both sides came from `/api/code`, `hunks` when rebuilt from the diff alone. */
  from: 'files' | 'hunks'
}

async function fileAt(sha: string, path: string): Promise<string | undefined> {
  const { data, error } = await apiClient.GET('/api/code/{sha}/file', {
    params: { path: { sha }, query: { path } },
  })
  if (error || !data || data.binary || data.content === undefined) return undefined
  return data.content
}

/**
 * Both sides of a file for the editor: the full files at the merge-base and the head when the server
 * has them, otherwise the sides rebuilt from the hunks.
 */
export function useSourceTexts(
  pr: number,
  head: string | undefined,
  diff: FileDiff,
  mergeBase: string | undefined,
) {
  return useQuery({
    queryKey: diffKeys.source(pr, head, diff.path),
    queryFn: async (): Promise<SourceTexts> => {
      const baseSha = diff.mergeBase ?? mergeBase
      const headSha = diff.head ?? head
      try {
        const [original, modified] = await Promise.all([
          diff.change === 'ADDED' || !baseSha
            ? Promise.resolve(diff.change === 'ADDED' ? '' : undefined)
            : fileAt(baseSha, diff.basePath ?? diff.path),
          diff.change === 'DELETED' || !headSha
            ? Promise.resolve(diff.change === 'DELETED' ? '' : undefined)
            : fileAt(headSha, diff.path),
        ])
        if (original !== undefined && modified !== undefined) {
          return { original, modified, from: 'files' }
        }
      } catch {
        // Fall through to the hunks: the editor still works on the changed lines.
      }
      return { ...textFromHunks(diff.hunks), from: 'hunks' }
    },
  })
}
