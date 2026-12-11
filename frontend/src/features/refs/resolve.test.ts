import { describe, expect, it } from 'vitest'
import { buildCodeRef, formatCodeRef, type CodeRef } from './codeRef'
import { refLabel, refPlace } from './label'
import {
  codeScreenHref,
  destinationOf,
  linesInHunks,
  outsideTheDiff,
  pageResolutions,
  resolveRef,
  workspaceHref,
  type ResolvedRef,
} from './resolve'

const HEAD = 'c0ffee0000000000000000000000000000018340'
const BASE = 'ba5e000000000000000000000000000000018340'
const OLD = 'c0ffee0000000000000000000000000000018339'
const SAVE = 'io.x.ExperimentService#save(io.x.Experiment)'

const ref = (fields: Partial<CodeRef> & { commit?: string }): CodeRef =>
  buildCodeRef({ commit: HEAD, side: 'HEAD', ...fields })!

const contract = (r: CodeRef) => ({ text: formatCodeRef(r), ...r })

describe('resolveRef', () => {
  it('is current at the head and at the merge-base for the base side', () => {
    const head = ref({ path: 'a/B.java', lines: { start: 3, end: 4 } })
    expect(resolveRef(head, { head: HEAD, mergeBase: BASE })).toEqual({
      state: 'current',
      at: head,
    })
    const base = ref({ commit: BASE, side: 'BASE', path: 'a/B.java', lines: { start: 3, end: 3 } })
    expect(resolveRef(base, { head: HEAD, mergeBase: BASE })).toEqual({
      state: 'current',
      at: base,
    })
  })

  it('is stale when made at another commit nothing carried, and acts on its lines at the head', () => {
    const old = ref({ commit: OLD, path: 'a/B.java', lines: { start: 3, end: 4 } })
    const r = resolveRef(old, { head: HEAD, mergeBase: BASE })
    expect(r.state).toBe('stale')
    expect(r.at).toEqual({ ...old, commit: HEAD })
    expect(r.reason).toBe('Made at c0ffee0: the lines may have moved since')
  })

  it('takes the annotation page first: moved refs act on the carried lines, labelled', () => {
    const old = ref({ commit: OLD, path: 'a/B.java', lines: { start: 198, end: 200 } })
    const carried = ref({ path: 'a/B.java', lines: { start: 201, end: 203 } })
    const page = new Map<string, ResolvedRef>([
      [formatCodeRef(old), { state: 'MOVED', at: contract(carried), inDiff: true }],
    ])
    expect(resolveRef(old, { head: HEAD, page })).toEqual({
      state: 'moved',
      at: carried,
      reason: 'Moved from :198-200 at c0ffee0',
    })
  })

  it('keeps the page reason, says code changed and lost, and opens a lost ref at its own commit', () => {
    const old = ref({ commit: OLD, path: 'a/B.java', lines: { start: 9, end: 9 } })
    const page = new Map<string, ResolvedRef>([
      [
        formatCodeRef(old),
        { state: 'CODE_CHANGED', at: contract(old), inDiff: true, reason: 'The line changed' },
      ],
    ])
    expect(resolveRef(old, { page })).toMatchObject({
      state: 'changed',
      reason: 'The line changed',
    })
    page.set(formatCodeRef(old), { state: 'LOST', inDiff: false, reason: 'Gone' })
    expect(resolveRef(old, { page })).toEqual({ state: 'lost', at: old, reason: 'Gone' })
  })

  it('looks a symbol-only ref up: unknown until then, its declaration after, or the reason there is none', () => {
    const symbol = ref({ symbol: SAVE })
    expect(resolveRef(symbol, { head: HEAD })).toEqual({ state: 'symbol' })
    const found = resolveRef(symbol, {
      head: HEAD,
      declaration: () => ({ kind: 'found', path: 'a/S.java', lines: { start: 10, end: 20 } }),
    })
    expect(found).toEqual({
      state: 'current',
      at: ref({ symbol: SAVE, path: 'a/S.java', lines: { start: 10, end: 20 } }),
    })
    expect(
      resolveRef(symbol, { declaration: () => ({ kind: 'none', reason: 'Not ready' }) }),
    ).toEqual({ state: 'unresolved', reason: 'Not ready' })
  })

  it("uses the page's declaration for a symbol ref without asking", () => {
    const symbol = ref({ symbol: SAVE })
    const decl = ref({ symbol: SAVE, path: 'a/S.java', lines: { start: 1, end: 12 } })
    const page = new Map<string, ResolvedRef>([
      [formatCodeRef(symbol), { state: 'CURRENT', at: contract(decl), inDiff: true }],
    ])
    expect(resolveRef(symbol, { page, declaration: () => undefined })).toEqual({
      state: 'current',
      at: decl,
    })
    page.set(formatCodeRef(symbol), { state: 'UNRESOLVED', inDiff: false, reason: 'No such' })
    expect(resolveRef(symbol, { page })).toEqual({ state: 'unresolved', reason: 'No such' })
  })
})

describe('destinationOf', () => {
  const changed = new Set(['a/B.java'])
  it('reveals a changed file in the diff, on either side', () => {
    const at = ref({ path: 'a/B.java', lines: { start: 1, end: 1 } })
    expect(destinationOf({ state: 'current', at }, changed)).toEqual({ kind: 'diff', at })
    const base = ref({ commit: BASE, side: 'BASE', path: 'a/B.java' })
    expect(destinationOf({ state: 'current', at: base }, changed).kind).toBe('diff')
  })
  it('opens an unchanged file in the centre pane, its base side and a lost ref in the code screen', () => {
    const head = ref({ path: 'c/D.java', lines: { start: 1, end: 1 } })
    expect(destinationOf({ state: 'current', at: head }, changed).kind).toBe('file')
    const base = ref({ commit: BASE, side: 'BASE', path: 'c/D.java' })
    expect(destinationOf({ state: 'current', at: base }, changed).kind).toBe('code')
    const lost = ref({ commit: OLD, path: 'a/B.java' })
    expect(destinationOf({ state: 'lost', at: lost }, changed).kind).toBe('code')
  })
  it('has nowhere to go without a place', () => {
    expect(destinationOf({ state: 'symbol' }, changed)).toEqual({ kind: 'none' })
    expect(destinationOf({ state: 'unresolved', reason: 'x' }, changed)).toEqual({ kind: 'none' })
  })
})

describe('links', () => {
  it('puts the canonical text in the workspace link, so a copied link reopens the same place', () => {
    const r = ref({ path: 'a b/B#.java', lines: { start: 3, end: 4 } })
    expect(workspaceHref(18340, r)).toBe(
      `/prs/18340?ref=skeptic:${HEAD}:h:a%2520b/B%2523.java:L3-4`,
    )
    expect(new URL(workspaceHref(18340, r), 'http://x').searchParams.get('ref')).toBe(
      formatCodeRef(r),
    )
  })
  it('opens the code screen at the line, comparing a head file with the merge-base', () => {
    const r = ref({ path: 'a/B.java', lines: { start: 7, end: 9 } })
    expect(codeScreenHref(r, BASE)).toBe(`/code/${HEAD}/a/B.java?base=${BASE}#L7`)
    const base = ref({ commit: BASE, side: 'BASE', path: 'a/B.java' })
    expect(codeScreenHref(base, BASE)).toBe(`/code/${BASE}/a/B.java`)
  })
  it("reads the page's targets by ref text", () => {
    const r = ref({ path: 'a/B.java' })
    const map = pageResolutions({
      pr: 1,
      head: HEAD,
      mergeBase: BASE,
      items: [
        {
          id: 'hint:1',
          kind: 'hint',
          source: 'AGENT',
          targets: [
            { ref: contract(r), role: 'PRIMARY', resolved: { state: 'CURRENT', inDiff: true } },
          ],
          title: 't',
          status: { state: 'new', tone: 'accent' },
          data: { kind: 'hint', hint: 'RISK' },
          provenance: { commit: HEAD, at: '2026-12-11T09:00:00Z' },
          owner: { kind: 'hint', id: '1' },
        },
      ],
      sources: [],
      cut: {},
    } as never)
    expect(map.get(formatCodeRef(r))?.state).toBe('CURRENT')
  })
})

describe('labels', () => {
  const RLO = String.fromCodePoint(0x202e)
  const ZWSP = String.fromCodePoint(0x200b)
  it('is the file name and lines, the full path on request, a short symbol, an edge with an arrow', () => {
    const r = ref({ path: 'polymon/a/ExperimentService.java', lines: { start: 201, end: 212 } })
    expect(refLabel(r)).toBe('ExperimentService.java:201-212')
    expect(refLabel(r, { full: true })).toBe('polymon/a/ExperimentService.java:201-212')
    expect(refLabel(ref({ path: 'a/B.java', lines: { start: 5, end: 5 } }))).toBe('B.java:5')
    expect(refLabel(ref({ symbol: SAVE }))).toBe('ExperimentService.save(Experiment)')
    expect(refLabel(ref({ symbol: SAVE, callee: 'io.x.Dao#save()' }))).toBe(
      'ExperimentService.save(Experiment) → Dao.save()',
    )
  })
  it('shows every invisible character in untrusted paths and symbols as a marker', () => {
    // A path cannot hold them (the builder refuses), but a label of fields from elsewhere is still revealed
    const r = { commit: HEAD, side: 'HEAD' as const, path: `docs/evil${RLO}txt.exe${ZWSP}` }
    expect(refLabel(r)).toBe('evil⟨U+202E⟩txt.exe⟨U+200B⟩')
    expect(refPlace(r)).toBe('docs/evil⟨U+202E⟩txt.exe⟨U+200B⟩')
  })
})

describe('lines a hunk does not show (FIX-36)', () => {
  const hunks = [{ lines: [{ headLine: 10, baseLine: 10 }, { headLine: 11 }, { baseLine: 11 }] }]
  it('is in the diff when any of its lines is a line of a hunk, on its side', () => {
    expect(linesInHunks(hunks, ref({ path: 'a', lines: { start: 9, end: 11 } }))).toBe(true)
    expect(linesInHunks(hunks, ref({ path: 'a', lines: { start: 12, end: 14 } }))).toBe(false)
    const base = ref({ commit: BASE, side: 'BASE', path: 'a', lines: { start: 11, end: 11 } })
    expect(linesInHunks(hunks, base)).toBe(true)
    expect(linesInHunks([{ lines: [{ headLine: 11 }] }], base)).toBe(false)
    expect(linesInHunks([], ref({ path: 'a' }))).toBe(true)
  })
  it('opens the code screen for them', () => {
    const at = ref({ path: 'a', lines: { start: 1, end: 2 } })
    expect(outsideTheDiff(at)).toEqual({ kind: 'code', at })
  })
})
