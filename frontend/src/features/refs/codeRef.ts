/**
 * The code locator (`docs/design/code-refs-and-annotations.md` §2): a place in code at a commit, lines in a file, a
 * symbol, or a call edge, with one canonical text form. The TypeScript twin of `core`'s `CodeRef` and `CodeRefs`,
 * checked against the same vectors (`contracts/code-ref-vectors.json`), so the two cannot drift.
 *
 * ```
 * skeptic:<sha>:<h|b>:[<path>][:L<start>[-<end>]][:S<symbol>[:C<callee>]]
 * ```
 *
 * `formatCodeRef` is the only writer and `parseCodeRef` reads exactly what it writes: any other spelling (lower case
 * hex, an encoded character that is kept, a raw one that is encoded, `L5-5`, a leading zero) is refused. Untrusted
 * prose is never parsed into a ref (§2.3): refs are built from structured fields with `buildCodeRef`, or read from a
 * URL with `parseCodeRef`.
 */

export type Side = 'HEAD' | 'BASE'

export interface LineRange {
  start: number
  end: number
}

/** A place in code at a commit. Build one with `buildCodeRef`, which holds the bounds of §2.3. */
export interface CodeRef {
  /** The commit whose blob the lines are in: the head for HEAD, the merge-base for BASE. */
  readonly commit: string
  readonly side: Side
  readonly path?: string
  /** Only with a path. */
  readonly lines?: LineRange
  /** The declaration the ref is about, or the caller of an edge. */
  readonly symbol?: string
  /** Only with a symbol: the ref is a call edge, and its lines (when present) are the call site. */
  readonly callee?: string
}

export type Anchoring = 'FILE' | 'LINES' | 'SYMBOL' | 'EDGE'

export const SCHEME = 'skeptic'
/** The most characters of the text form. */
export const TEXT_MAX = 4096
/** The most code points of a path. */
export const PATH_MAX = 1024
/** The most code points of a symbol or a callee. */
export const SYMBOL_MAX = 2048
/** The highest line number. */
export const LINE_MAX = 10_000_000
/** The most lines a ref spans. */
export const SPAN_MAX = 5000

const PREFIX = `${SCHEME}:`
const SHA = /^[0-9a-f]{40}$/
const LINES = /^L([1-9][0-9]{0,7})(?:-([1-9][0-9]{0,7}))?$/
/** Control, format (bidi, zero-width, BOM, tags), line and paragraph separators, private use, lone surrogates. */
const FORBIDDEN = /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\p{Co}\p{Cs}]/u
/** Java's `Character.isWhitespace` beyond the controls (refused as `Cc`): the space separators but the non-breaking ones. */
const WHITESPACE = /[\u0020\u1680\u2000-\u2006\u2008-\u200A\u205F\u3000\u2028\u2029]/u
const HEX = '0123456789ABCDEF'

function codePoints(text: string): number {
  let n = 0
  for (const _ of text) n++
  return n
}

function validPath(path: string): boolean {
  if (path === '' || path.startsWith('/') || path.includes('\0')) return false
  return path.split('/').every((s) => s !== '' && s !== '.' && s !== '..')
}

function validSymbol(symbol: string): boolean {
  return symbol !== '' && !WHITESPACE.test(symbol)
}

function validText(text: string, max: number): boolean {
  return codePoints(text) <= max && !FORBIDDEN.test(text)
}

function validLines(lines: LineRange): boolean {
  const { start, end } = lines
  return (
    Number.isSafeInteger(start) &&
    Number.isSafeInteger(end) &&
    start >= 1 &&
    end >= start &&
    end <= LINE_MAX &&
    end - start + 1 <= SPAN_MAX
  )
}

/** Whether an ASCII character is written as itself: unreserved, plus `/` in a path, `$ ( ) , [ ]` in a symbol. */
function kept(c: number, path: boolean): boolean {
  if ((c >= 0x41 && c <= 0x5a) || (c >= 0x61 && c <= 0x7a) || (c >= 0x30 && c <= 0x39)) return true
  const ch = String.fromCharCode(c)
  if ('-._~'.includes(ch)) return true
  return path ? ch === '/' : '$(),[]'.includes(ch)
}

function encode(text: string, path: boolean): string {
  let out = ''
  for (const b of new TextEncoder().encode(text)) {
    out += b < 0x80 && kept(b, path) ? String.fromCharCode(b) : '%' + HEX[b >> 4] + HEX[b & 0xf]
  }
  return out
}

function upperHex(c: string): number {
  return c.length === 1 ? HEX.indexOf(c) : -1
}

/** The text a field spells, or undefined for any spelling `encode` would not write. */
function decode(field: string, path: boolean): string | undefined {
  if (field === '') return undefined
  const bytes = new Uint8Array(field.length)
  let n = 0
  for (let i = 0; i < field.length; i++) {
    const c = field.charCodeAt(i)
    if (c === 0x25) {
      if (i + 2 >= field.length) return undefined
      const hi = upperHex(field.charAt(i + 1))
      const lo = upperHex(field.charAt(i + 2))
      if (hi < 0 || lo < 0) return undefined
      bytes[n++] = (hi << 4) | lo
      i += 2
    } else if (c < 0x80 && kept(c, path)) {
      bytes[n++] = c
    } else {
      return undefined
    }
  }
  let text: string
  try {
    text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes.subarray(0, n))
  } catch {
    return undefined
  }
  return encode(text, path) === field ? text : undefined
}

function write(ref: CodeRef): string {
  let out = `${PREFIX}${ref.commit}:${ref.side === 'HEAD' ? 'h' : 'b'}:`
  if (ref.path !== undefined) out += encode(ref.path, true)
  if (ref.lines) {
    out += `:L${ref.lines.start}`
    if (ref.lines.end !== ref.lines.start) out += `-${ref.lines.end}`
  }
  if (ref.symbol !== undefined) out += ':S' + encode(ref.symbol, false)
  if (ref.callee !== undefined) out += ':C' + encode(ref.callee, false)
  return out
}

/** The fields of a ref, as a stored anchor, an index row or the contract's `CodeRef` holds them. */
export interface CodeRefFields {
  commit: string
  side: Side
  path?: string | undefined
  lines?: LineRange | undefined
  symbol?: string | undefined
  callee?: string | undefined
}

/**
 * The ref these fields make, or undefined when they break a rule of §2.3: a ref needs a path or a symbol, lines need
 * a path and a callee a symbol, lines are 1 to 10,000,000 and at most 5,000 of them, a path is at most 1,024 code
 * points and a symbol 2,048, none holds an invisible or control character, and the text form fits in 4,096.
 */
export function buildCodeRef(fields: CodeRefFields): CodeRef | undefined {
  const { commit, side, path, lines, symbol, callee } = fields
  if (typeof commit !== 'string' || !SHA.test(commit)) return undefined
  if (side !== 'HEAD' && side !== 'BASE') return undefined
  if (path === undefined && symbol === undefined) return undefined
  if (lines !== undefined && path === undefined) return undefined
  if (callee !== undefined && symbol === undefined) return undefined
  if (lines !== undefined && !validLines(lines)) return undefined
  if (path !== undefined && !(validPath(path) && validText(path, PATH_MAX))) return undefined
  for (const s of [symbol, callee]) {
    if (s !== undefined && !(validSymbol(s) && validText(s, SYMBOL_MAX))) return undefined
  }
  const ref: CodeRef = {
    commit,
    side,
    ...(path !== undefined ? { path } : {}),
    ...(lines !== undefined ? { lines: { start: lines.start, end: lines.end } } : {}),
    ...(symbol !== undefined ? { symbol } : {}),
    ...(callee !== undefined ? { callee } : {}),
  }
  return write(ref).length <= TEXT_MAX ? ref : undefined
}

/** The canonical text form: for URLs, copy and logs, never for display. */
export function formatCodeRef(ref: CodeRef): string {
  return write(ref)
}

/** The ref `text` spells, or undefined when it is not the canonical form of a valid ref. Never throws. */
export function parseCodeRef(text: unknown): CodeRef | undefined {
  if (typeof text !== 'string' || text.length > TEXT_MAX || !text.startsWith(PREFIX))
    return undefined
  const fields = text.slice(PREFIX.length).split(':')
  if (fields.length < 3 || fields.length > 6) return undefined
  if (!SHA.test(fields[0])) return undefined
  const side: Side | undefined = fields[1] === 'h' ? 'HEAD' : fields[1] === 'b' ? 'BASE' : undefined
  if (!side) return undefined
  let path: string | undefined
  if (fields[2] !== '') {
    path = decode(fields[2], true)
    if (path === undefined) return undefined
  }
  let i = 3
  let lines: LineRange | undefined
  if (i < fields.length && fields[i].startsWith('L')) {
    const m = LINES.exec(fields[i])
    if (!m) return undefined
    const start = Number(m[1])
    const end = m[2] === undefined ? start : Number(m[2])
    // `L5-5` is not canonical, `L5-4` is not a range
    if (m[2] !== undefined && end <= start) return undefined
    lines = { start, end }
    i++
  }
  let symbol: string | undefined
  if (i < fields.length && fields[i].startsWith('S')) {
    symbol = decode(fields[i].slice(1), false)
    if (symbol === undefined) return undefined
    i++
  }
  let callee: string | undefined
  if (i < fields.length && fields[i].startsWith('C')) {
    callee = decode(fields[i].slice(1), false)
    if (callee === undefined) return undefined
    i++
  }
  if (i !== fields.length) return undefined
  return buildCodeRef({ commit: fields[0], side, path, lines, symbol, callee })
}

/** What a ref is anchored on, from the fields it has. */
export function anchoringOf(ref: CodeRef): Anchoring {
  if (ref.callee !== undefined) return 'EDGE'
  if (ref.symbol !== undefined) return 'SYMBOL'
  return ref.lines ? 'LINES' : 'FILE'
}

/** Whether two refs are the same place. */
export function sameRef(a: CodeRef, b: CodeRef): boolean {
  return formatCodeRef(a) === formatCodeRef(b)
}

/** The ref a stored anchor names (`Anchor.ref()` in `core`): its commit, side, path and lines. */
export function anchorRef(anchor: {
  commit: string
  side: Side
  path: string
  lines: LineRange
}): CodeRef | undefined {
  return buildCodeRef(anchor)
}
