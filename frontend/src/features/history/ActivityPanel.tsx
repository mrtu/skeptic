import { useState } from 'react'
import {
  Badge,
  Button,
  CountChips,
  EmptyState,
  Icon,
  isTextTarget,
  JobStatusBadge,
  RelativeTime,
  Sha,
  SkepticMark,
  Tooltip,
  useGithubUrl,
  useShortcut,
  VerdictBadge,
  type SeverityCounts,
  type TabItem,
} from '../../ui'
import { ErrorMessage } from '../edits/ErrorMessage'
import { runKindLabel } from '../jobs/ReviewHistory'
import { revealInvisible } from '../review/markdown'
import { FindingDetail } from '../thread'
import {
  ACTOR_KINDS,
  OPERATIONS,
  type ActivityFilter,
  type Finding,
  type FindingEvent,
  type ReviewRun,
} from './api'
import { ACTOR_LABELS, OPERATION_LABELS, rollbacksByTarget } from './describe'
import { EventBody, JobLink } from './Event'
import { ACTIVITY_PAGE, useActivity } from './hooks'
import { mergeActivity, NoteEvent, timelineNotes } from './notes'
import { useGoToEvent, Timeline } from './Timeline'
import { useHeldAnnotationPage } from '../annotations'
import './history.css'

/** The Activity tab's id in the right pane and the URL (`?tab=activity`). */
export const ACTIVITY_TAB = 'activity'

/** The shortcut scope of a finding opened from the Activity tab: Escape goes back to the time line. */
export const ACTIVITY_SCOPE = 'Activity'

export interface ActivityPanelProps {
  pr: number
  /** The PR's findings: a row opens its finding from these. */
  findings: readonly Finding[]
  /** Set when the app takes no edits: says why in the opened finding. */
  blocked?: string
  /** Items per page. */
  limit?: number
}

const NO_FILTER: ActivityFilter = { actor: [], operation: [] }

function toggle<T>(list: readonly T[], value: T): T[] {
  return list.includes(value) ? list.filter((v) => v !== value) : [...list, value]
}

/** The finding an event is about, in a few words: its id or title, from the list or the event's own snapshots. */
function findingName(event: FindingEvent, finding: Finding | undefined): string {
  const snapshot = event.after ?? event.before
  return revealInvisible(
    finding?.fileId ?? finding?.title ?? snapshot?.fileId ?? snapshot?.title ?? 'A finding',
  )
}

function Filters({
  filter,
  onChange,
}: {
  filter: ActivityFilter
  onChange: (filter: ActivityFilter) => void
}) {
  const filtered = filter.actor.length + filter.operation.length > 0
  return (
    <div className="hist-filters">
      <div className="hist-filter-row" role="group" aria-label="Filter by who acted">
        <span className="hist-filter-label">Who</span>
        {ACTOR_KINDS.map((kind) => (
          <button
            key={kind}
            type="button"
            className="hist-chip"
            aria-pressed={filter.actor.includes(kind)}
            onClick={() => onChange({ ...filter, actor: toggle(filter.actor, kind) })}
          >
            {ACTOR_LABELS[kind]}
          </button>
        ))}
      </div>
      <div className="hist-filter-row">
        <details className="hist-ops">
          <summary>
            <Icon name="filter" size={12} />
            What
            {filter.operation.length > 0 && (
              <span className="sk-counter" aria-label={`${filter.operation.length} chosen`}>
                {filter.operation.length}
              </span>
            )}
          </summary>
          <fieldset className="hist-ops-list">
            <legend className="sk-visually-hidden">Filter by what happened</legend>
            {OPERATIONS.map((op) => (
              <label key={op} className="hist-op-choice">
                <input
                  type="checkbox"
                  checked={filter.operation.includes(op)}
                  onChange={() => onChange({ ...filter, operation: toggle(filter.operation, op) })}
                />
                {OPERATION_LABELS[op]}
              </label>
            ))}
          </fieldset>
        </details>
        {filter.operation.map((op) => (
          <Badge key={op} className="hist-op-badge">
            {OPERATION_LABELS[op]}
          </Badge>
        ))}
        <span className="hist-spacer" />
        {filtered ? (
          <Button size="sm" variant="invisible" icon="x" onClick={() => onChange(NO_FILTER)}>
            Clear filters
          </Button>
        ) : null}
      </div>
      {filtered && (
        <p className="hist-note">Review runs and notes are listed only when nothing is filtered.</p>
      )}
    </div>
  )
}

/** One of the PR's review runs on the time line. The context is the user's own text: a text node. */
function RunRow({ run }: { run: ReviewRun }) {
  const githubUrl = useGithubUrl()
  return (
    <div className="hist-event-body hist-run">
      <div className="hist-event-line">
        <span className="hist-time">
          {/^\d{4}-\d{2}-\d{2}$/.test(run.date) ? (
            <time dateTime={run.date} className="sk-time">
              {run.date}
            </time>
          ) : (
            <RelativeTime date={run.date} />
          )}
        </span>
        <span className="hist-actor hist-actor-agent">
          {run.source === 'SKEPTIC' ? (
            <SkepticMark size={14} detail={{ job: run.job, model: run.model, date: run.date }} />
          ) : (
            <Tooltip content="From the review file’s log: a run outside Skeptic">
              <span
                className="sk-mark hist-mark"
                role="img"
                aria-label="Review file log"
                tabIndex={0}
              >
                <Icon name="file" size={14} />
              </span>
            </Tooltip>
          )}
          {run.job ? (
            <JobLink job={run.job}>{runKindLabel(run.kind)}</JobLink>
          ) : (
            <span>{runKindLabel(run.kind)}</span>
          )}
        </span>
        <span className="hist-op" data-operation="REVIEW_RUN">
          Review run
        </span>
        {run.head && (
          <span className="hist-head">
            at <Sha sha={run.head} githubUrl={githubUrl} />
          </span>
        )}
        {run.verdict && <VerdictBadge kind={run.verdict.kind} text={run.verdict.text} />}
        {run.findings && <CountChips counts={run.findings as SeverityCounts} />}
        {run.status && run.status !== 'SUCCEEDED' && <JobStatusBadge status={run.status} />}
      </div>
      {run.context && (
        <blockquote className="hist-run-context" aria-label="Context for this review">
          {run.context}
        </blockquote>
      )}
    </div>
  )
}

/** A finding opened from the time line: its detail on the Timeline tab, or its history alone when it is gone. */
function OpenedFinding({
  pr,
  findingKey,
  findings,
  blocked,
  onBack,
}: {
  pr: number
  findingKey: string
  findings: readonly Finding[]
  blocked?: string
  onBack: () => void
}) {
  const finding = findings.find((f) => f.key === findingKey)
  useShortcut(
    'escape',
    (event) => {
      // In the reply box, the first Escape leaves it and the second goes back to the time line
      if (isTextTarget(event.target) && event.target instanceof HTMLElement) {
        event.target.blur()
        return
      }
      onBack()
    },
    { scope: ACTIVITY_SCOPE, description: 'Back to the activity' },
  )
  if (finding) {
    return (
      <FindingDetail
        pr={pr}
        finding={finding}
        onBack={onBack}
        backLabel="Activity"
        initialTab="timeline"
        blocked={blocked}
      />
    )
  }
  return (
    <section className="thr-detail" aria-label="A finding no longer listed">
      <div className="thr-detail-bar">
        <Button size="sm" variant="invisible" icon="arrow-left" onClick={onBack}>
          Activity
        </Button>
      </div>
      <p className="hist-note hist-gone-note">
        This finding is no longer in the PR’s findings, as a discarded draft is not. Its history
        stays, read-only.
      </p>
      <Timeline key={findingKey} pr={pr} findingKey={findingKey} />
    </section>
  )
}

/**
 * The PR's activity (THR §4.3): every finding's events and the PR's review runs on one time line, newest first,
 * filtered by who acted and what happened. A row opens its finding on the Timeline tab, or its job's page. Event
 * text is untrusted: text nodes only.
 */
export function ActivityPanel({
  pr,
  findings,
  blocked,
  limit = ACTIVITY_PAGE,
}: ActivityPanelProps) {
  const [filter, setFilter] = useState<ActivityFilter>(NO_FILTER)
  const [opened, setOpened] = useState<string>()
  const activity = useActivity(pr, filter, limit)
  const page = useHeldAnnotationPage(pr)
  const { list, goTo } = useGoToEvent()

  if (opened) {
    return (
      <OpenedFinding
        pr={pr}
        findingKey={opened}
        findings={findings}
        blocked={blocked}
        onBack={() => setOpened(undefined)}
      />
    )
  }

  const items = activity.data?.pages.flatMap((p) => p.items) ?? []
  const events = items.flatMap((i) => (i.event ? [i.event] : []))
  const reverted = rollbacksByTarget(events)
  const byKey = new Map(findings.map((f) => [f.key, f]))
  // Graph and stage notes join the time line, like review runs only when nothing is filtered (REF-5)
  const filtered = filter.actor.length + filter.operation.length > 0
  const notes = activity.data && !filtered ? timelineNotes(page) : []
  const rows = mergeActivity(items, notes, !activity.hasNextPage)

  return (
    <div className="hist-activity" ref={list}>
      <div className="pane-toolbar">
        <h2 className="pane-title">Activity</h2>
      </div>
      <Filters filter={filter} onChange={setFilter} />
      {activity.isError && !activity.data && <ErrorMessage error={activity.error} />}
      {!activity.data && !activity.isError && (
        <p className="hist-empty" aria-busy="true">
          Loading the activity…
        </p>
      )}
      {activity.data && rows.length === 0 && (
        <EmptyState title="No activity" compact icon="history">
          {filter.actor.length + filter.operation.length > 0
            ? 'Nothing matches these filters. Clear them to see everything.'
            : 'No finding of this PR has changed yet, and no review has run.'}
        </EmptyState>
      )}
      {rows.length > 0 && (
        <ol className="hist-events hist-activity-list" aria-label="Activity">
          {rows.map((row) => {
            if (row.type === 'note') {
              return (
                <li
                  key={row.note.id}
                  className="hist-event"
                  data-annotation={row.note.id}
                  data-kind={row.note.kind}
                  tabIndex={-1}
                >
                  <NoteEvent note={row.note} />
                </li>
              )
            }
            const { item, index: i } = row
            return item.type === 'EVENT' && item.event ? (
              <li
                key={item.event.id}
                className="hist-event"
                data-event-id={item.event.id}
                data-operation={item.event.operation}
                data-actor={item.event.actor.kind}
                tabIndex={-1}
              >
                <EventBody
                  event={item.event}
                  showActor
                  onGoToEvent={goTo}
                  revertedBy={reverted.get(item.event.id)}
                  findingLink={
                    <button
                      type="button"
                      className="hist-link hist-finding"
                      onClick={() => setOpened(item.event!.finding)}
                    >
                      {findingName(item.event, byKey.get(item.event.finding))}
                    </button>
                  }
                />
              </li>
            ) : item.run ? (
              <li key={`run-${item.run.job ?? item.at}-${i}`} className="hist-event" data-run>
                <RunRow run={item.run} />
              </li>
            ) : null
          })}
        </ol>
      )}
      {activity.hasNextPage && (
        <div className="hist-more">
          <Button
            size="sm"
            onClick={() => void activity.fetchNextPage()}
            disabled={activity.isFetchingNextPage}
          >
            {activity.isFetchingNextPage ? 'Loading older activity…' : 'Load older'}
          </Button>
        </div>
      )}
      {activity.isFetchNextPageError && <ErrorMessage error={activity.error} />}
    </div>
  )
}

export interface ActivityTabOptions extends ActivityPanelProps {
  /** The workspace's shortcut scope: `6` shows the tab. */
  scope: string
  /** Shows the Activity tab (the workspace selects it, opening the right pane if it is collapsed). */
  onShow: () => void
}

/**
 * The right pane's Activity tab for the workspace, and its `6` shortcut. The workspace puts the tab in its list and
 * selects it by id.
 */
export function useActivityTab({ scope, onShow, ...panel }: ActivityTabOptions): TabItem {
  useShortcut('6', onShow, { scope, description: 'Right pane: Activity' })
  return {
    id: ACTIVITY_TAB,
    label: 'Activity',
    content: <ActivityPanel {...panel} />,
  }
}
