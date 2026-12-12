import { renderHook } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { buildCodeRef, type CodeRef } from '../refs/codeRef'
import type { CodeRefResolver } from '../refs/resolver'
import { locatedRef, useExplainResolver } from './resolver'

const HEAD = 'c0ffee0000000000000000000000000000018340'
const BASE = 'ba5e000000000000000000000000000000018340'
const SAVE = 'p.Service#save()'

function outer() {
  const calls: { what: string; ref: CodeRef }[] = []
  const resolver: CodeRefResolver = {
    resolve: (ref) => (calls.push({ what: 'resolve', ref }), { state: 'current', at: ref }),
    lookup: async (ref) => (calls.push({ what: 'lookup', ref }), { state: 'current', at: ref }),
    href: (ref) => (calls.push({ what: 'href', ref }), `/x?${ref.path ?? ''}`),
    codeScreenHref: () => undefined,
    open: async (ref) => (calls.push({ what: 'open', ref }), { state: 'current', at: ref }),
    eager: false,
  }
  return { calls, resolver }
}

describe('a symbol’s place as a reference', () => {
  it('names the symbol’s lines at the head, or at the merge-base for a removed one', () => {
    expect(
      locatedRef(HEAD, SAVE, { path: 'a/S.java', side: 'HEAD', lines: { start: 3, end: 9 } }),
    ).toEqual(
      buildCodeRef({
        commit: HEAD,
        side: 'HEAD',
        path: 'a/S.java',
        lines: { start: 3, end: 9 },
        symbol: SAVE,
      }),
    )
    expect(locatedRef(HEAD, SAVE, { path: 'a/S.java', side: 'BASE' }, BASE)).toMatchObject({
      commit: BASE,
      side: 'BASE',
      path: 'a/S.java',
    })
    // Where the plan does not know the place, the symbol alone
    expect(locatedRef(HEAD, SAVE, undefined)).toEqual(
      buildCodeRef({ commit: HEAD, side: 'HEAD', symbol: SAVE }),
    )
    expect(locatedRef(undefined, SAVE, undefined)).toBeUndefined()
  })
})

describe('the resolver Explain hands its references', () => {
  const placed = buildCodeRef({
    commit: HEAD,
    side: 'HEAD',
    path: 'a/S.java',
    lines: { start: 3, end: 9 },
    symbol: SAVE,
  })!
  const locate = (symbol: string) => (symbol === SAVE ? placed : undefined)

  it('opens a symbol-only reference at the place the plan knows, and says it opened', async () => {
    const { calls, resolver } = outer()
    const onOpen = vi.fn()
    const { result } = renderHook(() => useExplainResolver(resolver, locate, onOpen))
    const bare = buildCodeRef({ commit: HEAD, side: 'HEAD', symbol: SAVE })!
    await result.current.open(bare)
    expect(onOpen).toHaveBeenCalledWith(bare)
    expect(calls.at(-1)).toEqual({ what: 'open', ref: placed })
    result.current.resolve(bare)
    expect(calls.at(-1)).toEqual({ what: 'resolve', ref: placed })
    result.current.href(bare, { state: 'current', at: placed })
    expect(calls.at(-1)).toEqual({ what: 'href', ref: placed })
  })

  it('leaves lines, calls and unknown symbols as they are', async () => {
    const { calls, resolver } = outer()
    const { result } = renderHook(() => useExplainResolver(resolver, locate, () => {}))
    const lines = buildCodeRef({
      commit: HEAD,
      side: 'HEAD',
      path: 'b.java',
      lines: { start: 1, end: 1 },
    })!
    const edge = buildCodeRef({ commit: HEAD, side: 'HEAD', symbol: SAVE, callee: 'p.Dao#put()' })!
    const other = buildCodeRef({ commit: HEAD, side: 'HEAD', symbol: 'p.Other#x()' })!
    for (const ref of [lines, edge, other]) {
      await result.current.open(ref)
      expect(calls.at(-1)).toEqual({ what: 'open', ref })
    }
  })
})
