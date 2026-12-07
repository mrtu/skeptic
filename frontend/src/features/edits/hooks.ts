import { useEffect } from 'react'
import { useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import {
  addFinding,
  EditError,
  editFinding,
  exportPr,
  getJob,
  type Finding,
  type FindingEdit,
  type Job,
  type NewFinding,
} from './api'

/** The query key the PR route uses for `/api/prs/{n}/findings`. Edits update it in place. */
export function findingsKey(pr: number) {
  return ['findings', pr] as const
}

function exportRefusalKey(pr: number) {
  return ['edits', 'exportRefusal', pr] as const
}

function exportJobKey(pr: number) {
  return ['edits', 'exportJob', pr] as const
}

function jobKey(id: string) {
  return ['edits', 'job', id] as const
}

function replaceFinding(client: QueryClient, pr: number, updated: Finding) {
  client.setQueryData<Finding[]>(findingsKey(pr), (old) => {
    if (!old) return old
    const found = old.some((f) => f.key === updated.key)
    return found ? old.map((f) => (f.key === updated.key ? updated : f)) : [...old, updated]
  })
}

/** Edits one finding: accept, void, severity or text. The result replaces the finding in the cache. */
export function useEditFinding(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<Finding, EditError | Error, FindingEdit>({
    mutationFn: (edit) => editFinding(key, edit),
    onSuccess: (finding) => {
      replaceFinding(client, pr, finding)
      void client.invalidateQueries({ queryKey: findingsKey(pr) })
    },
  })
}

/** Adds a human finding at an anchor. */
export function useAddFinding(pr: number) {
  const client = useQueryClient()
  return useMutation<Finding, EditError | Error, NewFinding>({
    mutationFn: (finding) => addFinding(pr, finding),
    onSuccess: (finding) => {
      replaceFinding(client, pr, finding)
      void client.invalidateQueries({ queryKey: findingsKey(pr) })
    },
  })
}

/** Why export is not possible for this PR's review file. Problem text is untrusted. */
export interface ReadOnlyReason {
  reason: string
  errors: string[]
}

const TERMINAL = new Set<Job['status']>([
  'SUCCEEDED',
  'FAILED',
  'NEEDS_ATTENTION',
  'ABORTED',
  'CANCELLED',
  'INTERRUPTED',
  'BUDGET_EXCEEDED',
])

export function isTerminal(status: Job['status']): boolean {
  return TERMINAL.has(status)
}

/**
 * Starts an export and follows its job to the end. A 409 refusal (a lint-failing review file) is remembered
 * for the PR, so the export stays disabled and says why. When the job succeeds, the findings and the review
 * file are fetched again.
 */
export function useExport(pr: number, pollMs = 1000) {
  const client = useQueryClient()

  const refusal = useQuery<ReadOnlyReason | null>({
    queryKey: exportRefusalKey(pr),
    queryFn: () => null,
    enabled: false,
    initialData: null,
  }).data

  const jobId = useQuery<string | null>({
    queryKey: exportJobKey(pr),
    queryFn: () => null,
    enabled: false,
    initialData: null,
  }).data

  const job = useQuery<Job, EditError | Error>({
    queryKey: jobKey(jobId ?? ''),
    queryFn: () => getJob(jobId ?? ''),
    enabled: Boolean(jobId),
    // Stops at the end of the job, or when the job can't be read: the bar then shows the error.
    refetchInterval: (query) => {
      const status = query.state.data?.status
      if (query.state.status === 'error') return false
      return status && isTerminal(status) ? false : pollMs
    },
  })

  const mutation = useMutation<Job, EditError | Error, void>({
    mutationFn: () => exportPr(pr),
    onSuccess: (started) => {
      client.setQueryData(exportRefusalKey(pr), null)
      client.setQueryData(jobKey(started.id), started)
      client.setQueryData(exportJobKey(pr), started.id)
    },
    onError: (error) => {
      if (error instanceof EditError && error.conflict) {
        client.setQueryData<ReadOnlyReason>(exportRefusalKey(pr), {
          reason: error.message,
          errors: error.errors,
        })
      }
    },
  })

  const status = jobId ? job.data?.status : undefined
  useEffect(() => {
    if (status !== 'SUCCEEDED') return
    void client.invalidateQueries({ queryKey: findingsKey(pr) })
    void client.invalidateQueries({ queryKey: ['reviewFile', pr] })
  }, [client, pr, status, jobId])

  return {
    mutation,
    job: jobId ? job.data : undefined,
    jobError: jobId ? job.error : null,
    refusal: refusal ?? undefined,
  }
}
