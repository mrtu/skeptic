import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Link, useRouter } from '@tanstack/react-router'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { Button } from '../../ui'

type Job = components['schemas']['Job']
type Problem = components['schemas']['Problem']

/**
 * Why the app refused an INDEX job (FIX-22), in the screen's own words. The problem's detail is untrusted and is
 * not shown.
 */
const REFUSALS: Record<string, string> = {
  INDEX_NOT_PINNED:
    'This commit is not one a synced PR pinned, nor one indexed before, so it cannot be indexed.',
  INDEX_QUEUE_FULL:
    'The index queue is full: try again once some have run. Each index job runs one at a time.',
}

const codeOf = (error: unknown): string | undefined => {
  const code = (error as Problem | undefined)?.code
  return typeof code === 'string' ? code : undefined
}

/** Queues an INDEX job that indexes a commit again from the start, whatever its state. */
export function useIndexAgain(head: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: async (): Promise<Job> => {
      const { data, error } = await apiClient.POST('/api/jobs', {
        body: { type: 'INDEX', head, params: { reindex: true } },
      })
      if (error || !data) {
        const code = codeOf(error)
        throw new Error(
          (code && REFUSALS[code]) ?? 'Could not index the commit again: the request failed.',
        )
      }
      return data
    },
    onSuccess: () => void client.invalidateQueries({ queryKey: ['jobs'] }),
  })
}

/**
 * "Index again" for a commit whose index failed, was cancelled or was interrupted (FIX-19, wave M3b review NX-3):
 * the button, then the queued job or why the app refused it, as text.
 */
export function IndexAgain({
  head,
  disabled = false,
  onQueued,
}: {
  head: string
  disabled?: boolean
  onQueued?: (job: Job) => void
}) {
  const reindex = useIndexAgain(head)
  // Through the router, so the code trail and the history stay (wave UXa review). A screen mounted with no router
  // (a component test) gets the plain link
  const router = useRouter({ warn: false }) as ReturnType<typeof useRouter> | null
  return (
    <span className="index-again">
      <Button
        icon="sync"
        onClick={() => reindex.mutate(undefined, { onSuccess: (job) => onQueued?.(job) })}
        disabled={disabled || reindex.isPending}
      >
        Index again
      </Button>
      {reindex.data && (
        <span role="status">
          {' '}
          Indexing queued:{' '}
          {router ? (
            <Link to="/jobs/$id" params={{ id: reindex.data.id }}>
              job {reindex.data.id}
            </Link>
          ) : (
            <a href={`/jobs/${encodeURIComponent(reindex.data.id)}`}>job {reindex.data.id}</a>
          )}
        </span>
      )}
      {reindex.error && <span role="alert"> {reindex.error.message}</span>}
    </span>
  )
}
