import { useEffect } from 'react'
import { useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import {
  addFinding,
  dismissJob,
  EditError,
  editFinding,
  exportPr,
  getJob,
  listClosedEdits,
  type ClosedEdit,
  type Finding,
  type FindingEdit,
  type Job,
  type JobDetail,
  type NewFinding,
} from './api'
import { activityKey, FINDING_EVENTS } from '../history/keys'

/** The query key the PR route uses for `/api/prs/{n}/findings`. Edits update it in place. */
export function findingsKey(pr: number) {
  return ['findings', pr] as const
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

/**
 * What a change of the PR's findings makes stale: the findings, and the PR itself and the queue, whose finding
 * counts the header and the rows show (wave UXb review, U8-5), and the history, where every edit, undo and export is
 * an event (wave THR review, T7-4).
 */
function findingsChanged(client: QueryClient, pr: number) {
  void client.invalidateQueries({ queryKey: findingsKey(pr) })
  void client.invalidateQueries({ queryKey: [FINDING_EVENTS] })
  void client.invalidateQueries({ queryKey: activityKey(pr) })
  void client.invalidateQueries({ queryKey: ['pr', pr] })
  void client.invalidateQueries({ queryKey: ['prs'] })
}

/** Edits one finding: accept, void, severity or text. The result replaces the finding in the cache. */
export function useEditFinding(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<Finding, EditError | Error, FindingEdit>({
    mutationFn: (edit) => editFinding(key, edit),
    onSuccess: (finding) => {
      replaceFinding(client, pr, finding)
      findingsChanged(client, pr)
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
      findingsChanged(client, pr)
    },
  })
}

/** Why export is not possible for this PR's review file. Problem text is untrusted. */
export interface ReadOnlyReason {
  reason: string
  errors: string[]
}

/**
 * The export refusal codes of the contract's `Problem.code` (409 from `/api/prs/{n}/export`). The bar acts on
 * the code, never on the status alone.
 */
export type RefusalCode =
  | 'LINT_FAILED'
  | 'PR_BUSY'
  | 'NOTHING_PENDING'
  | 'EXPORT_REFUSED'
  | 'HUMAN_PASS_UNSUPPORTED'
  | 'REVIEW_RESUMABLE'
  | 'REOPEN_NEEDS_NEW_ID'

const REFUSAL_CODES = new Set<string>([
  'LINT_FAILED',
  'PR_BUSY',
  'NOTHING_PENDING',
  'EXPORT_REFUSED',
  'HUMAN_PASS_UNSUPPORTED',
  'REVIEW_RESUMABLE',
  'REOPEN_NEEDS_NEW_ID',
])

/** An export refusal: its code when the app sent a known one, its detail and its reasons. Text is untrusted. */
export interface Refusal extends ReadOnlyReason {
  code: RefusalCode | undefined
  /** The job the refusal is about: with REVIEW_RESUMABLE, the review to dismiss (F17-2). */
  job: string | undefined
}

export function refusalOf(error: unknown): Refusal | undefined {
  if (!(error instanceof EditError) || !error.conflict) return undefined
  const code = error.problem.code
  return {
    code: code !== undefined && REFUSAL_CODES.has(code) ? (code as RefusalCode) : undefined,
    job: typeof error.problem.job === 'string' ? error.problem.job : undefined,
    reason: error.message,
    errors: error.errors,
  }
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
 * Whether an export job has ended for good. An export is deterministic: one the app's restart left
 * `INTERRUPTED` is queued again by the recovery and runs to its end, so it is still followed (U6-3).
 */
export function exportEnded(job: Job): boolean {
  if (job.status === 'INTERRUPTED' && job.type === 'EXPORT') return false
  return isTerminal(job.status)
}

/**
 * Starts an export and follows its job to the end. A refusal is the last attempt's error, with its code, so
 * the next attempt clears it (U6-1). A lint failure makes the route fetch the review file again, whose
 * read-only flag then holds the export. When the job succeeds, the findings and the review file are fetched
 * again.
 */
export function useExport(pr: number, pollMs = 1000) {
  const client = useQueryClient()

  const jobId = useQuery<string | null>({
    queryKey: exportJobKey(pr),
    queryFn: () => null,
    enabled: false,
    initialData: null,
  }).data

  // The export response is a Job, each poll a JobDetail with the handler's outcome
  const job = useQuery<Job & Pick<JobDetail, 'outcome'>, EditError | Error>({
    queryKey: jobKey(jobId ?? ''),
    queryFn: () => getJob(jobId ?? ''),
    enabled: Boolean(jobId),
    // Stops at the end of the job, or when the job can't be read: the bar then shows the error.
    refetchInterval: (query) => {
      const data = query.state.data
      if (query.state.status === 'error') return false
      return data && exportEnded(data) ? false : pollMs
    },
  })

  const mutation = useMutation<Job, EditError | Error, void>({
    mutationFn: () => exportPr(pr),
    onSuccess: (started) => {
      client.setQueryData(jobKey(started.id), started)
      client.setQueryData(exportJobKey(pr), started.id)
    },
    onError: (error) => {
      const code = refusalOf(error)?.code
      // The app's view changed: a lint failure or work on the PR the page has not seen yet
      if (code === 'LINT_FAILED' || code === 'NOTHING_PENDING') {
        void client.invalidateQueries({ queryKey: ['reviewFile', pr] })
        void client.invalidateQueries({ queryKey: findingsKey(pr) })
      }
    },
  })

  const status = jobId ? job.data?.status : undefined
  useEffect(() => {
    if (status !== 'SUCCEEDED') return
    findingsChanged(client, pr)
    void client.invalidateQueries({ queryKey: closedEditsKey(pr) })
    void client.invalidateQueries({ queryKey: ['reviewFile', pr] })
  }, [client, pr, status, jobId])

  return {
    mutation,
    job: jobId ? job.data : undefined,
    jobError: jobId ? job.error : null,
    refusal: refusalOf(mutation.error),
  }
}

/** The query key of the PR's closed edits. An export that succeeds fetches them again. */
export function closedEditsKey(pr: number) {
  return ['closedEdits', pr] as const
}

/**
 * The PR's edits that lapsed (wave M2c review, F13-2): a review's own export can close an edit with no export job
 * on the page to say so. Asked for apart from the other closed edits, so the edits an export wrote after a lapse
 * never push it out of the answer (F17-3).
 */
export function useLapsedEdits(pr: number) {
  return useQuery<ClosedEdit[], EditError | Error>({
    queryKey: [...closedEditsKey(pr), 'lapsed'],
    queryFn: () => listClosedEdits(pr, { lapsed: true }),
  })
}

const STOPPED = new Set<Job['status']>(['BUDGET_EXCEEDED', 'INTERRUPTED'])

/** Whether a job stopped and can still be resumed or dismissed. */
export function isStopped(job: Job): boolean {
  return STOPPED.has(job.status)
}

/**
 * Dismisses the stopped review a REVIEW_RESUMABLE refusal names in its `job`, so it can no longer be resumed and
 * the export can run (wave M2c review, F13-5, F17-2). Never another stopped review of the PR: the app checks one.
 * The dismiss discards the review's drafts, so the findings and closed edits are fetched again.
 */
export function useDismissStoppedReview(pr: number) {
  const client = useQueryClient()
  return useMutation<Job, EditError | Error, string | undefined>({
    mutationFn: async (job) => {
      if (!job) {
        throw new Error(
          'The refusal names no review to dismiss. Open the jobs of this PR and dismiss the stopped review there.',
        )
      }
      return dismissJob(job)
    },
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ['jobs'] })
      void client.invalidateQueries({ queryKey: findingsKey(pr) })
      void client.invalidateQueries({ queryKey: closedEditsKey(pr) })
    },
  })
}
