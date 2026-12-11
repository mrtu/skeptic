import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import type { Plan } from './model'

type Job = components['schemas']['Job']

/** The plan of a PR, or `none` when analysis has not run for it (404). */
export type PlanAnswer = { kind: 'found'; plan: Plan } | { kind: 'none' }

export const planKeys = {
  plan: (pr: number) => ['plan', pr] as const,
  analyse: (pr: number) => ['plan', pr, 'analyse'] as const,
}

/**
 * `/api/prs/{n}/units`: the latest stored plan, which may be for an older head than the PR's latest (WF-5 keeps the
 * latest plan readable). A 404 means no plan yet.
 */
export function usePlan(pr: number, enabled = true) {
  return useQuery({
    queryKey: planKeys.plan(pr),
    enabled,
    retry: false,
    queryFn: async (): Promise<PlanAnswer> => {
      const { data, response } = await apiClient.GET('/api/prs/{n}/units', {
        params: { path: { n: pr } },
      })
      if (response.status === 404) return { kind: 'none' }
      if (!data) throw new Error('Could not load the plan')
      return { kind: 'found', plan: data }
    },
  })
}

export const LIVE_JOB = new Set<Job['status']>(['QUEUED', 'RUNNING'])

/** How often the latest analyse job is asked again while it is queued or running. */
export const ANALYSE_POLL_MS = 5000

/** The PR's latest ANALYSE job, if any: asked again while it runs. */
export function useLatestAnalyse(pr: number, enabled = true) {
  return useQuery({
    queryKey: planKeys.analyse(pr),
    enabled,
    retry: false,
    queryFn: async (): Promise<Job | null> => {
      const { data } = await apiClient.GET('/api/jobs', {
        params: { query: { pr, limit: 100 } },
      })
      return data?.find((job) => job.type === 'ANALYSE') ?? null
    },
    refetchInterval: (query) =>
      query.state.data && LIVE_JOB.has(query.state.data.status) ? ANALYSE_POLL_MS : false,
  })
}

/** The PR, as the workspace loads it (the same query, so it is asked once). */
export function usePr(pr: number) {
  return useQuery({
    queryKey: ['pr', pr],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', { params: { path: { n: pr } } })
      return data ?? null
    },
  })
}
