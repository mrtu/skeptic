import { describe, expect, it } from 'vitest'
import { parsePrReference } from '../../ui'

// The queue has no PR input of its own: the header's reads PRs with parsePrReference against Meta.githubUrl,
// the configured repository, never a hard-coded one
const GITHUB = 'https://github.com/example-org/example-repo'

describe('PR references against the configured repository', () => {
  it('reads a number, with or without #', () => {
    expect(parsePrReference('18287', GITHUB)).toBe(18287)
    expect(parsePrReference('  #18287  ', GITHUB)).toBe(18287)
  })

  it('reads a pull request URL of the configured repository, any subpage', () => {
    expect(parsePrReference(`${GITHUB}/pull/18287`, GITHUB)).toBe(18287)
    expect(parsePrReference(`${GITHUB}/pull/18288/files#diff-1`, GITHUB)).toBe(18288)
  })

  it('refuses other repositories, other hosts and anything else', () => {
    expect(
      parsePrReference('https://github.com/other-org/example-repo/pull/123', GITHUB),
    ).toBeUndefined()
    expect(
      parsePrReference('https://gitlab.com/example-org/example-repo/pull/123', GITHUB),
    ).toBeUndefined()
    expect(parsePrReference(`${GITHUB}/pull/12x`, GITHUB)).toBeUndefined()
    expect(parsePrReference('javascript:alert(1)', GITHUB)).toBeUndefined()
    expect(parsePrReference('not-a-pr', GITHUB)).toBeUndefined()
    expect(parsePrReference('', GITHUB)).toBeUndefined()
    expect(parsePrReference('0', GITHUB)).toBeUndefined()
  })
})
