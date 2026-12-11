import { describe, expect, it } from 'vitest'
import { durationTooltip, formatSlept, jobTime, sleptNote } from './format'

const MINUTE = 60_000
const START = '2026-12-10T03:25:00Z'
const END = '2026-12-10T04:30:00Z'
const NOW = Date.parse('2026-12-10T05:00:00Z')

describe('run time and sleep (JOB-2)', () => {
  it('says how long the Mac slept in minutes, or hours beyond one', () => {
    expect(formatSlept(30_000)).toBe('less than a minute')
    expect(formatSlept(MINUTE)).toBe('1 min')
    expect(formatSlept(47 * MINUTE + 10_000)).toBe('47 min')
    expect(formatSlept(59 * MINUTE)).toBe('59 min')
    expect(formatSlept(62 * MINUTE)).toBe('1h 02m')
  })

  it('notes a sleep only when the Mac slept', () => {
    expect(sleptNote(47 * MINUTE)).toBe('paused while the Mac slept for 47 min')
    expect(sleptNote(0)).toBeUndefined()
    expect(sleptNote(undefined)).toBeUndefined()
  })

  it('takes the run time over the wall time when the app sends one', () => {
    const time = jobTime(
      { startedAt: START, finishedAt: END, runMs: 18 * MINUTE, sleptMs: 47 * MINUTE },
      NOW,
    )
    expect(time).toEqual({ ms: 18 * MINUTE, wallMs: 65 * MINUTE, sleptMs: 47 * MINUTE, run: true })
  })

  it('keeps the wall time of a job from before JOB-2', () => {
    expect(jobTime({ startedAt: START, finishedAt: END }, NOW)).toEqual({
      ms: 65 * MINUTE,
      wallMs: 65 * MINUTE,
      sleptMs: 0,
      run: false,
    })
    expect(jobTime({ startedAt: START }, NOW).ms).toBe(95 * MINUTE)
    expect(Number.isNaN(jobTime({}, NOW).ms)).toBe(true)
  })

  it('adds the time since the page received a running job’s run time, never a finished one’s', () => {
    expect(jobTime({ startedAt: START, runMs: 5 * MINUTE }, NOW, 3_000).ms).toBe(5 * MINUTE + 3_000)
    expect(jobTime({ startedAt: START, runMs: 5 * MINUTE }, NOW, -3_000).ms).toBe(5 * MINUTE)
    expect(jobTime({ startedAt: START, finishedAt: END, runMs: 5 * MINUTE }, NOW, 3_000).ms).toBe(
      5 * MINUTE,
    )
  })

  it('puts the wall time and the sleep in the tooltip', () => {
    const finished = jobTime(
      { startedAt: START, finishedAt: END, runMs: 18 * MINUTE, sleptMs: 47 * MINUTE },
      NOW,
    )
    expect(durationTooltip(finished, true)).toBe(
      'Run time: how long the job ran, the Mac awake. Wall time 1h 05m, from start to end. Paused while the Mac slept for 47 min',
    )
    const running = jobTime({ startedAt: START, runMs: 5 * MINUTE, sleptMs: 0 }, NOW)
    expect(durationTooltip(running, false)).toBe(
      'Run time so far: how long the job has run, the Mac awake. Wall time 1h 35m, since it started',
    )
    expect(durationTooltip(jobTime({ runMs: 5 * MINUTE }, NOW), false)).not.toMatch(/Wall/)
    expect(durationTooltip(jobTime({ startedAt: START, finishedAt: END }, NOW), true)).toBe(
      'From start to end',
    )
    expect(durationTooltip(jobTime({ startedAt: START }, NOW), false)).toMatch(/still running/)
  })
})
