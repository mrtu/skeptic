import { describe, expect, it } from 'vitest'
import type { Hunk } from '../types'
import { baseToHeadLine, textFromHunks } from './text'

// Base lines 4-7 become head lines 4-8: 5 removed, 5 and 6 added
const first: Hunk = {
  baseStart: 4,
  baseCount: 3,
  headStart: 4,
  headCount: 4,
  lines: [
    { kind: 'CONTEXT', baseLine: 4, headLine: 4, text: 'four' },
    { kind: 'REMOVED', baseLine: 5, text: 'five' },
    { kind: 'ADDED', headLine: 5, text: 'FIVE' },
    { kind: 'ADDED', headLine: 6, text: 'SIX' },
    { kind: 'CONTEXT', baseLine: 6, headLine: 7, text: 'six' },
  ],
}
// A pure addition after base line 20 (head line 21)
const second: Hunk = {
  baseStart: 20,
  baseCount: 0,
  headStart: 22,
  headCount: 1,
  lines: [{ kind: 'ADDED', headLine: 22, text: 'new' }],
}

describe('textFromHunks', () => {
  it('puts every line at its own number and leaves the rest blank', () => {
    const { original, modified } = textFromHunks([first])
    expect(original.split('\n')).toEqual(['', '', '', 'four', 'five', 'six'])
    expect(modified.split('\n')).toEqual(['', '', '', 'four', 'FIVE', 'SIX', 'six'])
  })

  it('gives empty text for no hunks', () => {
    expect(textFromHunks([])).toEqual({ original: '', modified: '' })
  })
})

describe('baseToHeadLine', () => {
  it('maps lines before any hunk to themselves', () => {
    expect(baseToHeadLine([first, second], 2)).toBe(2)
  })

  it('maps a context line to its head line', () => {
    expect(baseToHeadLine([first, second], 6)).toBe(7)
  })

  it('maps a removed line to the head line before it', () => {
    expect(baseToHeadLine([first, second], 5)).toBe(4)
  })

  it('shifts lines between hunks by the earlier hunks growth', () => {
    expect(baseToHeadLine([first, second], 10)).toBe(11)
  })

  it('maps the line before a pure addition to the head line before it', () => {
    expect(baseToHeadLine([first, second], 20)).toBe(21)
  })

  it('shifts lines after the last hunk by all the growth', () => {
    expect(baseToHeadLine([first, second], 30)).toBe(32)
  })

  it('shifts lines after a deletion back by the deleted lines', () => {
    const deletion: Hunk = {
      baseStart: 5,
      baseCount: 2,
      headStart: 4,
      headCount: 0,
      lines: [
        { kind: 'REMOVED', baseLine: 5, text: 'a' },
        { kind: 'REMOVED', baseLine: 6, text: 'b' },
      ],
    }
    expect(baseToHeadLine([deletion], 6)).toBe(4)
    expect(baseToHeadLine([deletion], 7)).toBe(5)
  })

  it('maps a removed first line to 0, above the first head line', () => {
    const hunk: Hunk = {
      baseStart: 1,
      baseCount: 1,
      headStart: 0,
      headCount: 0,
      lines: [{ kind: 'REMOVED', baseLine: 1, text: 'gone' }],
    }
    expect(baseToHeadLine([hunk], 1)).toBe(0)
  })
})
