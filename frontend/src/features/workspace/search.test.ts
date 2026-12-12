import { describe, expect, it } from 'vitest'
import { buildCodeRef, formatCodeRef } from '../refs/codeRef'
import { workspaceHref } from '../refs/resolve'
import { validateWorkspaceSearch } from './search'

const HEAD = 'c0ffee0000000000000000000000000000018340'

describe('ref in the workspace search', () => {
  const ref = buildCodeRef({
    commit: HEAD,
    side: 'HEAD',
    path: 'docs/a b#c.md',
    lines: { start: 3, end: 9 },
  })!
  const text = formatCodeRef(ref)

  it('keeps a ref in its canonical text form', () => {
    expect(validateWorkspaceSearch({ ref: text })).toEqual({ ref: text })
  })

  it('reads back the ref a workspace link carries, once the query is decoded', () => {
    const href = workspaceHref(18340, ref)
    const read = new URL(href, 'http://127.0.0.1').searchParams.get('ref')
    expect(validateWorkspaceSearch({ ref: read })).toEqual({ ref: text })
  })

  it('drops anything that is not a canonical ref, never an error page', () => {
    for (const bad of [
      'skeptic:',
      text.replace('%23', '#'),
      text.toUpperCase(),
      `${text}:`,
      42,
      { ref: text },
      `skeptic:${HEAD}:h:../etc/passwd`,
      `skeptic:${HEAD}:h:a%E2%80%AEb`,
    ]) {
      expect(validateWorkspaceSearch({ ref: bad })).toEqual({})
    }
  })

  it('keeps the rest of the state beside it', () => {
    expect(validateWorkspaceSearch({ ref: text, tab: 'findings', finding: 'K1' })).toEqual({
      ref: text,
      tab: 'findings',
      finding: 'K1',
    })
  })
})

describe('the annotation filter in the URL (REF-3)', () => {
  it('keeps the filter in its canonical form, beside the rest', () => {
    expect(validateWorkspaceSearch({ ann: '-GITHUB,signal:zone', tab: 'findings' })).toEqual({
      ann: 'signal:zone,-GITHUB',
      tab: 'findings',
    })
  })

  it('drops a default, malformed or hostile filter', () => {
    for (const bad of ['', 'signal:gutter', 'x:y:z', '<script>', 42, { ann: 'signal:zone' }]) {
      expect(validateWorkspaceSearch({ ann: bad })).toEqual({})
    }
  })
})
