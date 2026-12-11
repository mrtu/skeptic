// An anchor a proposal names that is not one of the finding's (wave THR review, T6-4): it has no zone in the diff,
// so the jump reveals its lines instead of missing a zone and saying "Its lines could not be shown"
import { describe, expect, it } from 'vitest'
import { revealZone } from '../workspace/PrWorkspace'

describe('the zone a jump to an anchor lands on', () => {
  it("is the finding's zone of one of its own anchors", () => {
    expect(revealZone('K', 0)).toBe('finding:K:0')
    expect(revealZone('K', 2)).toBe('finding:K:2')
  })

  it('is none for an evidence or move anchor, so the lines are revealed', () => {
    expect(revealZone('K', -1)).toBeUndefined()
    expect(revealZone(undefined, 0)).toBeUndefined()
  })
})
