import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'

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

export function useJob(id: string) {
  return useQuery({
    queryKey: ['jobs', id],
    queryFn: async () => {
      const { data, error, response } = await apiClient.GET('/api/jobs/{id}', {
        params: { path: { id } },
      })
      if (response.status === 404) return null
      if (error || !data) throw new Error('Could not load the job')
      return data
    },
  })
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
