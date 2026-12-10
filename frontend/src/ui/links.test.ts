import { describe, expect, it } from 'vitest'
import { commitUrl, parsePrReference, pullUrl, safeHttpsUrl } from './links'

const GITHUB = 'https://github.com/netspringio/netspring'
const SHA = 'a1b2c3d4e5f60718293a4b5c6d7e8f9012345678'

describe('links', () => {
  it('accepts https only', () => {
    expect(safeHttpsUrl('https://github.com/x')).toBe('https://github.com/x')
    expect(safeHttpsUrl('http://github.com/x')).toBeUndefined()
    expect(safeHttpsUrl('javascript:alert(1)')).toBeUndefined()
    expect(safeHttpsUrl('https://a:b@github.com/')).toBeUndefined()
  })

  it('builds commit links for a full SHA only', () => {
    expect(commitUrl(GITHUB, SHA)).toBe(`${GITHUB}/commit/${SHA}`)
    expect(commitUrl(`${GITHUB}/`, SHA)).toBe(`${GITHUB}/commit/${SHA}`)
    expect(commitUrl(GITHUB, 'a1b2c3d')).toBeUndefined()
    expect(commitUrl(GITHUB, `${SHA}/../x`)).toBeUndefined()
    expect(commitUrl(undefined, SHA)).toBeUndefined()
    expect(commitUrl('http://github.com/o/r', SHA)).toBeUndefined()
  })

  it('builds PR links for a positive integer', () => {
    expect(pullUrl(GITHUB, 18315)).toBe(`${GITHUB}/pull/18315`)
    expect(pullUrl(GITHUB, 18315, true)).toBe(`${GITHUB}/pull/18315/files`)
    expect(pullUrl(GITHUB, 0)).toBeUndefined()
    expect(pullUrl(GITHUB, 1.5)).toBeUndefined()
  })

  it.each([
    ['18315', 18315],
    [' #18315 ', 18315],
    [`${GITHUB}/pull/18315`, 18315],
    [`${GITHUB}/pull/18315/files`, 18315],
    [`${GITHUB}/pull/18315#discussion`, 18315],
    ['0', undefined],
    ['abc', undefined],
    ['https://github.com/someone/else/pull/5', undefined],
    [`${GITHUB}/pull/18315x`, undefined],
    ['http://github.com/netspringio/netspring/pull/1', undefined],
  ])('reads %s as %s with the configured repository', (input, expected) => {
    expect(parsePrReference(input, GITHUB)).toBe(expected)
  })

  it('takes any GitHub PR URL while the repository is not known', () => {
    expect(parsePrReference('https://github.com/o/r/pull/7')).toBe(7)
    expect(parsePrReference('https://gitlab.com/o/r/pull/7')).toBeUndefined()
  })
})
