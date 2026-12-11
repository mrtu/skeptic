import { expect, test } from 'vitest'
import { ANNOTATION_MOCK_ITEMS, checkAnnotationMocks } from './annotations'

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
