import { describe, expect, it } from 'vitest'
import type { components } from '../../api/schema'
import { newCommits, primaryOf, reviewIsBehind, situationOf } from './state'

type ReviewStatus = components['schemas']['ReviewStatus']

const status = (fields: Partial<ReviewStatus>): ReviewStatus => ({
  freshness: 'current',
  running: false,
  runs: 1,
  next: 'NONE',
  ...fields,
})

describe('the situation of the PR page (UX §3.2)', () => {
  it('names each freshness and its one next action', () => {
    const cases: [Partial<ReviewStatus>, string, string][] = [
      [{ freshness: 'none', next: 'REVIEW', runs: 0 }, 'none', 'review'],
      [{ freshness: 'current', next: 'NONE' }, 'current', 'rereview'],
      [{ freshness: 'stale', next: 'RE_REVIEW' }, 'stale', 'rereview'],
      [{ freshness: 'rebased', next: 'CARRY_FORWARD' }, 'rebased', 'carry'],
      [{ freshness: 'unknown', next: 'SYNC' }, 'unknown', 'sync'],
      [{ freshness: 'unknown', next: 'RE_REVIEW' }, 'unknown', 'rereview'],
    ]
    for (const [fields, kind, action] of cases) {
      const situation = situationOf(status(fields))
      expect(situation.kind).toBe(kind)
      expect(primaryOf(situation).action).toBe(action)
    }
  })

  it('says which VIEW it is: running, a stopped review to resume, or a file that fails the linter', () => {
    const running = situationOf(
      status({
        freshness: 'stale',
        running: true,
        next: 'VIEW',
        lastRun: { kind: 'RE_REVIEW', source: 'SKEPTIC', date: '2026-12-10', job: 'J1' },
      }),
    )
    expect(running).toEqual({ kind: 'running', job: 'J1' })
    expect(primaryOf(running).action).toBe('view')

    const stopped = situationOf(status({ freshness: 'stale', resumeJob: 'J2', next: 'VIEW' }))
    expect(stopped).toEqual({ kind: 'stopped', job: 'J2' })
    expect(primaryOf(stopped).action).toBe('resume')

    const lint = situationOf(status({ freshness: 'rebased', failsLint: true, next: 'VIEW' }))
    expect(lint).toEqual({ kind: 'lint' })
    // A carry forward would be refused FILE_FAILS_LINT: a re-review rewrites the file
    expect(primaryOf(lint).action).toBe('rereview')
  })

  it('follows a job this page started before the PR says it runs, and lets it go once it ends', () => {
    const stale = status({ freshness: 'stale', next: 'RE_REVIEW' })
    expect(situationOf(stale, { id: 'J3', live: true })).toEqual({ kind: 'running', job: 'J3' })
    expect(situationOf(stale, { id: 'J3', live: false }).kind).toBe('stale')
  })

  it('emphasises the action only when something needs doing', () => {
    expect(primaryOf({ kind: 'current' }).emphasis).toBe(false)
    expect(primaryOf({ kind: 'stale' }).emphasis).toBe(true)
  })

  it('counts commits, and says when the list was cut', () => {
    expect(newCommits(1, false)).toBe('1 new commit')
    expect(newCommits(3, false)).toBe('3 new commits')
    expect(newCommits(50, true)).toBe('50+ new commits')
  })

  it('marks a review behind only when its head is older', () => {
    expect(reviewIsBehind(status({ freshness: 'stale' }))).toBe(true)
    expect(reviewIsBehind(status({ freshness: 'rebased' }))).toBe(true)
    expect(reviewIsBehind(status({ freshness: 'current' }))).toBe(false)
    expect(reviewIsBehind(undefined)).toBe(false)
  })
})
