import { useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { EditError } from '../edits'
import {
  acceptProposal,
  cancelJob,
  getThread,
  postMessage,
  rejectProposal,
  type ClosedEdit,
  type Job,
  type NewThreadMessage,
  type PendingEdit,
  type Posted,
  type Thread,
} from './api'

export function threadKey(key: string) {
  return ['thread', key] as const
}

/** How often the thread is read again while a reply runs, beside the job's stream. */
export const RUNNING_POLL_MS = 1500

/**
 * The finding's thread. While a reply runs it is read again every `pollMs`, so the reply lands even when the job's
 * stream is lost: the app's answer says when the job ended (`running` gone).
 */
export function useThread(key: string, pollMs = RUNNING_POLL_MS) {
  return useQuery<Thread, EditError | Error>({
    queryKey: threadKey(key),
    queryFn: () => getThread(key),
    refetchInterval: (query) => (query.state.data?.running ? pollMs : false),
  })
}

/** What a change of a thread makes stale: the thread, and the findings whose counts and edits the page shows. */
export function threadChanged(client: QueryClient, pr: number, key: string) {
  void client.invalidateQueries({ queryKey: threadKey(key) })
  void client.invalidateQueries({ queryKey: ['findings', pr] })
  void client.invalidateQueries({ queryKey: ['pr', pr] })
}

export function usePostMessage(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<Posted, EditError | Error, NewThreadMessage>({
    mutationFn: (body) => postMessage(key, body),
    onSuccess: () => threadChanged(client, pr, key),
  })
}

export function useAcceptProposal(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<PendingEdit, EditError | Error, { id: string; confirmStale: boolean }>({
    mutationFn: ({ id, confirmStale }) => acceptProposal(id, confirmStale),
    onSuccess: () => threadChanged(client, pr, key),
    // A proposal decided elsewhere or a finding that changed: the page reads both again
    onError: () => threadChanged(client, pr, key),
  })
}

export function useRejectProposal(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<ClosedEdit, EditError | Error, { id: string; reason?: string }>({
    mutationFn: ({ id, reason }) => rejectProposal(id, reason),
    onSuccess: () => threadChanged(client, pr, key),
    onError: () => threadChanged(client, pr, key),
  })
}

export function useCancelReply(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<Job, EditError | Error, string>({
    mutationFn: (job) => cancelJob(job),
    onSettled: () => threadChanged(client, pr, key),
  })
}

/** The PR's latest synced head, from the PR the page has loaded: messages about another head say so. */
export function useCurrentHead(pr: number): string | undefined {
  const { data } = useQuery({
    queryKey: ['pr', pr],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', { params: { path: { n: pr } } })
      return data ?? null
    },
  })
  return data ? (data.head ?? data.heads[0]?.head) : undefined
}
