import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useMemo } from 'react'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { useMeta } from '../../ui/links'
import { buildTrace } from './trace'

type Schemas = components['schemas']
export type Job = Schemas['Job']
export type JobDetail = Schemas['JobDetail']
export type JobEvent = Schemas['JobEvent']
export type JobStatus = Schemas['JobStatus']
export type JobType = Schemas['JobType']
export type NewJob = Schemas['NewJob']
export type PrSummary = Schemas['PrSummary']
export type ReviewRun = Schemas['ReviewRun']
export type ReviewStatus = Schemas['ReviewStatus']
export type RebaseCheck = Schemas['RebaseCheck']
export type TraceStep = Schemas['TraceStep']
type Problem = Schemas['Problem']

/** What a review may run with, from `/api/meta` (U7-3): absent until the app serves it. */
export interface ReviewSettings {
  /** The models `params.model` may name, the first the one a review runs by default. */
  models?: string[]
  /** The efforts `params.effort` may name, the first the default. */
  efforts?: string[]
  /** The most one `claude` call of a review may spend. */
  budgetUsd?: number
}

export function useReviewSettings(): ReviewSettings {
  const meta = useMeta()
  return {
    ...(meta?.reviewModels?.length ? { models: meta.reviewModels } : {}),
    ...(meta?.reviewEfforts?.length ? { efforts: meta.reviewEfforts } : {}),
    ...(meta?.reviewBudgetUsd !== undefined ? { budgetUsd: meta.reviewBudgetUsd } : {}),
  }
}

/** The app's own words for a refused call: the problem's detail, untrusted, shown as text. */
export function problemMessage(error: unknown, fallback: string): string {
  const detail = (error as Problem | undefined)?.detail
  return typeof detail === 'string' && detail.trim() !== '' ? detail : fallback
}

export function usePrs() {
  return useQuery({
    queryKey: ['prs'],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/prs')
      if (error || !data) throw new Error('Could not load the PRs')
      return data
    },
    // The queue follows running reviews without a stream per PR
    refetchInterval: (query) =>
      query.state.data?.some((pr) => pr.review?.running) ? 5_000 : 30_000,
  })
}

/** A PR's review history, newest first (`GET /api/prs/{n}/reviews`). */
export function useReviewHistory(pr: number, enabled = true) {
  return useQuery({
    queryKey: ['reviews', pr],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/reviews', {
        params: { path: { n: pr } },
      })
      if (error || !data) throw new Error('Could not load the review history')
      return data
    },
    enabled,
  })
}

export function useJobs(status?: JobStatus) {
  return useQuery({
    queryKey: ['jobs', 'list', status ?? 'all'],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs', {
        params: { query: status ? { status } : {} },
      })
      if (error || !data) throw new Error('Could not load the jobs')
      return data
    },
    refetchInterval: (query) =>
      query.state.data?.some((j) => j.status === 'RUNNING' || j.status === 'QUEUED')
        ? 5_000
        : 30_000,
  })
}

async function fetchJob(id: string) {
  const { data, error, response } = await apiClient.GET('/api/jobs/{id}', {
    params: { path: { id } },
  })
  if (response.status === 404) return null
  if (error || !data) throw new Error('Could not load the job')
  return data
}

export function useJob(id: string) {
  return useQuery({ queryKey: ['jobs', id], queryFn: () => fetchJob(id) })
}

/**
 * A running review's turns and cost so far (UX §1.4), from its job's latest events: the run's own figures come only
 * when a `claude` call ends, so the PR's `lastRun` has none for most of a run.
 */
export function useRunningFigures(id: string | undefined): RunningFigures {
  const { data } = useQuery({
    queryKey: ['jobs', id],
    queryFn: () => fetchJob(id!),
    enabled: id !== undefined,
    refetchInterval: 5_000,
  })
  return useMemo(() => {
    if (!data) return {}
    const { counters } = buildTrace(data.recentEvents ?? [])
    const turns = Math.max(counters.turns, data.turns ?? 0)
    const costUsd = counters.costUsd ?? data.costUsd
    return {
      ...(turns > 0 ? { turns } : {}),
      ...(costUsd !== undefined ? { costUsd } : {}),
      ...(data.runMs !== undefined ? { runMs: data.runMs } : {}),
      ...(data.sleptMs !== undefined ? { sleptMs: data.sleptMs } : {}),
    }
  }, [data])
}

/** A running review's figures so far: turns and cost, and its run time and time asleep (JOB-2). */
export interface RunningFigures {
  turns?: number
  costUsd?: number
  runMs?: number
  sleptMs?: number
}

/** A stopped review's job, read once, for why it stopped (JOB-2): the queue says when sleep or the network paused it. */
export function useStoppedJob(id: string | undefined) {
  return useQuery({
    queryKey: ['jobs', id],
    queryFn: () => fetchJob(id!),
    enabled: id !== undefined,
  }).data
}

/** Enqueues a job. A refusal throws the app's problem detail as the error's message. */
export function useEnqueue() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: async (job: NewJob): Promise<Job> => {
      const { data, error } = await apiClient.POST('/api/jobs', { body: job })
      if (error || !data) throw new Error(problemMessage(error, 'The app did not queue the job'))
      return data
    },
    onSuccess: (job) => {
      void client.invalidateQueries({ queryKey: ['prs'] })
      void client.invalidateQueries({ queryKey: ['jobs'] })
      if (job.pr !== undefined) void client.invalidateQueries({ queryKey: ['reviews', job.pr] })
    },
  })
}
