import { describe, expect, it, vi } from 'vitest'
import {
  codeHref,
  codeUriParts,
  fileName,
  lineHash,
  parseCodePath,
  parseCodeUri,
  parseLineHash,
  sameLocation,
  trailHref,
} from './location'
import { codeBlock, escapeMarkdown } from './markdown'
import { confidenceLabel, entryKindLabel, indexProblem, shortSymbol, viaLabel } from './symbols'
import { Trail } from './trail'

const SHA = 'c0de000000000000000000000000000000000001'

describe('locations', () => {
  it('links to the code screen with a base to compare with, and to a PR page a trail entry names', () => {
    const base = 'ba5e000000000000000000000000000000000001'
    expect(codeHref({ sha: SHA, path: 'a b/C.java', line: 4 }, base)).toBe(
      `/code/${SHA}/a%20b/C.java?base=${base}#L4`,
    )
    expect(trailHref({ sha: SHA, path: 'a/C.java', line: 4 })).toBe(`/code/${SHA}/a/C.java#L4`)
    expect(trailHref({ pr: 7, sha: SHA, path: 'a/C.java', line: 4 })).toBe('/prs/7')
  })

  it('counts a PR page as one place wherever its cursor was, and never as a file', () => {
    const file = { sha: SHA, path: 'a/C.java', line: 4 }
    expect(sameLocation({ ...file, pr: 7 }, { pr: 7, sha: SHA, path: 'b/D.java', line: 9 })).toBe(
      true,
    )
    expect(sameLocation({ ...file, pr: 7 }, file)).toBe(false)
    expect(sameLocation(file, { ...file, pr: 7 })).toBe(false)
    expect(sameLocation({ ...file, pr: 7 }, { ...file, pr: 8 })).toBe(false)
  })

  it('round-trips a code URI', () => {
    const parts = codeUriParts(SHA, 'a/b/C.java')
    expect(parts).toEqual({ scheme: 'skeptic-code', authority: SHA, path: '/a/b/C.java' })
    expect(parseCodeUri(parts)).toEqual({ sha: SHA, path: 'a/b/C.java' })
  })

  it('refuses code URIs without a full commit, with no path or with ..', () => {
    expect(parseCodeUri({ scheme: 'file', authority: SHA, path: '/a' })).toBeUndefined()
    expect(
      parseCodeUri({ scheme: 'skeptic-code', authority: SHA.toUpperCase(), path: '/a' }),
    ).toBeUndefined()
    expect(parseCodeUri({ scheme: 'skeptic-code', authority: SHA, path: '/' })).toBeUndefined()
    expect(
      parseCodeUri({ scheme: 'skeptic-code', authority: SHA, path: '/a/../../etc' }),
    ).toBeUndefined()
  })

  it('writes and reads line hashes', () => {
    expect(lineHash()).toBe('')
    expect(lineHash(0)).toBe('')
    expect(lineHash(120)).toBe('L120')
    expect(lineHash(120, 1)).toBe('L120')
    expect(lineHash(120, 5)).toBe('L120C5')
    expect(parseLineHash('#L120')).toEqual({ line: 120 })
    expect(parseLineHash('L120C5')).toEqual({ line: 120, column: 5 })
    expect(parseLineHash('#L0')).toEqual({})
    expect(parseLineHash('#L12C0')).toEqual({ line: 12 })
    expect(parseLineHash('#top')).toEqual({})
    expect(parseLineHash('#L1x')).toEqual({})
    expect(parseLineHash('')).toEqual({})
  })

  it('links to the code screen with each path segment encoded', () => {
    expect(codeHref({ sha: SHA, path: 'a b/C#1.java', line: 3 })).toBe(
      `/code/${SHA}/a%20b/C%231.java#L3`,
    )
    expect(codeHref({ sha: SHA, path: 'a/C.java' })).toBe(`/code/${SHA}/a/C.java`)
  })

  it('reads a code screen pathname back', () => {
    expect(parseCodePath(`/code/${SHA}/a%20b/C%231.java`)).toEqual({
      sha: SHA,
      path: 'a b/C#1.java',
    })
    expect(parseCodePath(`/code/${SHA}/`)).toBeUndefined()
    expect(parseCodePath(`/code/abc/a.java`)).toBeUndefined()
    expect(parseCodePath(`/prs/1`)).toBeUndefined()
    expect(parseCodePath(`/code/${SHA}/%E0%A4%A`)).toBeUndefined()
  })

  it('compares places by file and line, not column', () => {
    const a = { sha: SHA, path: 'a.java', line: 3, column: 1 }
    expect(sameLocation(a, { ...a, column: 9 })).toBe(true)
    expect(sameLocation(a, { ...a, line: 4 })).toBe(false)
    expect(sameLocation(a, { ...a, path: 'b.java' })).toBe(false)
    expect(sameLocation(a, { ...a, sha: SHA.replace('1', '2') })).toBe(false)
    expect(sameLocation({ sha: SHA, path: 'a' }, { sha: SHA, path: 'a', line: 1 })).toBe(true)
    expect(fileName('a/b/C.java')).toBe('C.java')
    expect(fileName('C.java')).toBe('C.java')
  })
})

describe('Markdown for hovers', () => {
  it('escapes every punctuation character, so nothing is markup', () => {
    expect(escapeMarkdown('<b>x</b> [a](javascript:y) *z* `c` _u_ #h')).toBe(
      '\\<b\\>x\\<\\/b\\> \\[a\\]\\(javascript\\:y\\) \\*z\\* \\`c\\` \\_u\\_ \\#h',
    )
    expect(escapeMarkdown('see https://evil.example')).toBe('see https\\:\\/\\/evil\\.example')
    expect(escapeMarkdown('&lt;img&gt;')).toBe('\\&lt\\;img\\&gt\\;')
  })

  it('keeps line breaks and leading indentation', () => {
    expect(escapeMarkdown('a\r\n  b\rc')).toBe('a  \n&nbsp;&nbsp;b  \nc')
    expect(escapeMarkdown('    code?')).toBe('&nbsp;&nbsp;&nbsp;&nbsp;code\\?')
  })

  it('fences code with a fence longer than any backtick run inside', () => {
    expect(codeBlock('int x', 'java')).toBe('```java\nint x\n```')
    expect(codeBlock('a ```` b', 'java')).toBe('`````java\na ```` b\n`````')
    expect(codeBlock('a\r\nb')).toBe('```\na\nb\n```')
  })
})

describe('symbol labels', () => {
  it('shortens symbol ids', () => {
    expect(shortSymbol('io.x.ExperimentService#findById(long,io.x.Org)')).toBe(
      'ExperimentService.findById(long, Org)',
    )
    expect(shortSymbol('io.x.Outer$Inner#run()')).toBe('Outer$Inner.run()')
    expect(shortSymbol('io.x.Outer#m(int)$lambda1')).toBe('Outer.m(int)$lambda1')
    expect(shortSymbol('io.x.Service')).toBe('Service')
    expect(shortSymbol('io.x.Service#field')).toBe('Service.field')
    expect(shortSymbol('Bare')).toBe('Bare')
  })

  it('labels dispatch edges with what the source calls', () => {
    expect(viaLabel({ confidence: 'DISPATCH', via: 'io.x.Dao#load(long)' })).toBe(
      'via Dao.load(long)',
    )
    expect(viaLabel({ confidence: 'RESOLVED' })).toBeUndefined()
    expect(confidenceLabel('NAME')).toBe('matched by name only')
    expect(confidenceLabel('DISPATCH')).toBe('possible call through an override')
    expect(confidenceLabel('RESOLVED')).toBe('resolved by the compiler')
    expect(entryKindLabel('GRAPHQL_MUTATION')).toBe('GraphQL mutation')
  })

  it('says what each index state means', () => {
    expect(indexProblem({ commit: SHA, state: 'NOT_INDEXED' })).toMatchObject({
      level: 'none',
      text: expect.stringContaining('c0de000000 is not indexed'),
    })
    expect(indexProblem({ commit: SHA, state: 'INDEXING' })?.text).toContain('is being indexed')
    expect(indexProblem({ commit: SHA, state: 'FAILED' })?.text).toContain('failed')
    expect(indexProblem({ commit: SHA, state: 'READY', resolutionRate: 0.998 })).toBeUndefined()
    expect(indexProblem({ commit: SHA, state: 'READY' })).toBeUndefined()
    expect(indexProblem({ commit: SHA, state: 'READY', resolutionRate: 0.95 })).toBeUndefined()
    expect(indexProblem({ commit: SHA, state: 'READY', resolutionRate: 0.949 })).toMatchObject({
      level: 'partial',
      text: expect.stringContaining('94.9% of call sites resolved'),
    })
  })
})

describe('trail', () => {
  const at = (line: number, path = 'a.java') => ({ sha: SHA, path, line })

  it('visits, goes back and forward', () => {
    const trail = new Trail()
    expect(trail.current()).toBeUndefined()
    expect(trail.canGoBack()).toBe(false)
    expect(trail.visit(at(1))).toBe(true)
    expect(trail.visit(at(2))).toBe(true)
    expect(trail.visit(at(3, 'b.java'))).toBe(true)
    expect(trail.back()).toEqual(at(2))
    expect(trail.back()).toEqual(at(1))
    expect(trail.back()).toBeUndefined()
    expect(trail.canGoForward()).toBe(true)
    expect(trail.forward()).toEqual(at(2))
    expect(trail.getSnapshot().index).toBe(1)
  })

  it('ignores a visit to where it already is', () => {
    const trail = new Trail()
    trail.visit(at(1))
    expect(trail.visit({ ...at(1), column: 7 })).toBe(false)
    expect(trail.getSnapshot().entries).toHaveLength(1)
  })

  it('drops the forward entries on a new visit after going back', () => {
    const trail = new Trail()
    trail.visit(at(1))
    trail.visit(at(2))
    trail.visit(at(3))
    trail.back()
    trail.back()
    trail.visit(at(9))
    expect(trail.getSnapshot().entries.map((e) => e.line)).toEqual([1, 9])
    expect(trail.canGoForward()).toBe(false)
  })

  it('keeps at most its limit, dropping the oldest', () => {
    const trail = new Trail(3)
    for (let line = 1; line <= 5; line++) trail.visit(at(line))
    expect(trail.getSnapshot()).toEqual({ entries: [at(3), at(4), at(5)], index: 2 })
  })

  it('jumps to an entry and keeps the ones after it', () => {
    const trail = new Trail()
    trail.visit(at(1))
    trail.visit(at(2))
    trail.visit(at(3))
    expect(trail.goTo(0)).toEqual(at(1))
    expect(trail.goTo(5)).toBeUndefined()
    expect(trail.goTo(-1)).toBeUndefined()
    expect(trail.getSnapshot().entries).toHaveLength(3)
    expect(trail.canGoForward()).toBe(true)
  })

  it('tells subscribers about each change, with a new snapshot', () => {
    const trail = new Trail()
    const listener = vi.fn()
    const unsubscribe = trail.subscribe(listener)
    const first = trail.getSnapshot()
    trail.visit(at(1))
    expect(listener).toHaveBeenCalledTimes(1)
    expect(trail.getSnapshot()).not.toBe(first)
    trail.visit(at(1))
    expect(listener).toHaveBeenCalledTimes(1)
    unsubscribe()
    trail.clear()
    expect(listener).toHaveBeenCalledTimes(1)
    expect(trail.getSnapshot()).toEqual({ entries: [], index: -1 })
  })

  it('copies entries, so a caller cannot change the trail behind its back', () => {
    const trail = new Trail()
    const entry = at(1)
    trail.visit(entry)
    entry.line = 50
    expect(trail.current()?.line).toBe(1)
  })
})
