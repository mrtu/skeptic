import { afterEach, describe, expect, test } from 'vitest'
import {
  ANNOTATION_MOCK_ITEMS,
  annotationPage,
  checkAnnotationMocks,
  checkItemMocks,
  FLOW_ANNOTATION_ITEMS,
  noteBodyErrors,
  resetUserNotes,
} from './annotations'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR } from './diff'
import { FLOW, FLOW_MOCK_HEAD, FLOW_MOCK_PR } from './flow'

test('the annotation mocks keep the contract rules and cover every kind', () => {
  expect(() => checkAnnotationMocks()).not.toThrow()
})

test('the self-check catches a duplicate id', () => {
  const first = ANNOTATION_MOCK_ITEMS[0]!
  expect(() => checkAnnotationMocks([...ANNOTATION_MOCK_ITEMS, first])).toThrow(/duplicate/)
})

test('the self-check catches a missing kind', () => {
  const kind = ANNOTATION_MOCK_ITEMS[0]!.kind
  expect(() => checkAnnotationMocks(ANNOTATION_MOCK_ITEMS.filter((a) => a.kind !== kind))).toThrow(
    /miss kinds/,
  )
})

describe('the Flow mock PR (REF-5)', () => {
  test('its page keeps the per-item rules and is served at its own head', () => {
    expect(() => checkItemMocks(FLOW_ANNOTATION_ITEMS)).not.toThrow()
    const page = annotationPage(FLOW_MOCK_PR, new URL('http://x/api/prs/18400/annotations'))
    expect(page.head).toBe(FLOW_MOCK_HEAD)
    expect(page.items.map((a) => a.id)).toEqual(FLOW_ANNOTATION_ITEMS.map((a) => a.id))
  })

  test('it has notes on methods and on calls, and stage notes', () => {
    const notes = FLOW_ANNOTATION_ITEMS.filter((a) => a.kind === 'graph-note')
    expect(notes.some((a) => a.targets[0]!.ref.callee)).toBe(true)
    expect(notes.some((a) => !a.targets[0]!.ref.callee)).toBe(true)
    expect(notes.some((a) => a.source === 'USER')).toBe(true)
    expect(FLOW_ANNOTATION_ITEMS.some((a) => a.kind === 'stage-note')).toBe(true)
  })
})

describe('user-written graph notes', () => {
  afterEach(() => resetUserNotes())

  const good = {
    commit: DIFF_MOCK_HEAD,
    side: 'HEAD',
    target: { symbol: FLOW.guard },
    note: 'CONDITION',
    text: 'when x is true',
  }

  test('a well-formed note on a known method has no errors', () => {
    expect(noteBodyErrors(DIFF_MOCK_PR, good)).toEqual([])
    expect(
      noteBodyErrors(DIFF_MOCK_PR, {
        ...good,
        commit: DIFF_MOCK_BASE,
        side: 'BASE',
        target: { caller: FLOW.save, callee: FLOW.guard, line: 3 },
      }),
    ).toEqual([])
  })

  test('the app refuses what it would refuse, with fix-it sentences', () => {
    expect(noteBodyErrors(DIFF_MOCK_PR, { ...good, text: '' })).toHaveLength(1)
    expect(noteBodyErrors(DIFF_MOCK_PR, { ...good, text: 'a\nb' })[0]).toMatch(/one line/)
    expect(noteBodyErrors(DIFF_MOCK_PR, { ...good, text: 'x'.repeat(301) })).toHaveLength(1)
    expect(noteBodyErrors(DIFF_MOCK_PR, { ...good, note: 'condition' })).toHaveLength(1)
    expect(noteBodyErrors(DIFF_MOCK_PR, { ...good, side: 'BASE' })[0]).toMatch(/merge-base/)
    expect(noteBodyErrors(DIFF_MOCK_PR, { ...good, target: { symbol: 'a.B#c()' } })[0]).toMatch(
      /no symbol/,
    )
    expect(
      noteBodyErrors(DIFF_MOCK_PR, {
        ...good,
        target: { symbol: FLOW.save, caller: FLOW.save, callee: FLOW.guard },
      })[0],
    ).toMatch(/not both/)
  })
})
