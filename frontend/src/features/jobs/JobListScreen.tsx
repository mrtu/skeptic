import { Link } from '@tanstack/react-router'
import { useId, useState } from 'react'
import {
  EmptyState,
  formatCost,
  Icon,
  JobStatusBadge,
  jobStatusLabel,
  RelativeTime,
  Tooltip,
} from '../../ui'
import { useJobs, type Job, type JobStatus, type JobType } from './api'
import {
  formatCount,
  formatTokens,
  JOB_TYPES,
  jobTypeIcon,
  jobTypeLabel,
  jobTypeMeaning,
  modelAndEffort,
} from './format'
import { JobDuration } from './JobDuration'
import './jobs.css'
import { pausedReason } from './labels'

const STATUSES: readonly JobStatus[] = [
  'QUEUED',
  'RUNNING',
  'SUCCEEDED',
  'NEEDS_ATTENTION',
  'FAILED',
  'BUDGET_EXCEEDED',
  'INTERRUPTED',
  'CANCELLED',
  'ABORTED',
]

export interface JobFilters {
  status?: JobStatus
  type?: JobType
}

/** The filters in a URL's search, unknown values dropped. */
export function parseJobFilters(search: Record<string, unknown>): JobFilters {
  const filters: JobFilters = {}
  if (STATUSES.includes(search.status as JobStatus)) filters.status = search.status as JobStatus
  if (JOB_TYPES.includes(search.type as JobType)) filters.type = search.type as JobType
  return filters
}

export interface JobListScreenProps {
  filters?: JobFilters
  onFiltersChange?: (filters: JobFilters) => void
}

/**
 * Every job, newest first (UX §1.1 Jobs, P6): type, PR, status, model and effort, turns, tokens, cost, duration and
 * start, each explained in a tooltip, filtered by status and type.
 */
export function JobListScreen({ filters: controlled, onFiltersChange }: JobListScreenProps = {}) {
  const [own, setOwn] = useState<JobFilters>({})
  // The URL may hold anything: unknown values are dropped
  const filters = controlled ? parseJobFilters({ ...controlled }) : own
  const jobs = useJobs(filters.status)
  const ids = { status: useId(), type: useId() }
  const shown = (jobs.data ?? []).filter((j) => !filters.type || j.type === filters.type)

  const change = (next: JobFilters) => {
    const clean: JobFilters = {}
    if (next.status) clean.status = next.status
    if (next.type) clean.type = next.type
    if (controlled === undefined) setOwn(clean)
    onFiltersChange?.(clean)
  }

  return (
    <div className="sk-jobs">
      <div className="sk-page-head">
        <h1 className="sk-page-title">Jobs</h1>
        <div className="sk-filters" role="group" aria-label="Filter jobs">
          <label htmlFor={ids.status} className="sk-filter-label">
            Status
          </label>
          <select
            id={ids.status}
            value={filters.status ?? ''}
            onChange={(e) =>
              change({ ...filters, status: (e.target.value || undefined) as JobStatus })
            }
          >
            <option value="">Any</option>
            {STATUSES.map((s) => (
              <option key={s} value={s}>
                {jobStatusLabel(s)}
              </option>
            ))}
          </select>
          <label htmlFor={ids.type} className="sk-filter-label">
            Type
          </label>
          <select
            id={ids.type}
            value={filters.type ?? ''}
            onChange={(e) => change({ ...filters, type: (e.target.value || undefined) as JobType })}
          >
            <option value="">Any</option>
            {JOB_TYPES.map((t) => (
              <option key={t} value={t}>
                {jobTypeLabel(t)}
              </option>
            ))}
          </select>
        </div>
      </div>
      {jobs.isLoading ? (
        <p className="sk-loading">Loading the jobs...</p>
      ) : jobs.isError ? (
        <p role="alert" className="sk-form-error">
          {jobs.error.message}
        </p>
      ) : shown.length === 0 ? (
        <EmptyState
          icon="history"
          title={filters.status || filters.type ? 'No jobs match' : 'No jobs yet'}
        >
          {filters.status || filters.type
            ? 'No job has this status and type. Clear a filter to see more.'
            : 'Jobs appear here when you start a review, sync a PR or export edits.'}
        </EmptyState>
      ) : (
        <JobTable jobs={shown} />
      )}
    </div>
  )
}

function Th({ label, tooltip, numeric }: { label: string; tooltip: string; numeric?: boolean }) {
  return (
    <th scope="col" className={numeric ? 'sk-col-num' : undefined}>
      <Tooltip content={tooltip}>
        <span tabIndex={0} className="sk-th-help">
          {label}
        </span>
      </Tooltip>
    </th>
  )
}

function Cell({
  value,
  tooltip,
  numeric = true,
}: {
  value: string | undefined
  tooltip?: string
  numeric?: boolean
}) {
  if (value === undefined) {
    return (
      <td className={numeric ? 'sk-col-num' : undefined}>
        <span className="sk-muted">-</span>
      </td>
    )
  }
  return (
    <td className={numeric ? 'sk-col-num sk-num' : undefined}>
      {tooltip ? (
        <Tooltip content={tooltip}>
          <span tabIndex={0}>{value}</span>
        </Tooltip>
      ) : (
        value
      )}
    </td>
  )
}

function JobTable({ jobs }: { jobs: readonly Job[] }) {
  const now = Date.now()
  return (
    <div className="sk-table-wrap">
      <table className="sk-table sk-jobs-table">
        <thead>
          <tr>
            <Th
              label="Job"
              tooltip="The job's type and id. Open it for its stages, trace and outcome"
            />
            <Th label="PR" tooltip="The PR the job works on" />
            <Th label="Status" tooltip="Where the job is: queued, running, or how it ended" />
            <Th label="Model" tooltip="The model and effort of an AI job" />
            <Th label="Turns" tooltip="Agent turns so far" numeric />
            <Th label="Tokens" tooltip="Tokens in and out so far" numeric />
            <Th label="Cost" tooltip="What the job cost, or has cost so far" numeric />
            <Th
              label="Duration"
              tooltip="Run time, the Mac awake, from start to end or so far. The wall time is in its tooltip"
              numeric
            />
            <Th label="Started" tooltip="When the job started, or was queued if it has not" />
          </tr>
        </thead>
        <tbody>
          {jobs.map((job) => {
            const paused = job.status === 'INTERRUPTED' ? pausedReason(job.error) : undefined
            const model = modelAndEffort(job.model, job.effort)
            return (
              <tr key={job.id} className="sk-job-row" data-status={job.status}>
                <td>
                  <span className="sk-job-cell">
                    <Tooltip content={jobTypeMeaning(job.type)}>
                      <span className="sk-job-type" tabIndex={0}>
                        <Icon name={jobTypeIcon(job.type)} size={14} />
                      </span>
                    </Tooltip>
                    <Link to="/jobs/$id" params={{ id: job.id }} className="sk-job-link">
                      {jobTypeLabel(job.type)}
                    </Link>
                    <Tooltip content={`Job ${job.id}`}>
                      <code className="sk-job-id" tabIndex={0}>
                        {job.id.slice(-8)}
                      </code>
                    </Tooltip>
                  </span>
                </td>
                <td>
                  {job.pr !== undefined ? (
                    <Link to="/prs/$number" params={{ number: String(job.pr) }} className="sk-num">
                      #{job.pr}
                    </Link>
                  ) : (
                    <span className="sk-muted">-</span>
                  )}
                </td>
                <td>
                  <JobStatusBadge
                    status={job.status}
                    tooltip={job.error ? `${jobStatusLabel(job.status)}: ${job.error}` : undefined}
                  />
                  {paused && <span className="sk-job-paused">{paused}</span>}
                </td>
                <Cell value={model} numeric={false} />
                <Cell value={job.turns !== undefined ? String(job.turns) : undefined} />
                <Cell
                  value={job.tokens !== undefined ? formatTokens(job.tokens) : undefined}
                  tooltip={
                    job.tokens !== undefined ? `${formatCount(job.tokens)} tokens` : undefined
                  }
                />
                <Cell
                  value={job.costUsd !== undefined ? formatCost(job.costUsd) : undefined}
                  tooltip={
                    job.costUsd !== undefined
                      ? job.status === 'RUNNING'
                        ? 'So far: the job is still running'
                        : `$${job.costUsd.toFixed(4)}`
                      : undefined
                  }
                />
                <td className="sk-col-num">
                  <JobDuration job={job} now={now} />
                </td>
                <td>
                  <RelativeTime date={job.startedAt ?? job.createdAt} />
                </td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}
