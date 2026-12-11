import {
  useInfiniteQuery,
  useMutation,
  useQueryClient,
  type QueryClient,
} from '@tanstack/react-query'
import type { EditError } from '../edits'
import {
  applyRollback,
  getActivity,
  getFindingEvents,
  previewRollback,
  type Activity,
  type ActivityFilter,
  type FindingEvent,
  type RollbackApplied,
  type RollbackPlan,
} from './api'

/** A page of a finding's history: the contract's default. */
export const EVENTS_PAGE = 50
/** A page of the PR's activity: the contract's default. */
export const ACTIVITY_PAGE = 100

export function eventsKey(key: string) {
  return ['finding-events', key] as const
}

export function activityKey(pr: number) {
  return ['pr-activity', pr] as const
}

/**
 * The finding's events, newest first, a page at a time. The next page is the events older than the last one shown,
 * and a page shorter than the limit is the last.
 */
export function useFindingEvents(key: string, limit = EVENTS_PAGE) {
  return useInfiniteQuery<FindingEvent[], EditError | Error>({
    queryKey: [...eventsKey(key), limit],
    queryFn: ({ pageParam }) => getFindingEvents(key, pageParam as string | undefined, limit),
    initialPageParam: undefined,
    getNextPageParam: (last) => (last.length < limit ? undefined : last[last.length - 1]?.id),
  })
}

/** The PR's time line with the filters given, a page at a time by the app's `next` cursor. */
export function useActivity(pr: number, filter: ActivityFilter, limit = ACTIVITY_PAGE) {
  return useInfiniteQuery<Activity, EditError | Error>({
    queryKey: [...activityKey(pr), [...filter.actor].sort(), [...filter.operation].sort(), limit],
    queryFn: ({ pageParam }) => getActivity(pr, filter, pageParam as string | undefined, limit),
    initialPageParam: undefined,
    getNextPageParam: (last) => last.next,
  })
}

/** What a rollback makes stale: the finding's history and thread, the PR's findings, edits and activity. */
export function historyChanged(client: QueryClient, pr: number, key: string) {
  void client.invalidateQueries({ queryKey: eventsKey(key) })
  void client.invalidateQueries({ queryKey: activityKey(pr) })
  void client.invalidateQueries({ queryKey: ['thread', key] })
  void client.invalidateQueries({ queryKey: ['findings', pr] })
  void client.invalidateQueries({ queryKey: ['pr', pr] })
}

export function usePreviewRollback(key: string) {
  return useMutation<RollbackPlan, EditError | Error, string>({
    mutationFn: (to) => previewRollback(key, to),
  })
}

export function useApplyRollback(pr: number, key: string) {
  const client = useQueryClient()
  return useMutation<RollbackApplied, EditError | Error, { to: string; planSha256: string }>({
    mutationFn: ({ to, planSha256 }) => applyRollback(key, to, planSha256),
    onSuccess: () => historyChanged(client, pr, key),
    // A plan that moved: the finding changed under the dialog, so the page reads it again too
    onError: () => historyChanged(client, pr, key),
  })
}
