import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { annotationKeys } from '../annotations/api'
import { isRunning, type Explanation, type FileDiff } from './model'

type Problem = components['schemas']['Problem']

/** The PR's explanation, or `none` when it has never been asked for (404 `EXPLANATION_NOT_FOUND`). */
export type ExplanationAnswer = { kind: 'found'; explanation: Explanation } | { kind: 'none' }

export const explainKeys = {
  explanation: (pr: number) => ['explain', pr] as const,
}

/** How often an explanation the agent is writing is asked again. */
export const EXPLAIN_POLL_MS = 3000

/** Why a request to explain was refused, in the server's words (a Problem's detail is Skeptic's, never the model's). */
export class ExplainError extends Error {
  readonly code: string | undefined

  constructor(message: string, code?: string) {
    super(message)
    this.name = 'ExplainError'
    this.code = code
  }
}

/**
 * `GET /api/prs/{n}/explain` (AI-9): the latest explanation, whatever its head and however it ended. Asked again
 * while it is requested or running, never started by asking.
 */
export function useExplanation(pr: number, enabled = true) {
  return useQuery({
    queryKey: explainKeys.explanation(pr),
    enabled,
    retry: false,
    queryFn: async (): Promise<ExplanationAnswer> => {
      const { data, response } = await apiClient.GET('/api/prs/{n}/explain', {
        params: { path: { n: pr } },
      })
      if (response.status === 404) return { kind: 'none' }
      if (!data) throw new Error('Could not load the explanation')
      return { kind: 'found', explanation: data }
    },
    refetchInterval: (query) => {
      const answer = query.state.data
      return answer?.kind === 'found' && isRunning(answer.explanation) ? EXPLAIN_POLL_MS : false
    },
  })
}

/**
 * `POST /api/prs/{n}/explain`: the only way an explanation starts, on the user's click once they have confirmed what
 * it may spend. The answer is the requested explanation, shown at once and asked again until it ends.
 */
export function useRequestExplanation(pr: number) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: async (): Promise<Explanation> => {
      const { data, error } = await apiClient.POST('/api/prs/{n}/explain', {
        params: { path: { n: pr } },
      })
      if (data) return data
      const problem = error as Problem | undefined
      throw new ExplainError(
        problem?.detail ?? problem?.title ?? 'Could not ask for an explanation',
        problem?.code,
      )
    },
    onSuccess: (explanation) => {
      const answer: ExplanationAnswer = { kind: 'found', explanation }
      client.setQueryData(explainKeys.explanation(pr), answer)
    },
    onError: (error) => {
      // One already queued or running: show that one
      if (error instanceof ExplainError && error.code === 'EXPLAIN_RUNNING') {
        void client.invalidateQueries({ queryKey: explainKeys.explanation(pr) })
      }
    },
  })
}

/** `GET /api/prs/{n}/diff` of one file, as the diff pane asks it (and caches it under the same key). */
export async function fetchFileDiff(
  pr: number,
  head: string | undefined,
  path: string,
): Promise<FileDiff> {
  const { data, error } = await apiClient.GET('/api/prs/{n}/diff', {
    params: { path: { n: pr }, query: { ...(head ? { head } : {}), path } },
  })
  if (error || !data) throw new Error('Could not load the diff')
  return data
}

/** Once an explanation ends, its stage notes are on the annotation page too: ask for the page again. */
export function refreshAnnotations(client: ReturnType<typeof useQueryClient>, pr: number) {
  void client.invalidateQueries({ queryKey: annotationKeys.all(pr) })
}
