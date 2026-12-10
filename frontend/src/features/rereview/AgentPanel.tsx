import { Link } from '@tanstack/react-router'
import { Button, EmptyState, JobStatusBadge, RelativeTime } from '../../ui'
import { LiveTrace } from '../jobs'
import { useReviewSettings, type JobEvent } from '../jobs/api'
import type { JobDetail } from './api'

export interface AgentPanelProps {
  pr: number
  /** The running review or carry forward, else the last review's job. */
  job?: JobDetail | null
  events: readonly JobEvent[]
  live: boolean
  loading: boolean
  /** Starts a review, from the empty state. */
  onReview?: () => void
}

const TYPE_WORDS: Partial<Record<JobDetail['type'], string>> = {
  REVIEW: 'Review',
  CARRY_FORWARD: 'Carry forward',
}

/** The user's context, from the job's params: their own text, shown as text. */
function contextOf(job: JobDetail): string | undefined {
  const value = job.params?.context
  return typeof value === 'string' && value.trim() !== '' ? value : undefined
}

/**
 * The Agent tab (UX §4, P4): the running review's trace, live over the job's stream, or the last review's when none
 * runs, with a link to its job page. A submitted finding links to it in the Findings tab (`LiveTrace`).
 */
export function AgentPanel({ pr, job, events, live, loading, onReview }: AgentPanelProps) {
  const settings = useReviewSettings()
  if (loading) return <p className="rr-note rr-pad">Loading the agent&apos;s run...</p>
  if (!job) {
    return (
      <EmptyState
        compact
        icon="hourglass"
        title="No agent run yet"
        action={
          onReview && (
            <Button size="sm" variant="primary" icon="play" onClick={onReview}>
              Review
            </Button>
          )
        }
      >
        {`A review runs /code-review ${pr} in a sandbox. Its steps show here live.`}
      </EmptyState>
    )
  }
  const context = contextOf(job)
  return (
    <div className="rr-agent">
      <div className="rr-agent-head">
        <span className="rr-agent-title">
          {live ? 'Running' : 'Last run'}: {TYPE_WORDS[job.type] ?? job.type}
        </span>
        <JobStatusBadge status={job.status} />
        {!live && (job.finishedAt ?? job.createdAt) && (
          <RelativeTime date={job.finishedAt ?? job.createdAt} />
        )}
        <span className="rr-spacer" />
        <Link to="/jobs/$id" params={{ id: job.id }} className="rr-agent-link">
          Job page
        </Link>
      </div>
      {context && (
        <blockquote className="rr-context" aria-label="Context for this review">
          {context}
        </blockquote>
      )}
      <LiveTrace
        job={job}
        events={events}
        budgetUsd={job.type === 'REVIEW' ? settings.budgetUsd : undefined}
        className="rr-trace"
      />
    </div>
  )
}
