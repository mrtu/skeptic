import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { apiClient } from '../../api/client'
import { Button, Icon } from '../../ui'
import { useEnqueue, type JobStatus } from './api'
import { StartReviewDialog } from './StartReviewDialog'

/** "Sync and review" asks for the review once the sync has fetched the PR, "Sync only" just opens it. */
export type SyncIntent = 'review' | 'sync'

type Step =
  | { kind: 'idle' }
  | { kind: 'syncing'; pr: number; intent: SyncIntent; job: string }
  | { kind: 'confirm'; pr: number; job: string; head?: string }
  | { kind: 'synced'; pr: number; job: string }
  | { kind: 'failed'; pr: number; job: string; reason: string }
  | { kind: 'refused'; pr: number; reason: string }

/** How often a followed sync is read until it ends. */
export const FOLLOW_MS = 1_000

const ENDED: ReadonlySet<JobStatus> = new Set([
  'SUCCEEDED',
  'FAILED',
  'NEEDS_ATTENTION',
  'ABORTED',
  'CANCELLED',
  'INTERRUPTED',
  'BUDGET_EXCEEDED',
])

export interface PrSync {
  /** Posts the SYNC and follows it. */
  start: (pr: number, intent: SyncIntent) => void
  /** A sync is being queued or followed, or the review dialog is open. */
  busy: boolean
  /** The progress line, the failure and the review dialog, for the caller to place. */
  view: ReactNode
}

/**
 * Syncs a PR Skeptic may never have seen, as `bin/skeptic review` does (UX-12): posts SYNC and follows the job until
 * it ends. With "Sync and review" the review dialog then opens on the head the sync fetched, so a review, which costs
 * money, starts only on its confirm. `onDone` runs once the PR is synced and nothing more is asked: after "Sync
 * only", or once the dialog closes, started or not. A failed sync shows the job's error, untrusted, as text.
 */
export function usePrSync(onDone: (pr: number) => void): PrSync {
  const enqueue = useEnqueue()
  const [step, setStep] = useState<Step>({ kind: 'idle' })
  const followed = step.kind === 'syncing' ? step.job : undefined

  const job = useQuery({
    queryKey: ['jobs', followed],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}', {
        params: { path: { id: followed! } },
      })
      if (error || !data) throw new Error('Could not read the sync job')
      return data
    },
    enabled: followed !== undefined,
    refetchInterval: (query) =>
      query.state.data && ENDED.has(query.state.data.status) ? false : FOLLOW_MS,
  })

  const status = job.data?.status
  useEffect(() => {
    if (step.kind !== 'syncing' || !job.data || job.data.id !== step.job) return
    if (!status || !ENDED.has(status)) return
    if (status !== 'SUCCEEDED') {
      setStep({
        kind: 'failed',
        pr: step.pr,
        job: step.job,
        reason: job.data.error ?? `The sync ended ${status.toLowerCase().replace(/_/g, ' ')}`,
      })
    } else if (step.intent === 'review') {
      setStep({ kind: 'confirm', pr: step.pr, job: step.job, head: job.data.head })
    } else {
      setStep({ kind: 'synced', pr: step.pr, job: step.job })
      onDone(step.pr)
    }
  }, [step, status, job.data, onDone])

  const start = useCallback(
    (pr: number, intent: SyncIntent) => {
      enqueue.mutate(
        { type: 'SYNC', pr },
        {
          onSuccess: (queued) => setStep({ kind: 'syncing', pr, intent, job: queued.id }),
          onError: (error) => setStep({ kind: 'refused', pr, reason: error.message }),
        },
      )
    },
    [enqueue],
  )

  const busy = enqueue.isPending || step.kind === 'syncing' || step.kind === 'confirm'

  let view: ReactNode = null
  switch (step.kind) {
    case 'syncing':
    case 'synced':
      view = (
        <p role="status" className="sk-notice">
          <Icon name="sync" size={12} />
          <span>
            {step.kind === 'syncing'
              ? `Syncing #${step.pr}${step.intent === 'review' ? ', then the review options' : ''}...`
              : `#${step.pr} synced`}
          </span>
          <Link to="/jobs/$id" params={{ id: step.job }}>
            View job
          </Link>
        </p>
      )
      break
    case 'confirm':
      view = (
        <StartReviewDialog
          open
          pr={step.pr}
          head={step.head}
          onClose={() => {
            const pr = step.pr
            setStep({ kind: 'synced', pr, job: step.job })
            onDone(pr)
          }}
        />
      )
      break
    case 'failed':
      view = (
        <p role="alert" className="sk-notice" data-error>
          <Icon name="alert" size={12} />
          <span>{`The sync of #${step.pr} failed: ${step.reason}`}</span>
          <Link to="/jobs/$id" params={{ id: step.job }}>
            View job
          </Link>
        </p>
      )
      break
    case 'refused':
      view = (
        <p role="alert" className="sk-notice" data-error>
          <Icon name="alert" size={12} />
          <span>{`The app did not sync #${step.pr}: ${step.reason}`}</span>
        </p>
      )
      break
  }

  return { start, busy, view }
}

/** The two actions, in this order wherever a PR is added. */
export function SyncButtons({
  onStart,
  disabled,
  size = 'md',
  submit = false,
}: {
  onStart: (intent: SyncIntent) => void
  disabled?: boolean
  size?: 'sm' | 'md'
  /** "Sync and review" is the form's submit: Enter in the box picks it. */
  submit?: boolean
}) {
  return (
    <span className="sk-job-actions-buttons">
      <Button
        type={submit ? 'submit' : 'button'}
        variant="primary"
        size={size}
        icon="play"
        disabled={disabled}
        onClick={submit ? undefined : () => onStart('review')}
      >
        Sync and review...
      </Button>
      <Button size={size} icon="sync" disabled={disabled} onClick={() => onStart('sync')}>
        Sync only
      </Button>
    </span>
  )
}
