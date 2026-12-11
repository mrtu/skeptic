import {
  useMutation,
  useQueries,
  useQuery,
  useQueryClient,
  type QueryClient,
} from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { apiClient } from '../../api/client'
import type { EditError } from '../edits'
import { addFinding } from '../edits/api'
import { readdedAs } from '../edits/readd'
import {
  acceptProposal,
  cancelJob,
  getThread,
  postMessage,
  rejectProposal,
  type ClosedEdit,
  type Finding,
  type Job,
  type NewThreadMessage,
  type PendingEdit,
  type Posted,
  type Thread,
} from './api'
import { activityKey, eventsKey } from '../history/keys'
import { draftOf, keepDraft } from './drafts'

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

/**
 * What a change of a thread makes stale: the thread, the findings whose counts and edits the page shows, and the
 * finding's history and the PR's activity, which record the message, the proposal and its decision (T7-4).
 */
export function threadChanged(client: QueryClient, pr: number, key: string) {
  void client.invalidateQueries({ queryKey: threadKey(key) })
  void client.invalidateQueries({ queryKey: eventsKey(key) })
  void client.invalidateQueries({ queryKey: activityKey(pr) })
  void client.invalidateQueries({ queryKey: ['findings', pr] })
  void client.invalidateQueries({ queryKey: ['pr', pr] })
}

/**
 * Posts to the finding's thread. Once posted, the finding's draft is forgotten if it is still the text sent, even
 * when the box is gone by then.
 */
export function usePostMessage(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<Posted, EditError | Error, NewThreadMessage>({
    mutationFn: (body) => postMessage(key, body),
    onSuccess: (_posted, body) => {
      if (draftOf(key).text === body.text) keepDraft(key, { text: '' })
      threadChanged(client, pr, key)
    },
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

/**
 * Follows every reply running on the PR's findings, whether or not its thread is open (wave THR review, T6-6): a
 * thread the page read with a reply running is read again until the reply ends, and then the findings, whose thread
 * counts and proposals dots the list shows, the thread and the history are read again. Mounted with the findings
 * list, so "All findings" or another tab does not leave the list stale.
 */
export function useReplyEnds(pr: number, findingKeys: readonly string[], pollMs = RUNNING_POLL_MS) {
  const client = useQueryClient()
  const [watched, setWatched] = useState<readonly string[]>([])
  const running = useRef(new Set<string>())
  const keys = findingKeys.join('\n')

  useEffect(() => {
    const ours = new Set(keys.split('\n'))
    const look = (key: unknown, data: unknown) => {
      if (typeof key !== 'string' || !ours.has(key)) return
      if ((data as Thread | undefined)?.running) {
        if (!running.current.has(key)) {
          running.current.add(key)
          setWatched([...running.current])
        }
      } else if (data !== undefined && running.current.delete(key)) {
        setWatched([...running.current])
        threadChanged(client, pr, key)
      }
    }
    const cache = client.getQueryCache()
    for (const query of cache.findAll({ queryKey: ['thread'] })) {
      look(query.queryKey[1], query.state.data)
    }
    return cache.subscribe((event) => {
      if (event.type !== 'updated' || event.query.queryKey[0] !== 'thread') return
      look(event.query.queryKey[1], event.query.state.data)
    })
  }, [client, pr, keys])

  useQueries({
    queries: watched.map((key) => ({
      queryKey: threadKey(key),
      queryFn: () => getThread(key),
      refetchInterval: (query: { state: { data?: Thread } }) =>
        query.state.data?.running ? pollMs : false,
    })),
  })
}

/** Why a re-added reopen proposal is closed: it is not lost, it lives on as a new finding. */
export const READDED_REASON =
  'Added again as a new finding: the linter does not take a closed id back'

/**
 * "Re-add as a new finding" from a reopen proposal the linter cannot take under its id (REOPEN_NEEDS_NEW_ID, THR
 * §3.3, wave THR review T6-2): the finding is added again from the stored text the proposal carries (a closed
 * finding has no body), "Reopens <id>." leading its What, then the proposal is closed as rejected, saying why, in
 * that order so a failure never loses it.
 */
export function useReaddProposal(pr: number, finding: Finding) {
  const client = useQueryClient()
  return useMutation<Finding, EditError | Error, PendingEdit>({
    mutationFn: async (proposal) => {
      const added = await addFinding(pr, readdedAs(finding, proposal))
      await rejectProposal(proposal.id, READDED_REASON)
      return added
    },
    onSettled: () => threadChanged(client, pr, finding.key),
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
