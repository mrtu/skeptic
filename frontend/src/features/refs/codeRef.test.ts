import { describe, expect, it } from 'vitest'
import vectors from '../../../../contracts/code-ref-vectors.json'
import {
  anchoringOf,
  buildCodeRef,
  formatCodeRef,
  parseCodeRef,
  type CodeRef,
  type CodeRefFields,
} from './codeRef'

interface Repeat {
  marker: string
  unit: string
  times: number
}

/** Every string of an entry with its `repeat` markers expanded, as the vectors' description says. */
function expand<T>(value: T, repeat: readonly Repeat[] | undefined): T {
  if (!repeat) return value
  const one = (s: string) =>
    repeat.reduce((acc, r) => acc.split(r.marker).join(r.unit.repeat(r.times)), s)
  const walk = (v: unknown): unknown =>
    typeof v === 'string'
      ? one(v)
      : Array.isArray(v)
        ? v.map(walk)
        : v !== null && typeof v === 'object'
          ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, walk(x)]))
          : v
  return walk(value) as T
}

type Entry = { name: string; repeat?: Repeat[] }

describe('CodeRef against contracts/code-ref-vectors.json', () => {
  it('is the scheme and version the vectors are for', () => {
    expect(vectors.scheme).toBe('skeptic')
    expect(vectors.version).toBe(1)
    expect(vectors.valid.length).toBeGreaterThan(20)
    expect(vectors.invalid.length).toBeGreaterThan(100)
    expect(vectors.unbuildable.length).toBeGreaterThan(20)
  })

  describe('valid: parse is the ref, format is the text, the anchoring holds', () => {
    for (const raw of vectors.valid as (Entry & {
      text: string
      ref: CodeRefFields
      anchoring: string
    })[]) {
      it(raw.name, () => {
        const entry = expand(raw, raw.repeat)
        const parsed = parseCodeRef(entry.text)
        expect(parsed).toEqual(entry.ref)
        const built = buildCodeRef(entry.ref)
        expect(built).toEqual(entry.ref)
        expect(formatCodeRef(built!)).toBe(entry.text)
        expect(anchoringOf(parsed!)).toBe(entry.anchoring)
      })
    }
  })

  describe('invalid: parse is empty, never an error', () => {
    for (const raw of vectors.invalid as (Entry & { text: string })[]) {
      it(raw.name, () => {
        const entry = expand(raw, raw.repeat)
        expect(() => parseCodeRef(entry.text)).not.toThrow()
        expect(parseCodeRef(entry.text)).toBeUndefined()
      })
    }
  })

  describe('unbuildable: the builder refuses it', () => {
    for (const raw of vectors.unbuildable as (Entry & { ref: CodeRefFields })[]) {
      it(raw.name, () => {
        const entry = expand(raw, raw.repeat)
        expect(buildCodeRef(entry.ref)).toBeUndefined()
      })
    }
  })

  it('parses only strings', () => {
    expect(parseCodeRef(undefined)).toBeUndefined()
    expect(parseCodeRef(42)).toBeUndefined()
    expect(parseCodeRef({ text: 'skeptic:' })).toBeUndefined()
  })

  it('round-trips every ref it builds', () => {
    const ref: CodeRef = buildCodeRef({
      commit: 'c0ffee0000000000000000000000000000018340',
      side: 'BASE',
      path: 'a b/c#d.java',
      lines: { start: 3, end: 9 },
      symbol: 'io.x.A$B#c(int[])',
      callee: 'io.x.D#e()',
    })!
    expect(parseCodeRef(formatCodeRef(ref))).toEqual(ref)
  })
})
