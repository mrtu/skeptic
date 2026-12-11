import { useState } from 'react'
import { Icon, Tooltip } from '../../ui'
import type { Job } from './api'
import { durationTooltip, formatDuration, jobTime, sleptNote } from './format'

/**
 * When the page received `value`, by `now`: a running job's `runMs` is the app's figure at that moment, so a live
 * counter adds the time since. A new value restarts it.
 */
export function useReceivedAt(value: unknown, now: () => number): number {
  const [seen, setSeen] = useState(() => ({ value, at: now() }))
  if (!Object.is(seen.value, value)) {
    const next = { value, at: now() }
    setSeen(next)
    return next.at
  }
  return seen.at
}

export interface JobDurationProps {
  job: Pick<Job, 'startedAt' | 'finishedAt' | 'runMs' | 'sleptMs'>
  now: number
  /** Time since the page received a running job's `runMs`. */
  sinceMs?: number
}

/**
 * A job's duration (JOB-2): its run time, the Mac awake, with the wall time in the tooltip, and "paused while the
 * Mac slept for 47 min" when it slept. A job from before JOB-2 shows its wall time, as before.
 */
export function JobDuration({ job, now, sinceMs }: JobDurationProps) {
  const time = jobTime(job, now, sinceMs)
  if (Number.isNaN(time.ms)) return <span className="sk-muted">-</span>
  const slept = sleptNote(time.sleptMs)
  return (
    <span className="sk-job-duration">
      <Tooltip content={durationTooltip(time, job.finishedAt !== undefined)}>
        <span tabIndex={0} className="sk-num" data-testid="job-duration">
          {formatDuration(time.ms)}
        </span>
      </Tooltip>
      {slept && (
        <span className="sk-job-slept">
          <Icon name="moon" size={12} />
          <span>{slept}</span>
        </span>
      )}
    </span>
  )
}
