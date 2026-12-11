import './rereview.css'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import {
  Button,
  SplitButton,
  useGithubUrl,
  useShortcut,
  type SplitButtonItem,
  type TabItem,
} from '../../ui'
import { DRAFT_TAB, ReviewDraftTab } from '../draft/tab'
import { usePrFindings } from '../diff/api'
import { buildTrace, CarryForwardDialog, StartReviewDialog, useJobEvents } from '../jobs'
import { useEnqueue, useReviewHistory, type Job } from '../jobs/api'
import { PrWorkspace, type ReviewAt, type WorkspaceSearch } from '../workspace'
import { AgentPanel } from './AgentPanel'
import { isLive, refreshPr, useJobDetail, useSince, useStoppedReview } from './api'
import { FreshnessBar } from './FreshnessBar'
import { SincePanel } from './SincePanel'
import { primaryOf, reviewIsBehind, situationOf, type Action } from './state'

type PrDetail = components['schemas']['PrDetail']

/** The right-pane tabs this page adds: "Since review" and Agent (UX §3.4, §4). */
export const SINCE_TAB = 'since'
export const AGENT_TAB = 'agent'

/** The workspace's search: its tabs name "Since review" and Agent too. */
export type RereviewSearch = WorkspaceSearch

export interface RereviewPageProps {
  number: number
  search: RereviewSearch
  onSearch: (next: RereviewSearch, options?: { replace?: boolean }) => void
  /** The left pane's top, above the files: the Plan panel (UI-8). */
  sidebarTop?: ReactNode
  /** Right-pane tabs after this page's own: Flow (UI-8). */
  extraTabs?: readonly TabItem[]
}

const SCOPE = 'PR workspace'
const SHA = /^[0-9a-f]{7,40}$/

type DialogKind = 'review' | 'carry' | undefined

interface Notice {
  text: string
  job?: string
}

/**
 * The PR page with re-reviews (UX §1.4, §3, §4) and the GitHub review draft (UX §5): the workspace, with the
 * freshness bar under its header, the re-review actions and "Prepare GitHub review" in its header, and the Review,
 * "Since review" and Agent tabs in its right pane. While a review runs, the findings and verdict stay, dimmed and
 * labelled the previous run's, until the job ends and the page reloads them.
 */
export function RereviewPage({
  number,
  search,
  onSearch,
  sidebarTop,
  extraTabs = [],
}: RereviewPageProps) {
  const { data: pr } = useQuery({
    queryKey: ['pr', number],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', { params: { path: { n: number } } })
      return data ?? null
    },
  })
  const slots = useRereview(number, pr ?? undefined, search, onSearch)
  return (
    <div
      className="rr-page"
      data-rerun={slots.rerun || undefined}
      data-behind={slots.reviewAt ? true : undefined}
    >
      <PrWorkspace
        number={number}
        search={search}
        onSearch={onSearch}
        actions={slots.actions}
        extraTabs={[...slots.tabs, ...extraTabs]}
        banner={slots.bar}
        sidebarTop={sidebarTop}
        reviewAt={slots.reviewAt}
      />
      {slots.dialogs}
    </div>
  )
}

function useRereview(
  number: number,
  pr: PrDetail | undefined,
  search: RereviewSearch,
  onSearch: RereviewPageProps['onSearch'],
) {
  const client = useQueryClient()
  const navigate = useNavigate()
  const githubUrl = useGithubUrl()
  const enqueue = useEnqueue()
  const review = pr?.review
  const [dialog, setDialog] = useState<DialogKind>()
  const [followed, setFollowed] = useState<string>()
  const [notice, setNotice] = useState<Notice>()

  // ---- The job this page follows: one started or resumed here, else the PR's running one, else the last run
  const running = review?.running ? review.lastRun?.job : undefined
  const followId = followed ?? running
  // The last review run, never an export: its trace is the Agent tab's, its model and effort the dialog's (U9-2)
  const exported = review?.lastRun?.kind === 'HUMAN_PASS'
  const history = useReviewHistory(number, exported)
  const lastReview = exported
    ? history.data?.find((run) => run.kind !== 'HUMAN_PASS' && run.source === 'SKEPTIC')
    : review?.lastRun
  const lastJob = lastReview?.job
  const shownId = followId ?? lastJob
  const shown = useJobDetail(shownId)
  const live =
    shownId !== undefined && (shown.data ? isLive(shown.data.status) : followId !== undefined)
  const events = useJobEvents(shownId ?? '', shown.data?.recentEvents, live && shown.data != null)
  const counters = useMemo(() => buildTrace(events).counters, [events])

  // A sync queued here: the bar updates when it ends
  const [syncJob, setSyncJob] = useState<string>()
  const sync = useJobDetail(syncJob)

  // When the followed job ends, the previous run is replaced: everything it changed is read again, and the page
  // follows the PR's own state again, so a review started elsewhere later is the one shown (U9-3)
  const wasLive = useRef(live)
  useEffect(() => {
    if (wasLive.current && !live) {
      refreshPr(client, number)
      setFollowed(undefined)
    }
    wasLive.current = live
  }, [live, client, number])
  useEffect(() => {
    if (sync.data && !isLive(sync.data.status)) {
      refreshPr(client, number)
      setSyncJob(undefined)
      // A failed sync says so: the bar would otherwise read as if nothing happened (U9-4)
      if (sync.data.status !== 'SUCCEEDED') {
        setNotice({
          text: `Sync ${sync.data.status.toLowerCase().replace(/_/g, ' ')}${sync.data.error ? `: ${sync.data.error}` : ''}`,
          job: sync.data.id,
        })
      }
    }
  }, [sync.data, client, number])

  const situation = situationOf(review, followId !== undefined ? { id: followId, live } : undefined)
  const stopped = useJobDetail(situation.kind === 'stopped' ? situation.job : undefined)
  const { resume, dismiss } = useStoppedReview(
    number,
    situation.kind === 'stopped' ? situation.job : undefined,
  )
  const reviewed = review !== undefined && review.freshness !== 'none'
  const since = useSince(number, undefined, reviewed)
  const findings = usePrFindings(number)

  // ---- Navigation in the page
  const setTab = useCallback(
    (tab: RereviewSearch['tab']) => onSearch({ ...search, tab }, { replace: true }),
    [onSearch, search],
  )
  const started = useCallback(
    (job: Job) => {
      setFollowed(job.id)
      setNotice(undefined)
      refreshPr(client, number)
      onSearch({ ...search, tab: AGENT_TAB }, { replace: true })
    },
    [client, number, onSearch, search],
  )

  const act = useCallback(
    (action: Action | 'changes') => {
      setNotice(undefined)
      switch (action) {
        case 'review':
        case 'rereview':
          return setDialog('review')
        case 'carry':
          return setDialog('carry')
        case 'view':
          return setTab(AGENT_TAB)
        case 'changes':
          return setTab(SINCE_TAB)
        case 'sync':
          return enqueue.mutate(
            { type: 'SYNC', pr: number },
            {
              onSuccess: (job) => {
                setSyncJob(job.id)
                setNotice({ text: 'Sync queued: the bar updates when it ends', job: job.id })
              },
            },
          )
        case 'resume':
          return resume.mutate(undefined, { onSuccess: (job) => started(job) })
        case 'dismiss':
          return dismiss.mutate()
      }
    },
    [enqueue, number, resume, dismiss, setTab, started],
  )

  const primary = primaryOf(situation)
  useShortcut(
    'r',
    () => {
      if (situation.kind !== 'running') setDialog('review')
    },
    { scope: SCOPE, description: 'Re-review, with options and context' },
  )

  const busy = enqueue.isPending || resume.isPending || dismiss.isPending || syncJob !== undefined
  const error = (enqueue.error ?? resume.error ?? dismiss.error)?.message

  // ---- The header's split button: the primary action, and the others in its menu
  const items: SplitButtonItem[] = []
  if (pr) {
    const runningNow = situation.kind === 'running'
    if (!runningNow && primary.action !== 'review' && primary.action !== 'rereview') {
      items.push({
        label: reviewed ? 'Re-review...' : 'Review...',
        icon: 'sync',
        description:
          situation.kind === 'stopped'
            ? 'A new review: the stopped one’s drafts are discarded'
            : 'Model, effort and context for this review',
        onSelect: () => setDialog('review'),
      })
    }
    if (
      !runningNow &&
      primary.action !== 'carry' &&
      review?.rebase?.result === 'REBASE_ONLY' &&
      review.freshness === 'rebased' &&
      !review.failsLint &&
      !review.resumeJob
    ) {
      items.push({
        label: 'Carry forward...',
        icon: 'arrow-right',
        description: 'Rebase only: no AI, no cost',
        onSelect: () => setDialog('carry'),
      })
    }
    if (!runningNow && primary.action !== 'sync') {
      items.push({
        label: 'Sync',
        icon: 'sync',
        description: 'Fetch the PR and check its new commits',
        onSelect: () => act('sync'),
      })
    }
    if (situation.kind === 'stopped') {
      items.push({
        label: 'Dismiss',
        icon: 'x',
        description: 'End the stopped review for good',
        onSelect: () => act('dismiss'),
      })
    }
    if (reviewed) {
      items.push({
        label: 'What changed',
        icon: 'history',
        description: 'Since the last review',
        onSelect: () => setTab(SINCE_TAB),
      })
    }
    if (primary.action !== 'view') {
      items.push({
        label: 'Agent',
        icon: 'eye',
        description: shownId ? 'The last run’s trace' : 'No run yet',
        onSelect: () => setTab(AGENT_TAB),
      })
    }
    if (shownId) {
      items.push({
        label: 'Job page',
        icon: 'link-external',
        onSelect: () => void navigate({ to: '/jobs/$id', params: { id: shownId } }),
      })
    }
  }

  const actions = pr ? (
    <>
      <Button
        size="sm"
        icon="comment"
        variant={search.tab === DRAFT_TAB ? 'default' : 'invisible'}
        aria-pressed={search.tab === DRAFT_TAB}
        onClick={() => setTab(DRAFT_TAB)}
      >
        Prepare GitHub review
      </Button>
      <SplitButton
        size="sm"
        label={primary.label}
        icon={primary.icon}
        variant={primary.emphasis ? 'primary' : 'default'}
        tooltip={primary.tooltip}
        onClick={() => act(primary.action)}
        items={items}
        menuLabel="More review actions"
        disabled={busy && primary.action !== 'view'}
      />
    </>
  ) : undefined

  const previousShown = situation.kind === 'running' && reviewed
  const reviewAt: ReviewAt | undefined =
    review?.reviewedHead &&
    SHA.test(review.reviewedHead) &&
    (reviewIsBehind(review) || previousShown)
      ? { sha: review.reviewedHead, ...(previousShown ? { previous: true } : {}) }
      : undefined

  const sinceData = since.data?.kind === 'found' ? since.data.since : undefined
  const draftTab: TabItem = {
    id: DRAFT_TAB,
    label: 'Review',
    content: (
      <ReviewDraftTab
        pr={number}
        latestHead={pr?.head}
        findings={findings.data ?? []}
        githubUrl={githubUrl}
      />
    ),
  }
  const tabs: TabItem[] = review
    ? [
        draftTab,
        {
          id: SINCE_TAB,
          label: 'Since review',
          ...(sinceData && sinceData.commits.length > 0 ? { count: sinceData.commits.length } : {}),
          content: (
            <SincePanel
              pr={number}
              review={review}
              since={reviewed ? since.data : { kind: 'none' }}
              loading={reviewed && since.isLoading}
              error={since.error?.message}
              findings={findings.data ?? []}
              githubUrl={githubUrl}
              onFinding={(key) =>
                onSearch({
                  ...search,
                  finding: key,
                  file: undefined,
                  line: undefined,
                  tab: undefined,
                })
              }
              onFile={(path) =>
                onSearch({ ...search, file: path, line: undefined, finding: undefined })
              }
            />
          ),
        },
        {
          id: AGENT_TAB,
          label: 'Agent',
          content: (
            <AgentPanel
              pr={number}
              job={shown.data}
              events={events}
              live={live}
              loading={shownId !== undefined && shown.isLoading}
              onReview={() => setDialog('review')}
            />
          ),
        },
      ]
    : [draftTab]

  const bar = pr ? (
    <div className="rr-bar-slot">
      <FreshnessBar
        pr={pr}
        situation={situation}
        since={since.data}
        stopped={stopped.data}
        progress={
          situation.kind === 'running'
            ? {
                turns: Math.max(counters.turns, shown.data?.turns ?? 0),
                ...(counters.costUsd !== undefined ? { costUsd: counters.costUsd } : {}),
                estimated: counters.estimated,
                carry: shown.data?.type === 'CARRY_FORWARD',
                ...(shown.data?.runMs !== undefined ? { runMs: shown.data.runMs } : {}),
                ...(shown.data?.sleptMs !== undefined ? { sleptMs: shown.data.sleptMs } : {}),
              }
            : undefined
        }
        previousShown={previousShown}
        busy={busy}
        error={error}
        onAction={act}
      />
      {notice && (
        <p role="status" className="rr-notice">
          {notice.text}
        </p>
      )}
    </div>
  ) : null

  const dialogs = pr ? (
    <>
      <StartReviewDialog
        open={dialog === 'review'}
        onClose={() => setDialog(undefined)}
        pr={number}
        head={pr.head}
        rereview={reviewed}
        lastRun={lastReview}
        onStarted={started}
      />
      <CarryForwardDialog
        open={dialog === 'carry'}
        onClose={() => setDialog(undefined)}
        pr={number}
        rebase={review?.rebase}
        onQueued={started}
      />
    </>
  ) : null

  return { actions, tabs, bar, dialogs, rerun: previousShown, reviewAt }
}
