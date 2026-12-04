import { describe, it, expect } from 'vitest'

function parsePrInput(input: string): number | null {
  const trimmed = input.trim()

  // Check if it's just a number
  if (/^\d+$/.test(trimmed)) {
    return Number(trimmed)
  }

  // Check if it's a GitHub URL
  const urlPattern = /^https:\/\/github\.com\/netspringio\/netspring\/pull\/(\d+)/
  const match = trimmed.match(urlPattern)
  if (match) {
    return Number(match[1])
  }

  return null
}

describe('PR input parsing', () => {
  it('parses PR number', () => {
    expect(parsePrInput('18287')).toBe(18287)
    expect(parsePrInput('  18287  ')).toBe(18287)
  })

  it('parses GitHub URL', () => {
    expect(parsePrInput('https://github.com/netspringio/netspring/pull/18287')).toBe(18287)
    expect(parsePrInput('https://github.com/netspringio/netspring/pull/18288')).toBe(18288)
  })

  it('rejects invalid inputs', () => {
    expect(parsePrInput('not-a-pr')).toBeNull()
    expect(parsePrInput('https://gitlab.com/someorg/repo/pull/123')).toBeNull()
    expect(parsePrInput('')).toBeNull()
    expect(parsePrInput('  ')).toBeNull()
  })

  it('rejects other hosts', () => {
    expect(parsePrInput('https://github.com/otherorg/netspring/pull/123')).toBeNull()
    expect(parsePrInput('https://github.com/netspringio/other-repo/pull/123')).toBeNull()
  })
})
