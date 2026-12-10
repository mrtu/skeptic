import { useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { diffKeys } from '../diff/api'
import { problemMessage } from '../jobs/api'

type Schemas = components['schemas']
export type SinceLastReview = Schemas['SinceLastReview']
export type SinceFinding = SinceLastReview['findings'][number]
export type SinceCommit = SinceLastReview['commits'][number]
export type SinceFile = SinceLastReview['files'][number]
export type AnchorState = Schemas['AnchorState']
export type JobDetail = Schemas['JobDetail']

export const rereviewKeys = {
  since: (pr: number, from: string | undefined) => ['since', pr, from ?? 'last'] as const,
}

/** What `/since` answered: the comparison, or that there is no previous review to compare with (404). */
export type SinceResult = { kind: 'found'; since: SinceLastReview } | { kind: 'none' }

/**
 * What changed since the last review (`GET /api/prs/{n}/since`, UX §3.4). A 404 is an answer, not a failure: the PR
 * has no previous review, or its head is one no synced head pinned.
 */
export function useSince(pr: number, from: string | undefined, enabled: boolean) {
  return useQuery({
    queryKey: rereviewKeys.since(pr, from),
    enabled,
    queryFn: async (): Promise<SinceResult> => {
      const { data, error, response } = await apiClient.GET('/api/prs/{n}/since', {
        params: { path: { n: pr }, query: from ? { from } : {} },
      })
      if (response.status === 404) return { kind: 'none' }
      if (error || !data) throw new Error(problemMessage(error, 'Could not load what changed'))
      return { kind: 'found', since: data }
    },
  })
}

const LIVE: readonly JobDetail['status'][] = ['QUEUED', 'RUNNING']

export function isLive(status: JobDetail['status'] | undefined): boolean {
  return status !== undefined && LIVE.includes(status)
}

/** A job's detail, or nothing while there is no job to show. Shares `['jobs', id]` with the job page. */
export function useJobDetail(id: string | undefined) {
  return useQuery({
    queryKey: ['jobs', id ?? ''],
    enabled: id !== undefined,
    // The stream says when a job ends. Without one (a dropped stream, a sync), its status is asked again
    refetchInterval: (query) => (isLive(query.state.data?.status) ? 5_000 : false),
    queryFn: async (): Promise<JobDetail | null> => {
      const { data, error, response } = await apiClient.GET('/api/jobs/{id}', {
        params: { path: { id: id! } },
      })
      if (response.status === 404) return null
      if (error || !data) throw new Error('Could not load the job')
      return data
    },
  })
}

/**
 * Everything on the PR page that a review or carry forward changes: the PR and its status, the findings, hints and
 * threads, the review file, the history and what changed. Called when a job ends, so the previous run is replaced.
 */
export function refreshPr(client: QueryClient, pr: number) {
  for (const key of [
    ['pr', pr],
    ['prs'],
    diffKeys.findings(pr),
    ['hints', pr],
    ['threads', pr],
    ['prFiles', pr],
    ['reviewFile', pr],
    ['reviews', pr],
    ['since', pr],
    ['draft', pr],
  ]) {
    void client.invalidateQueries({ queryKey: key })
  }
}

/** Resume or dismiss the PR's stopped review (`ReviewStatus.resumeJob`). A refusal says why in the app's words. */
export function useStoppedReview(pr: number, job: string | undefined) {
  const client = useQueryClient()
  const call = (action: 'resume' | 'dismiss') => async () => {
    const path = { params: { path: { id: job! } } }
    const { data, error } =
      action === 'resume'
        ? await apiClient.POST('/api/jobs/{id}/resume', path)
        : await apiClient.POST('/api/jobs/{id}/dismiss', path)
    if (error || !data) {
      throw new Error(
        problemMessage(
          error,
          action === 'resume' ? 'The app did not resume the review' : 'The app did not dismiss it',
        ),
      )
    }
    return data
  }
  const settle = () => {
    refreshPr(client, pr)
    if (job) void client.invalidateQueries({ queryKey: ['jobs', job] })
    void client.invalidateQueries({ queryKey: ['jobs', 'list'] })
  }
  const resume = useMutation({ mutationFn: call('resume'), onSuccess: settle })
  const dismiss = useMutation({ mutationFn: call('dismiss'), onSuccess: settle })
  return { resume, dismiss }
}
