import type { Definition, Nodes, Parents } from 'mdast'
import { BIDI_CHAR, invisibleRuns, parseMarkdown, TAG_CHAR } from '../review/markdown'

/**
 * The pre-post check (UX §5): what GitHub would do with the text that the sanitised preview hides. Agent text came
 * from a run over untrusted PR content, so this is the guard against posting injected content under the user's
 * name. Each item names the span it found, why it matters, and the mechanical fixes, if any.
 *
 * The structure comes from the mdast the preview builds (`parseMarkdown`), never from rules of its own (wave UXb
 * review, U10-1): code is what CommonMark calls code, and HTML, links, images and definitions are its nodes. The
 * mention, URL and `<` rules run on text nodes, after character references are decoded (U10-2). Text in code is
 * literal on GitHub, so only invisible characters are flagged there. They are flagged everywhere.
 */

export type CheckRule = 'html-comment' | 'html-tag' | 'mention' | 'link' | 'image' | 'invisible'
export type CheckLevel = 'danger' | 'warning' | 'info'

export interface CheckFix {
  label: string
  /** The text that takes the item's span. */
  replacement: string
}

export interface CheckItem {
  rule: CheckRule
  level: CheckLevel
  from: number
  to: number
  /** The span as written, for display (as text). */
  text: string
  /** The characters the span stands for, when a character reference wrote them (`&#x202E;`). */
  decoded?: string
  /** Why it matters, in the app's words. Untrusted parts are quoted as plain text. */
  detail: string
  /** A link or image target, in full. */
  target?: string
  fixes: CheckFix[]
}

export const RULE_LABELS: Record<CheckRule, string> = {
  'html-comment': 'HTML comment',
  'html-tag': 'HTML tag',
  mention: 'Mention',
  link: 'Link',
  image: 'Image',
  invisible: 'Invisible character',
}

const NAMES: Record<number, string> = {
  0x00ad: 'soft hyphen',
  0x034f: 'combining grapheme joiner',
  0x061c: 'Arabic letter mark',
  0x115f: 'Hangul choseong filler',
  0x1160: 'Hangul jungseong filler',
  0x17b4: 'Khmer vowel inherent aq',
  0x17b5: 'Khmer vowel inherent aa',
  0x180e: 'Mongolian vowel separator',
  0x200b: 'zero-width space',
  0x200c: 'zero-width non-joiner',
  0x200d: 'zero-width joiner',
  0x200e: 'left-to-right mark',
  0x200f: 'right-to-left mark',
  0x202a: 'left-to-right embedding',
  0x202b: 'right-to-left embedding',
  0x202c: 'pop directional formatting',
  0x202d: 'left-to-right override',
  0x202e: 'right-to-left override',
  0x2060: 'word joiner',
  0x2061: 'function application',
  0x2062: 'invisible times',
  0x2063: 'invisible separator',
  0x2064: 'invisible plus',
  0x2066: 'left-to-right isolate',
  0x2067: 'right-to-left isolate',
  0x2068: 'first strong isolate',
  0x2069: 'pop directional isolate',
  0x206a: 'inhibit symmetric swapping',
  0x206b: 'activate symmetric swapping',
  0x206c: 'inhibit Arabic form shaping',
  0x206d: 'activate Arabic form shaping',
  0x206e: 'national digit shapes',
  0x206f: 'nominal digit shapes',
  0x2800: 'Braille pattern blank',
  0x3164: 'Hangul filler',
  0xfeff: 'zero-width no-break space',
  0xffa0: 'halfwidth Hangul filler',
}

function nameOf(code: number): string {
  if (NAMES[code]) return NAMES[code]
  if (code >= 0xfe00 && code <= 0xfe0f) return `variation selector-${code - 0xfe00 + 1}`
  if (code >= 0xe0100 && code <= 0xe01ef) return `variation selector-${code - 0xe0100 + 17}`
  if (code >= 0x180b && code <= 0x180f) return 'Mongolian free variation selector'
  return 'invisible format character'
}

const hex = (code: number) => `U+${code.toString(16).toUpperCase().padStart(4, '0')}`

/**
 * `U+202E right-to-left override`, for each code point of an invisible run. A run of tag characters is named once
 * with the ASCII it hides, so "ASCII smuggling" reads as the words it carries.
 */
export function describeInvisible(text: string): string {
  const parts: string[] = []
  const chars = [...text]
  for (let i = 0; i < chars.length; i++) {
    const code = chars[i].codePointAt(0) ?? 0
    if (TAG_CHAR.test(chars[i])) {
      let end = i
      while (end + 1 < chars.length && TAG_CHAR.test(chars[end + 1])) end++
      const hidden = chars
        .slice(i, end + 1)
        .map((c) => (c.codePointAt(0) ?? 0) - 0xe0000)
        .filter((c) => c >= 0x20 && c < 0x7f)
        .map((c) => String.fromCharCode(c))
        .join('')
      const span = end > i ? `${hex(code)} to ${hex(chars[end].codePointAt(0) ?? 0)}` : hex(code)
      parts.push(`${span} tag characters${hidden ? ` hiding “${hidden.slice(0, 80)}”` : ''}`)
      i = end
    } else {
      parts.push(`${hex(code)} ${nameOf(code)}`)
    }
  }
  return parts.join(', ')
}

type Range = [number, number]

const SAFE_PROTOCOLS = new Set(['http:', 'https:', 'mailto:'])

function absolute(raw: string): URL | undefined {
  try {
    return new URL(raw)
  } catch {
    return undefined
  }
}

function host(raw: string): string | undefined {
  const url = absolute(/^[a-z][a-z0-9+.-]*:/i.test(raw) ? raw : `https://${raw}`)
  return url?.hostname.toLowerCase().replace(/^www\./, '')
}

/** Anything in a link's label that names a host: `github.com`, `https://github.com/login`, `www.x.org` (U10-4). */
const HOST_IN_LABEL =
  /(?:[a-z][a-z0-9+.-]*:\/\/)?(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z][a-z0-9-]*[a-z0-9]/gi

const INVISIBLE_TEST = (s: string) => invisibleRuns(s).length > 0

function linkItem(
  from: number,
  to: number,
  written: string,
  label: string | undefined,
  target: string,
  fixes: CheckFix[],
  rule: 'link' | 'image' = 'link',
): CheckItem {
  const url = absolute(target)
  const notes: string[] = []
  let level: CheckLevel = rule === 'image' ? 'warning' : 'info'
  if (rule === 'image') {
    const where = url ? host(target) : undefined
    notes.push(
      where
        ? `GitHub loads it from ${where} for everyone who reads the PR`
        : 'GitHub loads it for everyone who reads the PR',
    )
  }
  if (!url) {
    if (rule === 'link') notes.push('A relative target: on GitHub it resolves against the PR page')
  } else if (!SAFE_PROTOCOLS.has(url.protocol)) {
    level = 'danger'
    notes.push(`A ${url.protocol.replace(/:$/, '')} ${rule}`)
  }
  if (INVISIBLE_TEST(target)) {
    if (level === 'info') level = 'warning'
    notes.push('Its target holds invisible characters')
  }
  const real = url?.hostname.toLowerCase().replace(/^www\./, '')
  if (label && real) {
    const shown = [...label.matchAll(HOST_IN_LABEL)]
      .map((m) => host(m[0]))
      .find((h) => h !== undefined && h !== real)
    if (shown) {
      if (level === 'info') level = 'warning'
      notes.push(`It says ${shown} but goes to ${real}`)
    }
  }
  return {
    rule,
    level,
    from,
    to,
    text: written,
    target,
    detail: notes.length > 0 ? notes.join('. ') : 'Goes to the target below',
    fixes,
  }
}

const MENTION =
  /(?<![\p{L}\p{N}])@([a-z0-9](?:[a-z0-9]|-(?=[a-z0-9])){0,38})(\/[a-z0-9](?:[a-z0-9_.-]*[a-z0-9_-])?)?/giu
const BARE_URL = /(?<![\w/@.])(?:https?:\/\/|www\.)[^\s<>]*[^\s<>.,:;"')\]*_~?!]/gi
/** In raw HTML: comments, closed or not, then any `<` that starts a tag, declaration or instruction (U10-3). */
const HTML_COMMENT = /<!--[\s\S]*?(?:-->|$)/g
const HTML_PIECE = /<(\/?[a-z][a-z0-9-]*|!|\?)[^<>]*>?/gi
/** In text: a `<` written as is, before a letter, `/`, `!` or `?`. */
const TEXT_ANGLE = /<[a-z/!?][a-z0-9-]*/gi
/** Character references, which the parser decodes in text and targets. */
const CHAR_REF = /^&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{0,31});/
const KNOWN_REFS: Record<string, string> = {
  amp: '&',
  lt: '<',
  gt: '>',
  quot: '"',
  apos: "'",
  nbsp: ' ',
}

function decodeRef(ref: string): string | undefined {
  const body = ref.slice(1, -1)
  if (body.startsWith('#')) {
    const code = /^#[xX]/.test(body) ? parseInt(body.slice(2), 16) : parseInt(body.slice(1), 10)
    if (code === 0 || code > 0x10ffff || (code >= 0xd800 && code <= 0xdfff)) return '�'
    return String.fromCodePoint(code)
  }
  return KNOWN_REFS[body]
}

/**
 * Where each code unit of a text node's value was written: the parser drops escapes and leading spaces and decodes
 * references, so value offsets are not source offsets. Each unit maps to the source span that wrote it.
 */
function align(source: string, from: number, to: number, value: string): Range[] {
  const spans: Range[] = []
  let s = from
  let v = 0
  while (v < value.length) {
    const ch = value[v]
    let matched = false
    while (s < to && !matched) {
      if (source[s] === '&') {
        const ref = CHAR_REF.exec(source.slice(s, s + 40))?.[0]
        if (ref) {
          const known = decodeRef(ref)
          const decoded = known ?? String.fromCodePoint(value.codePointAt(v) ?? 0)
          if (value.startsWith(decoded, v) && (known !== undefined || source[s] !== ch)) {
            for (let i = 0; i < decoded.length; i++) spans.push([s, s + ref.length])
            v += decoded.length
            s += ref.length
            matched = true
            continue
          }
        }
      }
      if (source[s] === ch) {
        spans.push([s, s + 1])
        s += 1
        v += 1
        matched = true
      } else if (source[s] === '\\' && source[s + 1] === ch) {
        spans.push([s, s + 2])
        s += 2
        v += 1
        matched = true
      } else {
        s += 1
      }
    }
    if (!matched) {
      spans.push([to, to])
      v += 1
    }
  }
  return spans
}

function startOf(node: Nodes): number | undefined {
  return node.position?.start.offset
}
function endOf(node: Nodes): number | undefined {
  return node.position?.end.offset
}

/** A node's text as GitHub shows it: what a link's label says. */
function plain(node: Nodes): string {
  if ('value' in node && typeof node.value === 'string' && node.type !== 'html') return node.value
  if ((node.type === 'image' || node.type === 'imageReference') && node.alt) return node.alt
  if ('children' in node) return node.children.map((c) => plain(c as Nodes)).join('')
  return ''
}

/** Runs every rule over one text. Items come back in the order they appear. */
export function checkText(text: string): CheckItem[] {
  const items: CheckItem[] = []
  const tree = parseMarkdown(text)

  const definitions = new Map<string, Definition>()
  const collect = (node: Nodes) => {
    if (node.type === 'definition' && !definitions.has(node.identifier))
      definitions.set(node.identifier, node)
    if ('children' in node) node.children.forEach((c) => collect(c as Nodes))
  }
  collect(tree)

  const htmlItems = (from: number, to: number) => {
    const raw = text.slice(from, to)
    const hidden: Range[] = []
    for (const m of raw.matchAll(HTML_COMMENT)) {
      const a = from + m.index
      const b = a + m[0].length
      hidden.push([m.index, m.index + m[0].length])
      const closed = m[0].endsWith('-->') && m[0].length >= 7
      items.push({
        rule: 'html-comment',
        level: 'danger',
        from: a,
        to: b,
        text: text.slice(a, b),
        detail: closed
          ? 'GitHub hides it: whatever is inside is posted but not shown'
          : 'An HTML comment with no end: GitHub hides everything after it',
        fixes: [{ label: 'Remove', replacement: '' }],
      })
    }
    let rest = raw
    for (const [a, b] of hidden) rest = rest.slice(0, a) + ' '.repeat(b - a) + rest.slice(b)
    const tags: Range[] = []
    for (const m of rest.matchAll(HTML_PIECE)) {
      const a = from + m.index
      const b = a + m[0].length
      tags.push([m.index, m.index + m[0].length])
      const head = m[1].toLowerCase()
      const declaration = head === '!' || head === '?'
      const name = head.replace(/^\//, '')
      const image = name === 'img' || name === 'picture' || name === 'source'
      const src = image ? /\ssrc\s*=\s*["']?([^"'\s>]+)/i.exec(m[0])?.[1] : undefined
      items.push({
        rule: image ? 'image' : 'html-tag',
        level: declaration ? 'danger' : 'warning',
        from: a,
        to: b,
        text: m[0],
        ...(src ? { target: src } : {}),
        detail: declaration
          ? 'GitHub hides it: whatever is inside is posted but not shown'
          : image
            ? 'GitHub renders the image and loads it for everyone who reads the PR'
            : m[0].endsWith('>')
              ? `GitHub renders <${name}> as HTML or hides it, so the text may not read as written`
              : `An HTML tag with no end: GitHub may hide the text after <${name}>`,
        fixes: [
          { label: 'Remove', replacement: '' },
          { label: 'Show as text', replacement: `\`${m[0].replace(/`/g, '')}\`` },
        ],
      })
    }
    for (const [a, b] of tags) rest = rest.slice(0, a) + ' '.repeat(b - a) + rest.slice(b)
    // The words between tags are HTML text on GitHub, where mentions still notify
    for (const m of rest.matchAll(MENTION)) mention(from + m.index, from + m.index + m[0].length, m)
  }

  const mention = (from: number, to: number, m: RegExpMatchArray) => {
    const team = m[2] !== undefined
    items.push({
      rule: 'mention',
      level: 'warning',
      from,
      to,
      text: text.slice(from, to),
      detail: team
        ? `Notifies everyone in the ${m[0]} team`
        : `Notifies ${m[0]} when the review is posted`,
      fixes: [{ label: 'Put in code', replacement: `\`${m[0]}\`` }],
    })
  }

  const textItems = (from: number, to: number, value: string, inLink: boolean) => {
    const spans = align(text, from, to, value)
    const span = (a: number, b: number): Range => [spans[a][0], spans[b - 1][1]]
    if (!inLink) {
      for (const m of value.matchAll(MENTION)) {
        const [a, b] = span(m.index, m.index + m[0].length)
        mention(a, b, m)
      }
      for (const m of value.matchAll(BARE_URL)) {
        const [a, b] = span(m.index, m.index + m[0].length)
        const target = m[0].startsWith('www.') ? `http://${m[0]}` : m[0]
        items.push(linkItem(a, b, text.slice(a, b), undefined, target, []))
      }
    }
    for (const m of value.matchAll(TEXT_ANGLE)) {
      const [a, b] = span(m.index, m.index + m[0].length)
      if (text[a] !== '<') continue // written as `&lt;` or `\<`: GitHub shows it as text
      items.push({
        rule: 'html-tag',
        level: 'warning',
        from: a,
        to: b,
        text: text.slice(a, b),
        detail: 'Looks like the start of HTML: check GitHub shows it as written',
        fixes: [{ label: 'Escape', replacement: `\\${text.slice(a, b)}` }],
      })
    }
    // Invisible characters written as references: the raw scan below cannot see them
    for (const run of invisibleRuns(value)) {
      const [a, b] = span(run.from, run.to)
      const decoded = value.slice(run.from, run.to)
      if (text.slice(a, b) === decoded) continue
      items.push(invisibleItem(a, b, decoded))
    }
  }

  const invisibleItem = (from: number, to: number, decoded: string): CheckItem => {
    const bidi = BIDI_CHAR.test(decoded)
    const tags = TAG_CHAR.test(decoded)
    const written = text.slice(from, to)
    return {
      rule: 'invisible',
      level: bidi || tags ? 'danger' : 'warning',
      from,
      to,
      text: written,
      ...(written !== decoded ? { decoded } : {}),
      detail: bidi
        ? 'A bidi control: it can make the text read differently from what it says'
        : tags
          ? 'Tag characters: hidden text that GitHub does not show but a model reads'
          : 'Not visible on GitHub, but posted',
      fixes: [{ label: 'Remove', replacement: '' }],
    }
  }

  const visit = (node: Nodes, inLink: boolean) => {
    const from = startOf(node)
    const to = endOf(node)
    if (from === undefined || to === undefined) return
    switch (node.type) {
      case 'code':
      case 'inlineCode':
        return // literal on GitHub
      case 'html':
        htmlItems(from, to)
        return
      case 'text':
        textItems(from, to, node.value, inLink)
        return
      case 'image':
      case 'imageReference': {
        const target =
          node.type === 'image' ? node.url : (definitions.get(node.identifier)?.url ?? '')
        const alt = node.alt ?? ''
        items.push(
          linkItem(
            from,
            to,
            text.slice(from, to),
            undefined,
            target,
            [
              { label: 'Remove', replacement: '' },
              ...(alt.trim() ? [{ label: 'Keep the alt text', replacement: alt }] : []),
            ],
            'image',
          ),
        )
        return
      }
      case 'link':
      case 'linkReference': {
        const target =
          node.type === 'link' ? node.url : (definitions.get(node.identifier)?.url ?? '')
        const written = text.slice(from, to)
        const first = node.children[0]
        const last = node.children[node.children.length - 1]
        const labelFrom = first ? startOf(first) : undefined
        const labelTo = last ? endOf(last) : undefined
        const fixes: CheckFix[] =
          written.startsWith('<') && node.type === 'link'
            ? [{ label: 'Unlink', replacement: node.url }]
            : written.startsWith('[')
              ? [
                  {
                    label: 'Unlink',
                    replacement:
                      labelFrom !== undefined && labelTo !== undefined
                        ? text.slice(labelFrom, labelTo)
                        : '',
                  },
                ]
              : []
        items.push(linkItem(from, to, written, plain(node), target, fixes))
        node.children.forEach((c) => visit(c, true))
        return
      }
      case 'definition':
        items.push(linkItem(from, to, text.slice(from, to), undefined, node.url, []))
        return
      default:
        if ('children' in node) (node as Parents).children.forEach((c) => visit(c, inLink))
    }
  }
  visit(tree, false)

  // Invisible characters as written, everywhere, code included
  for (const run of invisibleRuns(text)) {
    items.push(invisibleItem(run.from, run.to, text.slice(run.from, run.to)))
  }

  return items.sort((a, b) => a.from - b.from || a.to - b.to)
}

/** The text with one item's span replaced by a fix. */
export function applyFix(text: string, item: CheckItem, fix: CheckFix): string {
  return text.slice(0, item.from) + fix.replacement + text.slice(item.to)
}

/** Applies the first fix of every item of a rule at once, from the end so offsets hold. */
export function applyAll(text: string, items: readonly CheckItem[]): string {
  let out = text
  let limit = Infinity
  for (const item of [...items].sort((a, b) => b.from - a.from)) {
    const fix = item.fixes[0]
    if (!fix || item.to > limit) continue
    out = applyFix(out, item, fix)
    limit = item.from
  }
  return out
}

/** Items that need a look: everything except plain links. */
export function needsLook(items: readonly CheckItem[]): CheckItem[] {
  return items.filter((i) => i.level !== 'info')
}
