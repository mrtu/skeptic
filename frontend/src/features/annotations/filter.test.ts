import { describe, expect, it } from 'vitest'
import {
  DEFAULT_FILTER,
  formatFilter,
  normaliseFilterText,
  parseFilter,
  shownAs,
  surfaceOf,
  withSource,
  withSurface,
} from './filter'
import { annotation, linesTarget } from './testing'

const at = linesTarget('a.java', 'HEAD', 1)

describe('the defaults (Q7)', () => {
  it.each([
    ['finding', 'zone'],
    ['hint', 'zone'],
    ['github-thread', 'zone'],
    ['graph-note', 'zone'],
    ['overlay-flag', 'zone'],
    ['signal', 'gutter'],
    ['overlay-note', 'gutter'],
    ['stage-note', 'gutter'],
    ['flow-step', 'gutter'],
    ['impacted-point', 'gutter'],
    ['proposal-evidence', 'off'],
    ['story-node', 'off'],
    ['a-kind-from-the-future', 'gutter'],
  ])('%s shows as %s', (kind, surface) => {
    expect(surfaceOf(DEFAULT_FILTER, kind)).toBe(surface)
  })

  it('lets signals and overlay notes be zones through the filter, never flow steps', () => {
    expect(surfaceOf(parseFilter('signal:zone,overlay-note:zone'), 'signal')).toBe('zone')
    expect(surfaceOf(parseFilter('signal:zone,overlay-note:zone'), 'overlay-note')).toBe('zone')
    expect(surfaceOf(parseFilter('flow-step:zone'), 'flow-step')).toBe('gutter')
  })
})

describe('the URL form', () => {
  it('round-trips, canonical: kinds in the registry order, then hidden sources', () => {
    const filter = withSource(
      withSurface(withSurface(DEFAULT_FILTER, 'signal', 'zone'), 'hint', 'off'),
      'GITHUB',
      false,
    )
    expect(formatFilter(filter)).toBe('hint:off,signal:zone,-GITHUB')
    expect(parseFilter(formatFilter(filter))).toEqual(filter)
  })

  it('is empty for the defaults, and a default set again drops out', () => {
    expect(formatFilter(DEFAULT_FILTER)).toBe('')
    const back = withSurface(withSurface(DEFAULT_FILTER, 'signal', 'zone'), 'signal', 'gutter')
    expect(formatFilter(back)).toBe('')
    expect(normaliseFilterText('signal:gutter')).toBeUndefined()
  })

  it('drops what is malformed, unknown to a kind, or hostile, never failing', () => {
    expect(
      normaliseFilterText(
        'signal:zone,Hint:off,flow-step:zone,x:y:z,-github,-AGENT,<img>:off,,finding:banana',
      ),
    ).toBe('signal:zone,-AGENT')
    expect(normaliseFilterText(42)).toBeUndefined()
    expect(normaliseFilterText('a'.repeat(3000))).toBeUndefined()
  })
})

describe('shownAs', () => {
  it('hides a source on every kind', () => {
    const thread = annotation({ kind: 'github-thread', id: 't', targets: [at] })
    const finding = annotation({ kind: 'finding', id: 'f', targets: [at] })
    const filter = parseFilter('-GITHUB')
    expect(shownAs(filter, thread)).toBe('off')
    expect(shownAs(filter, finding)).toBe('zone')
  })
})
