import type { Parser } from '@lezer/common'
import type { Hunk } from '../types'
import { languageOf, loadParser, type LanguageId } from './languages'
import { inSlices } from './scheduler'
import { readSource } from './source'
import type { Highlight, HighlightSource, LineTokens, SideTokens } from './types'

type Side = 'base' | 'head'
type Range = readonly [number, number]
type SideResult = SideTokens | 'large'

/** The tokens of the sides read at a commit, by commit, path, language and lines: the same blob is parsed once. */
const bySha = new Map<string, Promise<SideResult | undefined>>()
const BY_SHA_LIMIT = 200
/** The tokens of a whole file's diff, by its hunks: a file that scrolls back into view is coloured at once. */
const byHunks = new WeakMap<readonly Hunk[], Map<string, Promise<Highlight>>>()

/** Forgets every cached file, for tests. */
export function clearHighlightCache() {
  bySha.clear()
}

function remember(
  key: string,
  value: Promise<SideResult | undefined>,
): Promise<SideResult | undefined> {
  bySha.set(key, value)
  if (bySha.size > BY_SHA_LIMIT) bySha.delete(bySha.keys().next().value!)
  // A failure is not kept: the next mount tries again
  value.catch(() => bySha.delete(key))
  return value
}

/** The first and last line of each hunk on one side, leaving out a side a hunk has no lines on. */
function rangesOf(hunks: readonly Hunk[], side: Side): Range[] {
  return hunks.flatMap((hunk): Range[] => {
    const start = side === 'head' ? hunk.headStart : hunk.baseStart
    const count = side === 'head' ? hunk.headCount : hunk.baseCount
    return count > 0 ? [[start, start + count - 1]] : []
  })
}

const loadEngine = () => import('./engine')

async function tokenizeText(
  parser: Parser,
  text: string,
  ranges: readonly Range[],
  firstLine = 1,
): Promise<Map<number, LineTokens>> {
  const { tokenize } = await loadEngine()
  const job = tokenize(parser, text, ranges, firstLine)
  await inSlices(job.step)
  return job.lines
}

/** A side rebuilt from the hunks: each hunk's lines on that side, parsed on their own. */
async function fromHunks(parser: Parser, hunks: readonly Hunk[], side: Side): Promise<SideTokens> {
  const lines = new Map<number, LineTokens>()
  for (const hunk of hunks) {
    const shown = hunk.lines.filter((line) => line.kind !== (side === 'head' ? 'REMOVED' : 'ADDED'))
    const first = side === 'head' ? hunk.headStart : hunk.baseStart
    if (shown.length === 0) continue
    const text = shown.map((line) => line.text).join('\n')
    const parsed = await tokenizeText(parser, text, [[first, first + shown.length - 1]], first)
    for (const [number, tokens] of parsed) lines.set(number, tokens)
  }
  return lines
}

async function sideTokens(
  parser: Parser,
  language: LanguageId,
  hunks: readonly Hunk[],
  source: HighlightSource,
  side: Side,
): Promise<SideResult> {
  const ranges = rangesOf(hunks, side)
  if (ranges.length === 0) return new Map()
  const sha = side === 'head' ? source.head : source.mergeBase
  const path = side === 'head' ? source.path : (source.basePath ?? source.path)
  if (sha) {
    const key = [sha, path, language, ranges.join(';')].join('\n')
    const cached =
      bySha.get(key) ??
      remember(
        key,
        readSource(sha, path).then((read): SideResult | Promise<SideResult> | undefined =>
          read === undefined
            ? undefined
            : read.kind === 'large'
              ? ('large' as const)
              : tokenizeText(parser, read.text, ranges),
        ),
      )
    const result = await cached.catch(() => undefined)
    if (result !== undefined) return result
    // Not readable at that commit: parsed from the hunks, and read again next time
    bySha.delete(key)
  }
  return fromHunks(parser, hunks, side)
}

async function compute(hunks: readonly Hunk[], source: HighlightSource): Promise<Highlight> {
  const language = languageOf(source.path)
  if (!language) return { status: 'off' }
  // After the first paint and in idle time: the plain diff shows first
  await inSlices(() => true)
  try {
    const parser = await loadParser(language)
    const [base, head] = await Promise.all([
      sideTokens(parser, language, hunks, source, 'base'),
      sideTokens(parser, language, hunks, source, 'head'),
    ])
    if (base === 'large' || head === 'large') return { status: 'large' }
    return { status: 'done', base, head }
  } catch {
    return { status: 'failed' }
  }
}

/**
 * The colours of a file's diff (UX-14): its language by extension, its sides read whole at the diff's commits where
 * the server has them, otherwise the hunks' lines alone. The parser loads in its own chunk and runs in idle slices.
 */
export function highlightFile(hunks: readonly Hunk[], source: HighlightSource): Promise<Highlight> {
  const key = [source.path, source.basePath, source.change, source.head, source.mergeBase].join(
    '\n',
  )
  let files = byHunks.get(hunks)
  if (!files) byHunks.set(hunks, (files = new Map()))
  let result = files.get(key)
  if (!result) files.set(key, (result = compute(hunks, source)))
  return result
}
