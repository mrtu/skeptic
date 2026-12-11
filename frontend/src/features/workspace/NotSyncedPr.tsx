import { useQueryClient } from '@tanstack/react-query'
import { useCallback } from 'react'
import { EmptyState } from '../../ui'
import { SyncButtons, usePrSync } from '../jobs/AddPrSync'

/** A PR number as the app takes it: a positive whole number. */
export function isPrNumber(n: number): boolean {
  return Number.isSafeInteger(n) && n > 0
}

/**
 * The PR page of a PR Skeptic has never synced (UX-12): "Sync and review" syncs it and then asks for the review's
 * options and confirm, "Sync only" syncs it. Once synced the page reloads the PR and shows it.
 */
export function NotSyncedPr({ number }: { number: number }) {
  const client = useQueryClient()
  const onSynced = useCallback(
    (pr: number) => {
      void client.invalidateQueries({ queryKey: ['prs'] })
      void client.invalidateQueries({ queryKey: ['pr', pr] })
    },
    [client],
  )
  const flow = usePrSync(onSynced)
  if (!isPrNumber(number)) {
    return (
      <EmptyState title="Not a PR number" icon="pull-request">
        A PR page needs the PR’s number, such as /prs/18315.
      </EmptyState>
    )
  }
  return (
    <EmptyState
      title={`PR #${number} is not synced`}
      icon="pull-request"
      action={<SyncButtons disabled={flow.busy} onStart={(intent) => flow.start(number, intent)} />}
    >
      <p>
        Skeptic has not synced this PR yet. Sync it to fetch its commits, then review it: the review
        asks for its options and starts only when you confirm.
      </p>
      {flow.view}
    </EmptyState>
  )
}
