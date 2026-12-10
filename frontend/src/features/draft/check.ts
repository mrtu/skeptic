/**
 * The pre-post check (UX §5): what GitHub would do with the text that the sanitised preview hides. Agent text came
 * from a run over untrusted PR content, so this is the guard against posting injected content under the user's
 * name. Each item names the span it found, why it matters, and the mechanical fixes, if any.
 *
 * Text in code spans and fenced code blocks is literal on GitHub, so tags, mentions, links and images there are not
 * flagged. Invisible characters are flagged everywhere, code included.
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

/** Zero-width, joiners, bidi embeddings, overrides and isolates, the word joiner family and the BOM. */
const INVISIBLE = /[\u00AD\u061C\u180E\u200B-\u200F\u202A-\u202E\u2060-\u2064\u2066-\u2069\uFEFF]+/g
const BIDI = /[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]/

const NAMES: Record<number, string> = {
  0x00ad: 'soft hyphen',
  0x061c: 'Arabic letter mark',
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
  0xfeff: 'zero-width no-break space',
}

/** `U+202E right-to-left override`, for each code point of an invisible run. */
export function describeInvisible(text: string): string {
  return [...text]
    .map((ch) => {
      const code = ch.codePointAt(0) ?? 0
      return `U+${code.toString(16).toUpperCase().padStart(4, '0')} ${NAMES[code] ?? 'invisible'}`
    })
    .join(', ')
}

type Range = [number, number]

/** Fenced code blocks and inline code spans, where GitHub shows text as written. */
export function codeRanges(text: string): Range[] {
  const ranges: Range[] = []
  // Fenced blocks: an opening fence of three or more backticks or tildes, to a closing fence of the same kind and at
  // least the same length, or to the end
  const lines = text.split('\n')
  let offset = 0
  let open: { char: string; length: number; from: number } | undefined
  for (const line of lines) {
    const fence = /^ {0,3}(`{3,}|~{3,})/.exec(line)
    if (open) {
      if (
        fence &&
        fence[1][0] === open.char &&
        fence[1].length >= open.length &&
        line.trim() === fence[1]
      ) {
        ranges.push([open.from, offset + line.length])
        open = undefined
      }
    } else if (fence && !(fence[1][0] === '`' && line.slice(fence[0].length).includes('`'))) {
      open = { char: fence[1][0], length: fence[1].length, from: offset }
    }
    offset += line.length + 1
  }
  if (open) ranges.push([open.from, text.length])

  // Inline spans outside the blocks: a run of N backticks to the next run of exactly N, within a paragraph
  const inBlock = (at: number) => ranges.some(([a, b]) => at >= a && at < b)
  const spans: Range[] = []
  const run = /`+/g
  let match: RegExpExecArray | null
  while ((match = run.exec(text))) {
    if (inBlock(match.index)) continue
    const ticks = match[0].length
    const close = new RegExp(`(?<!\`)\`{${ticks}}(?!\`)`, 'g')
    close.lastIndex = match.index + ticks
    const end = close.exec(text)
    if (!end) continue
    const between = text.slice(match.index + ticks, end.index)
    if (/\n[ \t]*\n/.test(between)) continue
    spans.push([match.index, end.index + ticks])
    run.lastIndex = end.index + ticks
  }
  return [...ranges, ...spans].sort((a, b) => a[0] - b[0])
}

/** The text with the given ranges blanked out, offsets unchanged. */
function mask(text: string, ranges: readonly Range[]): string {
  let out = ''
  let at = 0
  for (const [from, to] of ranges) {
    if (from < at) continue
    out += text.slice(at, from) + text.slice(from, to).replace(/[^\n]/g, ' ')
    at = to
  }
  return out + text.slice(at)
}

function overlaps(ranges: readonly Range[], from: number, to: number): boolean {
  return ranges.some(([a, b]) => from < b && to > a)
}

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
  return url?.hostname.toLowerCase()
}

/** A link's text that looks like a domain or URL, for spotting a link that says one place and goes to another. */
const LOOKS_LIKE_URL = /^(?:[a-z][a-z0-9+.-]*:\/\/)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?:[/:?#]\S*)?$/i

function linkItem(
  from: number,
  to: number,
  written: string,
  label: string | undefined,
  rawTarget: string,
  fixes: CheckFix[],
): CheckItem {
  const target = rawTarget.replace(/^<|>$/g, '')
  const url = absolute(target)
  const notes: string[] = []
  let level: CheckLevel = 'info'
  if (!url) {
    notes.push('A relative target: on GitHub it resolves against the PR page')
  } else if (!SAFE_PROTOCOLS.has(url.protocol)) {
    level = 'danger'
    notes.push(`A ${url.protocol.replace(/:$/, '')} link`)
  }
  const text = label?.trim()
  if (text && LOOKS_LIKE_URL.test(text)) {
    const shown = host(text)
    const real = url?.hostname.toLowerCase()
    if (shown && real && shown !== real) {
      level = level === 'danger' ? 'danger' : 'warning'
      notes.push(`It says ${shown} but goes to ${real}`)
    }
  }
  return {
    rule: 'link',
    level,
    from,
    to,
    text: written,
    target,
    detail: notes.length > 0 ? notes.join('. ') : 'Goes to the target below',
    fixes,
  }
}

const INLINE_LINK =
  /(!?)\[((?:\\.|[^[\]\\]|\[[^[\]]*\])*)\]\(\s*(<[^<>\n]*>|(?:\\.|[^\s()\\]|\([^\s()]*\))*)(?:\s+(?:"[^"\n]*"|'[^'\n]*'|\([^()\n]*\)))?\s*\)/g
const REFERENCE_DEF = /^ {0,3}\[([^\]\n]+)\]:[ \t]*(<[^<>\n]*>|\S+)[^\n]*$/gm
const AUTOLINK = /<([a-z][a-z0-9+.-]{1,31}:[^\s<>]*)>/gi
const BARE_URL = /(?<![\w/@.])(?:https?:\/\/|www\.)[^\s<>]*[^\s<>.,:;"')\]*_~?!]/gi
const HTML_COMMENT = /<!--[\s\S]*?(?:-->|$)/g
const HTML_TAG = /<\/?([a-z][a-z0-9-]*)(?:\s[^<>]*)?\/?>/gi
const MENTION =
  /(?<![\w`@/.-])@([a-z0-9](?:[a-z0-9]|-(?=[a-z0-9])){0,38})(\/[a-z0-9](?:[a-z0-9_.-]*[a-z0-9_-])?)?/gi

/** Runs every rule over one text. Items come back in the order they appear. */
export function checkText(text: string): CheckItem[] {
  const items: CheckItem[] = []
  const code = codeRanges(text)
  let scan = mask(text, code)

  // HTML comments first: GitHub hides them, and whatever is inside goes with them
  const comments: Range[] = []
  for (const m of scan.matchAll(HTML_COMMENT)) {
    const from = m.index
    const to = from + m[0].length
    comments.push([from, to])
    const closed = m[0].endsWith('-->') && m[0].length >= 7
    items.push({
      rule: 'html-comment',
      level: 'danger',
      from,
      to,
      text: text.slice(from, to),
      detail: closed
        ? 'GitHub hides it: whatever is inside is posted but not shown'
        : 'An HTML comment with no end: GitHub hides everything after it',
      fixes: [{ label: 'Remove', replacement: '' }],
    })
  }
  scan = mask(scan, comments)

  // Images and links, then autolinks and bare URLs outside them
  const linked: Range[] = []
  for (const m of scan.matchAll(INLINE_LINK)) {
    const from = m.index
    const to = from + m[0].length
    linked.push([from, to])
    const written = text.slice(from, to)
    const label = text.slice(from + m[1].length + 1, from + m[1].length + 1 + m[2].length)
    const target = m[3]
    if (m[1] === '!') {
      const where = host(target.replace(/^<|>$/g, ''))
      items.push({
        rule: 'image',
        level: 'warning',
        from,
        to,
        text: written,
        target: target.replace(/^<|>$/g, ''),
        detail: where
          ? `GitHub loads it from ${where} for everyone who reads the PR`
          : 'GitHub loads it for everyone who reads the PR',
        fixes: [
          { label: 'Remove', replacement: '' },
          ...(label.trim() ? [{ label: 'Keep the alt text', replacement: label }] : []),
        ],
      })
    } else {
      items.push(
        linkItem(from, to, written, label, target, [{ label: 'Unlink', replacement: label }]),
      )
    }
  }
  for (const m of scan.matchAll(REFERENCE_DEF)) {
    const from = m.index
    const to = from + m[0].length
    linked.push([from, to])
    items.push(linkItem(from, to, text.slice(from, to), undefined, m[2], []))
  }
  for (const m of scan.matchAll(AUTOLINK)) {
    const from = m.index
    const to = from + m[0].length
    if (overlaps(linked, from, to)) continue
    linked.push([from, to])
    items.push(
      linkItem(from, to, text.slice(from, to), undefined, m[1], [
        { label: 'Unlink', replacement: m[1] },
      ]),
    )
  }

  // Tags outside links: GitHub renders the ones it allows and hides the rest
  for (const m of scan.matchAll(HTML_TAG)) {
    const from = m.index
    const to = from + m[0].length
    if (overlaps(linked, from, to)) continue
    linked.push([from, to])
    const name = m[1].toLowerCase()
    const image = name === 'img' || name === 'picture' || name === 'source'
    const src = image ? /\ssrc\s*=\s*["']?([^"'\s>]+)/i.exec(m[0])?.[1] : undefined
    items.push({
      rule: image ? 'image' : 'html-tag',
      level: 'warning',
      from,
      to,
      text: m[0],
      ...(src ? { target: src } : {}),
      detail: image
        ? 'GitHub renders the image and loads it for everyone who reads the PR'
        : `GitHub renders <${name}> as HTML or hides it, so the text may not read as written`,
      fixes: [
        { label: 'Remove', replacement: '' },
        { label: 'Show as text', replacement: `\`${m[0].replace(/`/g, '')}\`` },
      ],
    })
  }

  // Bare URLs outside links and tags: GitHub links them
  for (const m of scan.matchAll(BARE_URL)) {
    const from = m.index
    const to = from + m[0].length
    if (overlaps(linked, from, to)) continue
    linked.push([from, to])
    const target = m[0].startsWith('www.') ? `http://${m[0]}` : m[0]
    items.push(linkItem(from, to, text.slice(from, to), undefined, target, []))
  }

  // Mentions outside links and tags: they notify people
  for (const m of scan.matchAll(MENTION)) {
    const from = m.index
    const to = from + m[0].length
    if (overlaps(linked, from, to)) continue
    const team = m[2] !== undefined
    items.push({
      rule: 'mention',
      level: 'warning',
      from,
      to,
      text: m[0],
      detail: team
        ? `Notifies everyone in the ${m[0]} team`
        : `Notifies ${m[0]} when the review is posted`,
      fixes: [{ label: 'Put in code', replacement: `\`${m[0]}\`` }],
    })
  }

  // Invisible characters everywhere, code included
  for (const m of text.matchAll(INVISIBLE)) {
    const from = m.index
    const to = from + m[0].length
    const bidi = BIDI.test(m[0])
    items.push({
      rule: 'invisible',
      level: bidi ? 'danger' : 'warning',
      from,
      to,
      text: m[0],
      detail: bidi
        ? 'A bidi control: it can make the text read differently from what it says'
        : 'Not visible on GitHub, but posted',
      fixes: [{ label: 'Remove', replacement: '' }],
    })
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
