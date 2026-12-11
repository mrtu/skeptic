import { Link, useParams } from '@tanstack/react-router'
import { useState, type ReactNode } from 'react'
import {
  Badge,
  EmptyState,
  formatCost,
  Icon,
  JobStatusBadge,
  RelativeTime,
  Sha,
  Tooltip,
  useGithubUrl,
} from '../../ui'
import { useJob, useReviewSettings, type JobDetail, type JobEvent } from './api'
import { CanaryResultsPanel, useCanary } from './CanaryResultsPanel'
import {
  formatCount,
  formatTokens,
  jobTypeIcon,
  jobTypeLabel,
  jobTypeMeaning,
  modelAndEffort,
} from './format'
import { JobActions, JobEnding } from './JobActions'
import { JobDuration } from './JobDuration'
import './jobs.css'
import { LiveTrace } from './LiveTrace'
import { PermissionDenialsPanel } from './PermissionDenialsPanel'
import { ReplayMissesPanel, useReplayMisses } from './ReplayMissesPanel'
import { StageTimeline } from './StageTimeline'
import { TraceViewer } from './TraceViewer'
import { buildTrace } from './trace'
import { useJobEvents } from './useJobEvents'

const AI_JOBS: readonly JobDetail['type'][] = ['REVIEW', 'ASK', 'VERIFY', 'ANALYSE']

export function JobDetailScreen() {
  // Not strict: the page is the same wherever the route tree nests it
  const { id } = useParams({ strict: false }) as { id?: string }
  return id ? <JobDetailView id={id} /> : null
}

/**
 * A job (UX §1.1 Jobs, P6): one header line, its figures, the context it ran with, how it ended, a timeline of its
 * stages, the live trace, then denials, canary and replay misses as sections with counts. Job, trace and outcome
 * text is untrusted: text nodes only.
 */
export function JobDetailView({ id }: { id: string }) {
  const job = useJob(id)
  const active =
    job.data !== undefined && job.data !== null && ['QUEUED', 'RUNNING'].includes(job.data.status)
  const events = useJobEvents(id, job.data?.recentEvents, active)
  const settings = useReviewSettings()

  if (job.isLoading) return <p className="sk-loading">Loading the job...</p>
  if (job.isError) return <p role="alert">{job.error.message}</p>
  if (!job.data) {
    return (
      <EmptyState icon="question" title="No such job" action={<Link to="/jobs">All jobs</Link>}>
        The app has no job {id}. It may have expired.
      </EmptyState>
    )
  }
  const data = job.data
  const context = typeof data.params?.context === 'string' ? data.params.context : undefined
  const ai = AI_JOBS.includes(data.type) || data.model !== undefined

  return (
    <div className="sk-job">
      <JobHeader job={data} />
      <JobFacts job={data} ai={ai} />
      {context && (
        <section className="sk-job-section" aria-label="Context for this review">
          <h2 className="sk-section-title">Context for this review</h2>
          <blockquote className="sk-history-context">{context}</blockquote>
        </section>
      )}
      <JobEnding
        error={data.error}
        outcome={data.outcome}
        status={data.status}
        priority={data.priority}
      />
      {data.stages.length > 0 && (
        <section className="sk-job-section" aria-label="Stage timeline">
          <h2 className="sk-section-title">Stages</h2>
          <StageTimeline stages={data.stages} />
        </section>
      )}
      <section className="sk-job-section">
        <h2 className="sk-section-title">{ai ? 'Agent' : 'Events'}</h2>
        <LiveTrace
          job={data}
          events={events}
          budgetUsd={data.type === 'REVIEW' ? settings.budgetUsd : undefined}
        />
      </section>
      <JobSections job={data} events={events} />
    </div>
  )
}

function JobHeader({ job }: { job: JobDetail }) {
  return (
    <div className="sk-job-head">
      <nav aria-label="Breadcrumb" className="sk-crumbs">
        <Link to="/jobs">Jobs</Link>
        <Icon name="chevron-right" size={12} />
      </nav>
      <h1 className="sk-page-title sk-job-title">
        <Tooltip content={jobTypeMeaning(job.type)}>
          <span className="sk-job-type" tabIndex={0}>
            <Icon name={jobTypeIcon(job.type)} size={16} />
          </span>
        </Tooltip>
        <span>{jobTypeLabel(job.type)}</span>
        {job.pr !== undefined && (
          <Link to="/prs/$number" params={{ number: String(job.pr) }} className="sk-num">
            #{job.pr}
          </Link>
        )}
      </h1>
      <JobStatusBadge status={job.status} />
      <code className="sk-job-full-id" aria-label={`Job ${job.id}`}>
        {job.id}
      </code>
      <span className="sk-header-spacer" />
      <JobActions job={job} />
    </div>
  )
}

function Fact({
  label,
  tooltip,
  children,
}: {
  label: string
  tooltip: string
  children: ReactNode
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

/**
 * The job's own figures. The agent's header shows model, turns, tokens, cost and elapsed time for an AI job, so
 * they are not repeated here.
 */
function JobFacts({ job, ai }: { job: JobDetail; ai: boolean }) {
  const githubUrl = useGithubUrl()
  const model = ai ? undefined : modelAndEffort(job.model, job.effort)
  return (
    <dl className="sk-job-facts">
      {model && (
        <Fact label="Model" tooltip="The model and effort of the run">
          {model}
        </Fact>
      )}
      {!ai && job.turns !== undefined && (
        <Fact label="Turns" tooltip="Agent turns">
          <span className="sk-num">{job.turns}</span>
        </Fact>
      )}
      {!ai && job.tokens !== undefined && (
        <Fact label="Tokens" tooltip={`${formatCount(job.tokens)} tokens in and out`}>
          <span className="sk-num">{formatTokens(job.tokens)}</span>
        </Fact>
      )}
      {!ai && (
        <Fact label="Cost" tooltip="What the job cost">
          <span className="sk-num">
            {job.costUsd !== undefined ? formatCost(job.costUsd) : 'none'}
          </span>
        </Fact>
      )}
      {!(ai && !job.finishedAt) && (
        <Fact
          label="Duration"
          tooltip={
            job.runMs !== undefined
              ? 'Run time, the Mac awake. Its own tooltip has the wall time'
              : job.finishedAt
                ? 'From start to end'
                : 'So far'
          }
        >
          <JobDuration job={job} now={Date.now()} />
        </Fact>
      )}
      <Fact
        label={job.startedAt ? 'Started' : 'Queued'}
        tooltip="When the job started, or was queued"
      >
        <RelativeTime date={job.startedAt ?? job.createdAt} />
      </Fact>
      {job.head && (
        <Fact label="Head" tooltip="The commit the job worked on">
          <Sha sha={job.head} githubUrl={githubUrl} />
        </Fact>
      )}
      {job.attempt > 1 && (
        <Fact label="Attempt" tooltip="Resumed jobs run again in the same directory">
          <span className="sk-num">{job.attempt}</span>
        </Fact>
      )}
      {(job.cliVersion || job.skillVersion) && (
        <Fact label="Versions" tooltip="The claude CLI and /code-review skill the run used">
          <span className="sk-muted">
            {[
              job.cliVersion && `claude ${job.cliVersion}`,
              job.skillVersion && `skill ${job.skillVersion}`,
            ]
              .filter(Boolean)
              .join(' · ')}
          </span>
        </Fact>
      )}
    </dl>
  )
}

function Section({
  title,
  count,
  tone,
  open: initiallyOpen = false,
  children,
}: {
  title: string
  count?: number | string
  tone?: 'danger'
  open?: boolean
  children: ReactNode
}) {
  const [open, setOpen] = useState(initiallyOpen)
  return (
    <details
      className="sk-job-details"
      open={open}
      onToggle={(e) => setOpen((e.currentTarget as HTMLDetailsElement).open)}
    >
      <summary>
        <Icon name="chevron-right" size={12} className="sk-details-chevron" />
        <span className="sk-details-title">{title}</span>
        {count !== undefined &&
          (tone ? <Badge tone={tone}>{count}</Badge> : <span className="sk-counter">{count}</span>)}
      </summary>
      {open && <div className="sk-details-body">{children}</div>}
    </details>
  )
}

/**
 * The calls the sandbox refused: the app's list when it sends one, else the run's own steps that ended DENIED, so the
 * count is right against an app that sends none (wave UXb review, U7-5).
 */
export function deniedCalls(
  job: Pick<JobDetail, 'permissionDenials'>,
  events: readonly JobEvent[],
): NonNullable<JobDetail['permissionDenials']> {
  if (job.permissionDenials) return job.permissionDenials
  return buildTrace(events)
    .rows.filter((row) => row.outcome === 'DENIED')
    .map((row) => ({
      ...(row.tool ? { tool: row.tool } : {}),
      ...(row.target ? { input: row.target } : {}),
    }))
}

function JobSections({ job, events }: { job: JobDetail; events: readonly JobEvent[] }) {
  const denials = deniedCalls(job, events)
  const canary = useCanary(job.id)
  const misses = useReplayMisses(job.id)
  const missCount = misses.data ? misses.data.misses.length + misses.data.repeats.length : undefined
  const flagged = denials.some((d) => d.flagged)
  return (
    <div className="sk-job-sections">
      <Section
        title="Permission denials"
        count={denials.length}
        tone={flagged ? 'danger' : undefined}
      >
        <PermissionDenialsPanel denials={denials} />
      </Section>
      <Section
        title="Canary"
        count={canary.data ? canary.data.attempts.length : undefined}
        tone={canary.data?.verdict === 'fail' ? 'danger' : undefined}
      >
        <CanaryResultsPanel jobId={job.id} />
      </Section>
      <Section title="Replay misses" count={missCount}>
        <ReplayMissesPanel jobId={job.id} />
      </Section>
      <Section title="Raw trace">
        <TraceViewer jobId={job.id} />
      </Section>
    </div>
  )
}
