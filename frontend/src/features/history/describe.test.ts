// The history in words (THR §4.2): every operation and actor has its words and mark, snapshots diff field by field,
// events group by job and actor, and the mock history is what the app could send
import { describe, expect, it } from 'vitest'
import { MOCK_PR_EVENTS } from '../../mocks/activity'
import { ACTOR_KINDS, OPERATIONS, type FindingEvent } from './api'
import {
  actorLabel,
  ACTOR_LABELS,
  groupByJob,
  markOf,
  OPERATION_LABELS,
  rollbacksByTarget,
  snapshotDiff,
} from './describe'

const ULID = /^[0-7][0-9A-HJKMNP-TV-Z]{25}$/

function event(fields: Partial<FindingEvent> & Pick<FindingEvent, 'id' | 'actor'>): FindingEvent {
  return {
    finding: 'F',
    pr: 1,
    at: '2026-12-11T10:00:00Z',
    operation: 'MESSAGE_POSTED',
    refs: {},
    backfilled: false,
    ...fields,
  }
}

describe('the history in words', () => {
  it('names every operation and actor kind of the contract', () => {
    expect(Object.keys(OPERATION_LABELS).sort()).toEqual([...OPERATIONS].sort())
    expect(Object.keys(ACTOR_LABELS).sort()).toEqual([...ACTOR_KINDS].sort())
    expect(ACTOR_KINDS.map(markOf)).toEqual([
      'user',
      'agent',
      'agent',
      'system',
      'system',
      'system',
      'unattributed',
    ])
  })

  it('names the actor', () => {
    expect(actorLabel({ kind: 'USER', id: 'you' })).toBe('you')
    // The app names the user `user` (T7-3): the one user is "you" whatever the id
    expect(actorLabel({ kind: 'USER', id: 'user' })).toBe('you')
    expect(actorLabel({ kind: 'USER', id: 'joao' })).toBe('you')
    expect(actorLabel({ kind: 'ASK_JOB', id: '01JF5Q7A00000000000000ASK1' })).toBe(
      'reply 01JF5Q7A…',
    )
    expect(actorLabel({ kind: 'CARRY_JOB', id: '01JEA0CARRY000000000000001' })).toBe(
      'carry forward 01JEA0CA…',
    )
    expect(actorLabel({ kind: 'SYSTEM' })).toBe('Skeptic')
    expect(actorLabel({ kind: 'UNATTRIBUTED' })).toBe('unattributed change')
  })

  it('diffs two snapshots field by field, and lists one side whole', () => {
    const before = {
      status: 'OPEN' as const,
      severity: 'WARNING' as const,
      origin: 'FILE' as const,
      title: 'A',
      what: 'x',
    }
    expect(
      snapshotDiff(before, { ...before, severity: 'NIT', status: 'VOIDED', what: 'y' }),
    ).toEqual([
      { field: 'status', label: 'Status', before: 'Open', after: 'Voided', text: false },
      { field: 'severity', label: 'Severity', before: 'Warning', after: 'Nit', text: false },
      { field: 'what', label: 'What', before: 'x', after: 'y', text: true },
    ])
    expect(snapshotDiff(before, before)).toEqual([])
    expect(snapshotDiff(undefined, before).map((d) => [d.field, d.before, d.after])).toEqual([
      ['status', undefined, 'Open'],
      ['severity', undefined, 'Warning'],
      ['title', undefined, 'A'],
      ['what', undefined, 'x'],
    ])
    expect(snapshotDiff(before, undefined).map((d) => d.field)).toEqual([
      'status',
      'severity',
      'title',
      'what',
    ])
    expect(snapshotDiff(undefined, undefined)).toEqual([])
  })

  it('groups neighbours of one job and one actor, and keeps the order', () => {
    const job = '01JF5Q7A00000000000000ASK1'
    const events = [
      event({ id: 'E5', actor: { kind: 'ASK_JOB', id: job }, refs: { job } }),
      event({ id: 'E4', actor: { kind: 'ASK_JOB', id: job } }),
      // The user's message that started the reply: same job, another actor
      event({ id: 'E3', actor: { kind: 'USER', id: 'you' }, refs: { job } }),
      event({ id: 'E2', actor: { kind: 'USER', id: 'you' } }),
      event({ id: 'E1', actor: { kind: 'USER', id: 'you' } }),
    ]
    expect(groupByJob(events).map((g) => [g.job, g.events.map((e) => e.id)])).toEqual([
      [job, ['E5', 'E4']],
      [job, ['E3']],
      [undefined, ['E2']],
      [undefined, ['E1']],
    ])
  })

  it('finds the rollbacks of each event', () => {
    const map = rollbacksByTarget(MOCK_PR_EVENTS)
    expect([...map.keys()]).toEqual(['01JF5Q7A0000000000000B1E01'])
  })
})

describe('the mock history', () => {
  it('has every operation and actor kind, with ids the app could send', () => {
    expect(new Set(MOCK_PR_EVENTS.map((e) => e.operation))).toEqual(new Set(OPERATIONS))
    expect(new Set(MOCK_PR_EVENTS.map((e) => e.actor.kind))).toEqual(new Set(ACTOR_KINDS))
    for (const e of MOCK_PR_EVENTS) {
      expect(e.id).toMatch(ULID)
      for (const ref of [e.refs.edit, e.refs.message, e.refs.job, e.refs.rollbackOf]) {
        if (ref !== undefined) expect(ref).toMatch(ULID)
      }
      if (e.actor.kind.endsWith('_JOB')) expect(e.actor.id).toMatch(ULID)
    }
    expect(new Set(MOCK_PR_EVENTS.map((e) => e.id)).size).toBe(MOCK_PR_EVENTS.length)
  })
})
