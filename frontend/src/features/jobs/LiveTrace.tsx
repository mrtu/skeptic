import './jobs.css'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import {
  Badge,
  Button,
  EmptyState,
  formatCost,
  Icon,
  SkepticMark,
  Tooltip,
  type IconName,
} from '../../ui'
import type { Job, JobEvent } from './api'
import { formatCount, formatTokens, modelAndEffort } from './format'
import { JobDuration, useReceivedAt } from './JobDuration'
import { eventLabel } from './labels'
import { buildTrace, toolName, type Outcome, type TraceCounters, type TraceRow } from './trace'
import { loadStepDetail, STEP_DETAIL_BYTES, type Capped } from './traceSlice'

export interface LiveTraceProps {
  /** The job whose run is shown. Its status says whether the run is live. */
  job: Job
  /** Its events, in sequence order, one per sequence (`useJobEvents`). */
  events: readonly JobEvent[]
  /** The job's cost budget, shown beside the cost when known. */
  budgetUsd?: number
  /** For tests: the clock the elapsed time reads. */
  now?: () => number
  className?: string
}

const LIVE: readonly Job['status'][] = ['QUEUED', 'RUNNING']

/** Within this many pixels of the end, the list counts as followed. */
const FOLLOW_SLACK = 24

/**
 * What the agent is doing (UX §4, P4): header counters, then its steps, newest last, following the end unless
 * the user scrolls up. A step opens its full input and result, read from the trace. Built from the job's events
 * alone, so it works live and for a finished job. Every string from the run is untrusted and is a text node.
 */
export function LiveTrace({ job, events, budgetUsd, now = Date.now, className }: LiveTraceProps) {
  const live = LIVE.includes(job.status)
  const { rows, counters } = useMemo(() => buildTrace(events), [events])
  const firstSequence = events[0]?.sequence
  const truncated = firstSequence !== undefined && firstSequence > 1

  return (
    <section
      className={['sk-trace', className].filter(Boolean).join(' ')}
      aria-label="Agent trace"
      data-live={live || undefined}
    >
      <TraceHeader job={job} counters={counters} live={live} budgetUsd={budgetUsd} now={now} />
      {truncated && (
        <p className="sk-trace-note">
          Showing the latest {rows.length} steps. Earlier ones are in the raw trace.
        </p>
      )}
      <StepList job={job} rows={rows} live={live} />
    </section>
  )
}

function useTicker(active: boolean, now: () => number): number {
  const [time, setTime] = useState(now)
  useEffect(() => {
    if (!active) return
    const timer = window.setInterval(() => setTime(now()), 1000)
    return () => window.clearInterval(timer)
  }, [active, now])
  return active ? time : now()
}

function Stat({
  label,
  tooltip,
  children,
}: {
  label: string
  tooltip: string
  children: React.ReactNode
}) {
  return (
    <div className="sk-stat">
      <Tooltip content={tooltip}>
        <dt tabIndex={0}>{label}</dt>
      </Tooltip>
      <dd>{children}</dd>
    </div>
  )
}

function TraceHeader({
  job,
  counters,
  live,
  budgetUsd,
  now,
}: {
  job: Job
  counters: TraceCounters
  live: boolean
  budgetUsd?: number
  now: () => number
}) {
  const time = useTicker(live && job.startedAt !== undefined, now)
  const finished = !live || counters.finished
  // A finished job's own figures are final and cover events the page no longer holds
  const turns = Math.max(counters.turns, job.turns ?? 0)
  const finalCost = !live && job.costUsd !== undefined ? job.costUsd : undefined
  const cost = finalCost ?? counters.costUsd
  const estimated = finalCost === undefined && counters.estimated && cost !== undefined
  const tokensIn = counters.tokensIn
  const tokensOut = counters.tokensOut
  const tokensTotal =
    tokensIn !== undefined || tokensOut !== undefined
      ? (tokensIn ?? 0) + (tokensOut ?? 0)
      : job.tokens
  // A running job's run time is the app's figure when the page received it, plus the time since (JOB-2)
  const receivedAt = useReceivedAt(job.runMs, now)
  const { findings, hints, dispositions } = counters.submissions
  const model = modelAndEffort(job.model, job.effort)

  return (
    <dl className="sk-trace-stats">
      {model && (
        <Stat label="Model" tooltip="The model and effort the agent runs with">
          {model}
        </Stat>
      )}
      <Stat label="Turns" tooltip="Agent turns: one model reply and the tools it called">
        <span className="sk-num">{turns}</span>
      </Stat>
      <Stat label="Tool calls" tooltip="Tools the agent called, submissions included">
        <span className="sk-num">{counters.toolCalls}</span>
      </Stat>
      <Stat label="Files read" tooltip="Distinct files the agent read">
        <span className="sk-num">{counters.filesRead}</span>
      </Stat>
      <Stat
        label="Submitted"
        tooltip="What the agent submitted to Skeptic: findings, hints and dispositions of earlier findings"
      >
        <span className="sk-trace-submitted">
          <SkepticMark size={12} tooltip={false} />
          <span className="sk-num">
            {findings} {findings === 1 ? 'finding' : 'findings'} · {hints}{' '}
            {hints === 1 ? 'hint' : 'hints'} · {dispositions}{' '}
            {dispositions === 1 ? 'disposition' : 'dispositions'}
          </span>
        </span>
      </Stat>
      <Stat
        label="Tokens"
        tooltip={
          tokensIn !== undefined
            ? `${formatCount(tokensIn)} in, cache reads and writes included, ${formatCount(tokensOut ?? 0)} out`
            : 'Tokens in and out'
        }
      >
        {tokensIn !== undefined ? (
          <span className="sk-num">
            {formatTokens(tokensIn)} in · {formatTokens(tokensOut ?? 0)} out
          </span>
        ) : tokensTotal !== undefined ? (
          <span className="sk-num">{formatTokens(tokensTotal)}</span>
        ) : (
          '-'
        )}
      </Stat>
      <Stat
        label="Cost"
        tooltip={
          estimated
            ? 'Estimated from the token usage and a price table, until the run reports its real cost'
            : 'The cost the run reported'
        }
      >
        <span className="sk-num" data-testid="trace-cost">
          {cost !== undefined ? formatCost(cost) : '-'}
          {estimated && <span className="sk-trace-est"> est.</span>}
          {budgetUsd !== undefined && (
            <span className="sk-trace-budget"> of {formatCost(budgetUsd)}</span>
          )}
        </span>
      </Stat>
      <Stat
        label="Elapsed"
        tooltip={
          job.runMs !== undefined
            ? 'Run time: how long the run has taken, the Mac awake. Its own tooltip has the wall time'
            : finished
              ? 'How long the run took'
              : 'Time since the job started'
        }
      >
        <JobDuration job={job} now={time} sinceMs={live ? time - receivedAt : 0} />
      </Stat>
    </dl>
  )
}

const TOOL_ICONS: Record<string, IconName> = {
  Read: 'file',
  Edit: 'pencil',
  Write: 'pencil',
  MultiEdit: 'pencil',
  Grep: 'search',
  Glob: 'search',
  Bash: 'terminal',
  Skill: 'light-bulb',
  Task: 'iterations',
  Agent: 'iterations',
  TodoWrite: 'list',
  WebFetch: 'link-external',
}

function rowIcon(row: TraceRow): IconName {
  switch (row.kind) {
    case 'TEXT':
      return 'comment'
    case 'RESULT':
      return 'check-circle'
    case 'EVENT':
      return 'dot'
    default:
      return TOOL_ICONS[row.tool ?? ''] ?? 'tools'
  }
}

function rowLabel(row: TraceRow): string {
  switch (row.kind) {
    case 'TEXT':
      return 'Text'
    case 'RESULT':
      return 'Result'
    case 'EVENT':
      return eventLabel(row.eventType ?? 'event')
    default:
      return toolName(row.tool)
  }
}

// A tool that worked is the usual case and stays quiet: colour only for errors and denials
const OUTCOMES: Record<Outcome, { label: string; tone: 'neutral' | 'danger' | 'severe' }> = {
  OK: { label: 'ok', tone: 'neutral' },
  ERROR: { label: 'error', tone: 'danger' },
  DENIED: { label: 'denied', tone: 'severe' },
}

function OutcomeBadge({ outcome, pending }: { outcome?: Outcome; pending: boolean }) {
  if (!outcome) {
    return pending ? (
      <Badge glyph="ring" tone="accent" appearance="plain" tooltip="Waiting for the tool’s result">
        running
      </Badge>
    ) : null
  }
  const look = OUTCOMES[outcome]
  return (
    <Badge
      tone={look.tone}
      appearance="plain"
      tooltip={
        outcome === 'DENIED'
          ? 'The sandbox refused this call'
          : outcome === 'ERROR'
            ? 'The tool reported an error'
            : 'The tool succeeded'
      }
    >
      {look.label}
    </Badge>
  )
}

function StepList({ job, rows, live }: { job: Job; rows: TraceRow[]; live: boolean }) {
  const list = useRef<HTMLOListElement>(null)
  const [following, setFollowing] = useState(true)
  const [seen, setSeen] = useState(rows.length)
  const [open, setOpen] = useState<string | undefined>(undefined)

  useLayoutEffect(() => {
    const node = list.current
    if (!node || !following) return
    node.scrollTop = node.scrollHeight
  }, [rows.length, following])

  const onScroll = () => {
    const node = list.current
    if (!node) return
    const atEnd = node.scrollHeight - node.scrollTop - node.clientHeight <= FOLLOW_SLACK
    setFollowing(atEnd)
    if (atEnd) setSeen(rows.length)
  }

  const jump = () => {
    const node = list.current
    if (node) node.scrollTop = node.scrollHeight
    setFollowing(true)
    setSeen(rows.length)
  }

  if (rows.length === 0) {
    return (
      <EmptyState compact icon="hourglass" title={live ? 'Waiting for the agent' : 'No steps'}>
        {live
          ? 'Steps appear here as the agent reads, searches and submits.'
          : 'This job recorded no agent steps. The raw trace below has whatever it wrote.'}
      </EmptyState>
    )
  }

  const unseen = following ? 0 : Math.max(0, rows.length - seen)

  return (
    <div className="sk-trace-body">
      <ol
        ref={list}
        className="sk-trace-steps"
        onScroll={onScroll}
        aria-label="Steps"
        aria-live={live ? 'polite' : undefined}
        aria-relevant="additions"
      >
        {rows.map((row) => (
          <StepItem
            key={row.id}
            job={job}
            row={row}
            live={live}
            open={open === row.id}
            onToggle={() => setOpen((current) => (current === row.id ? undefined : row.id))}
          />
        ))}
      </ol>
      {!following && (
        <div className="sk-trace-jump">
          <Button size="sm" variant="primary" icon="arrow-right" onClick={jump}>
            {unseen > 0 ? `Jump to latest (${unseen} new)` : 'Jump to latest'}
          </Button>
        </div>
      )}
    </div>
  )
}

function StepItem({
  job,
  row,
  live,
  open,
  onToggle,
}: {
  job: Job
  row: TraceRow
  live: boolean
  open: boolean
  onToggle: () => void
}) {
  const expandable = row.kind !== 'EVENT' && row.kind !== 'RESULT'
  const label = rowLabel(row)
  const submission = row.kind === 'SUBMISSION'
  const content = (
    <>
      <span
        className="sk-trace-turn sk-num"
        aria-label={row.turn !== undefined ? `Turn ${row.turn}` : undefined}
      >
        {row.turn !== undefined && row.kind !== 'EVENT' ? row.turn : ''}
      </span>
      {submission ? (
        <SkepticMark size={14} tooltip={false} className="sk-trace-icon" />
      ) : (
        <Icon name={rowIcon(row)} size={14} className="sk-trace-icon" />
      )}
      <span className="sk-trace-tool">{label}</span>
      <span className="sk-trace-target">{row.target ?? ''}</span>
    </>
  )
  return (
    <li className="sk-trace-step" data-kind={row.kind} data-outcome={row.outcome}>
      <div className="sk-trace-line">
        {expandable ? (
          <button type="button" className="sk-trace-toggle" aria-expanded={open} onClick={onToggle}>
            {content}
          </button>
        ) : (
          <div className="sk-trace-toggle sk-trace-static">{content}</div>
        )}
        {submission && row.findingId && job.pr !== undefined && (
          <Link
            to="/prs/$number"
            params={{ number: String(job.pr) }}
            search={{ finding: row.findingId } as never}
            className="sk-trace-finding"
          >
            {row.findingId}
          </Link>
        )}
        {(row.kind === 'TOOL' || row.kind === 'SUBMISSION') && (
          <OutcomeBadge outcome={row.outcome} pending={live} />
        )}
      </div>
      {open && <StepDetailView job={job.id} row={row} />}
    </li>
  )
}

function DetailBlock({ title, value }: { title: string; value: Capped }) {
  return (
    <div className="sk-trace-detail-block">
      <h4>{title}</h4>
      <pre className="sk-trace-pre">{value.text}</pre>
      {value.cut && (
        <p className="sk-trace-note">
          Cut at {STEP_DETAIL_BYTES / 1024} KB. The raw trace has the rest.
        </p>
      )}
    </div>
  )
}

function StepDetailView({ job, row }: { job: string; row: TraceRow }) {
  const detail = useQuery({
    queryKey: ['trace-step', job, row.id, row.traceOffset, row.resultOffset],
    queryFn: () => loadStepDetail(job, row),
    staleTime: Infinity,
  })
  if (detail.isLoading) return <p className="sk-trace-detail sk-trace-note">Reading the trace...</p>
  const data = detail.data
  const empty = !data || (!data.input && !data.result && !data.text)
  return (
    <div className="sk-trace-detail">
      {row.kind === 'TEXT' && !data?.text && row.target && (
        <DetailBlock title="Text" value={{ text: row.target, cut: false }} />
      )}
      {data?.text && <DetailBlock title="Text" value={data.text} />}
      {data?.input && <DetailBlock title="Input" value={data.input} />}
      {data?.result && <DetailBlock title="Result" value={data.result} />}
      {empty && row.kind !== 'TEXT' && (
        <p className="sk-trace-note">This step is not in the trace the app serves.</p>
      )}
    </div>
  )
}
