import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { components } from '../../api/schema'
import { expectInert, HOSTILE, mountScreen } from '../jobs/test-utils'
import type { JobDetail } from './api'
import { FreshnessBar, type FreshnessBarProps, type RunProgress } from './FreshnessBar'
import type { Situation } from './state'

type PrDetail = components['schemas']['PrDetail']

const MINUTE = 60_000
const JOB = '01JEX0S1EPT0000000000000S1'

const PR: PrDetail = {
  number: 18305,
  title: 'Save experiments per org',
  author: 'ana',
  url: 'https://github.com/example-org/example-repo/pull/18305',
  state: 'OPEN',
  reviewState: 'running',
  baseRef: 'master',
  heads: [],
  stackParents: [],
  linearIds: [],
}

const STOPPED: JobDetail = {
  id: JOB,
  type: 'REVIEW',
  pr: 18305,
  status: 'INTERRUPTED',
  priority: 'user',
  attempt: 1,
  createdAt: '2026-12-10T03:24:58Z',
  startedAt: '2026-12-10T03:25:00Z',
  finishedAt: '2026-12-10T04:30:00Z',
  runMs: 18 * MINUTE,
  sleptMs: 47 * MINUTE,
  error: 'PAUSED_BY_SLEEP: the claude call stalled while the Mac slept',
  stages: [],
}

async function mountBar(props: Partial<FreshnessBarProps> & { situation: Situation }) {
  mountScreen(() => (
    <FreshnessBar
      pr={PR}
      previousShown={false}
      busy={false}
      onAction={() => undefined}
      {...props}
    />
  ))
  return screen.findByRole('region', { name: 'Review freshness' })
}

const PROGRESS: RunProgress = { turns: 5, costUsd: 0.74, estimated: true, carry: false }

describe('the freshness bar across sleep and network loss (JOB-2)', () => {
  it('running: shows the run time beside turns and cost, and says when the Mac slept', async () => {
    const bar = await mountBar({
      situation: { kind: 'running', job: JOB },
      progress: { ...PROGRESS, runMs: 125_000, sleptMs: 47 * MINUTE },
    })
    expect(bar).toHaveTextContent('Review running')
    expect(bar.querySelector('.rr-bar-progress')).toHaveTextContent('turn 5 · $0.74 est. · 2m 05s')
    expect(bar).toHaveTextContent('Paused while the Mac slept for 47 min.')
  })

  it('running: no sleep note while the Mac stayed awake, no run time from before JOB-2', async () => {
    const bar = await mountBar({
      situation: { kind: 'running', job: JOB },
      progress: PROGRESS,
    })
    expect(bar.querySelector('.rr-bar-progress')).toHaveTextContent(/^turn 5 · \$0\.74 est\.$/)
    expect(bar).not.toHaveTextContent('slept')
  })

  it('running: a carry forward shows its run time alone', async () => {
    const bar = await mountBar({
      situation: { kind: 'running', job: JOB },
      progress: { ...PROGRESS, carry: true, runMs: 9_000, sleptMs: 0 },
    })
    expect(bar).toHaveTextContent('Carrying the review forward')
    expect(bar.querySelector('.rr-bar-progress')).toHaveTextContent(/^9\.0 s$/)
    expect(bar).not.toHaveTextContent('slept')
  })

  it('stopped by sleep: says so, its run time and sleep, and that it resumes by itself', async () => {
    const bar = await mountBar({ situation: { kind: 'stopped', job: JOB }, stopped: STOPPED })
    expect(bar.querySelector('.rr-bar-headline')).toHaveTextContent(
      'The last review paused: the Mac slept',
    )
    expect(bar).toHaveTextContent('It ran 18m 00s, paused while the Mac slept for 47 min.')
    expect(bar).toHaveTextContent(
      /resumes by itself once the Mac has been awake a minute with the network up/,
    )
    expect(within(bar).getByRole('button', { name: 'Resume' })).toBeInTheDocument()
    expect(within(bar).getByRole('button', { name: 'Dismiss' })).toBeInTheDocument()
  })

  it('stopped by a lost network: says so, and a review Skeptic started waits for Resume', async () => {
    const bar = await mountBar({
      situation: { kind: 'stopped', job: JOB },
      stopped: {
        ...STOPPED,
        priority: 'nightly',
        sleptMs: 0,
        runMs: 368_000,
        error: 'NETWORK_LOST: connection reset',
      },
    })
    expect(bar.querySelector('.rr-bar-headline')).toHaveTextContent(
      'The last review paused: the network was lost',
    )
    expect(bar).toHaveTextContent('It ran 6m 08s.')
    expect(bar).not.toHaveTextContent('slept')
    expect(bar).toHaveTextContent('waits for you to resume it')
    expect(bar).not.toHaveTextContent('by itself')
  })

  it('stopped otherwise: names the status and quotes the error as text, as before', async () => {
    const bar = await mountBar({
      situation: { kind: 'stopped', job: JOB },
      stopped: { ...STOPPED, status: 'BUDGET_EXCEEDED', error: HOSTILE },
    })
    expect(bar.querySelector('.rr-bar-headline')).toHaveTextContent(
      'The last review stopped: budget exceeded',
    )
    expect(bar).not.toHaveTextContent('paused')
    expect(bar.querySelector('.rr-bar-quote')?.textContent).toBe(HOSTILE)
    expectInert(bar)
  })
})
