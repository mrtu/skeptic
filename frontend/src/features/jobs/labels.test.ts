import { describe, expect, it } from 'vitest'
import { eventLabel, reasonCode, reasonLabel } from './labels'

describe('job labels', () => {
  it('reads the code at the start of a job error', () => {
    expect(reasonCode('DISMISSED: dismissed by the user')).toBe('DISMISSED')
    expect(reasonCode('REVIEW_FILE_CHANGED: the file changed')).toBe('REVIEW_FILE_CHANGED')
    expect(reasonCode('no code here')).toBeUndefined()
    expect(reasonCode(undefined)).toBeUndefined()
  })

  it('says what the codes of a stopped, dismissed or settled review mean', () => {
    expect(reasonLabel('DISMISSED: dismissed by the user')).toMatch(
      /dismissed.*no longer be resumed/i,
    )
    expect(reasonLabel('REVIEW_FILE_CHANGED: x')).toMatch(/review file changed.*nothing was spent/i)
    expect(reasonLabel('PROMOTED_FILE_CHANGED: x')).toMatch(/not merged/)
    expect(reasonLabel('MERGED_AT_START: x')).toMatch(/merged when Skeptic next started/)
    expect(reasonLabel('REVIEW_RESUMABLE: x')).toMatch(
      /resume it, start a new review, or dismiss it/,
    )
    expect(reasonLabel('SOMETHING_ELSE: x')).toBeUndefined()
  })

  it('says what an index job that found another index running means (FIX-19)', () => {
    expect(reasonLabel('INDEX_BUSY: another index runs: one index runs at a time')).toMatch(
      /Another index was running.*Index again/,
    )
  })

  it('names the events of a dismiss, a settle and a superseded review', () => {
    expect(eventLabel('dismissed')).toBe('Dismissed')
    expect(eventLabel('settled')).toBe('Status settled at start')
    expect(eventLabel('review-superseded')).toBe('Replaced a stopped review')
    expect(eventLabel('export-skipped')).toBe('Export skipped')
    expect(eventLabel('tool-use')).toBe('tool-use')
  })
})
