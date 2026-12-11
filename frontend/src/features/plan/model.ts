import type { components } from '../../api/schema'
import type { Severity, SeverityCounts } from '../../ui'
import type { ChangeKind, SymbolLocation } from '../flow'

type Schemas = components['schemas']
export type Plan = Schemas['Plan']
export type ReviewUnit = Schemas['ReviewUnit']
export type UnitBundle = Schemas['UnitBundle']
export type Signal = Schemas['Signal']
export type Story = Schemas['Story']
export type StoryNode = Schemas['StoryNode']
export type Finding = Schemas['Finding']
export type Hint = Schemas['Hint']
export type Anchor = Schemas['Anchor']

/** How complete one answer of a bundle is (ANA-2's `Coverage`). Only COMPLETE lets an empty list mean "none". */
export type Coverage =
  'COMPLETE' | 'TRUNCATED' | 'INDEX_NOT_READY' | 'NOT_RECORDED' | 'NOT_SEARCHED'

/** The answers a bundle names in `coverage`. */
export type Answer = 'callers' | 'entryPoints' | 'callees' | 'graphDiff' | 'tests'

const COVERAGES: readonly string[] = [
  'COMPLETE',
  'TRUNCATED',
  'INDEX_NOT_READY',
  'NOT_RECORDED',
  'NOT_SEARCHED',
]

/** The coverage of one answer. Unknown when the bundle does not say, which never reads as complete. */
export function coverageOf(bundle: UnitBundle | undefined, answer: Answer): Coverage | 'UNKNOWN' {
  const value = bundle?.coverage?.[answer]
  return value && COVERAGES.includes(value) ? (value as Coverage) : 'UNKNOWN'
}

/** Why a list may be short, as words after its count. */
export const COVERAGE_WORDS: Record<Exclude<Coverage, 'COMPLETE'> | 'UNKNOWN', string> = {
  TRUNCATED: 'cut at a limit',
  INDEX_NOT_READY: 'index not ready',
  NOT_RECORDED: 'not recorded by the index',
  NOT_SEARCHED: 'not searched',
  UNKNOWN: 'not known',
}

/** What a tooltip says of each coverage. */
export const COVERAGE_MEANING: Record<Exclude<Coverage, 'COMPLETE'> | 'UNKNOWN', string> = {
  TRUNCATED: 'The search stopped at a limit, so more may exist than are listed',
  INDEX_NOT_READY: 'The index of the side searched was not ready, so nothing was searched',
  NOT_RECORDED: 'The index records nothing this search needs, so the list may be missing items',
  NOT_SEARCHED: 'The symbol was past the most the analysis searches',
  UNKNOWN: 'The plan does not say how complete this list is',
}

/** A count and what it means: "2", "none", "50+ (cut at a limit)" or "unknown (index not ready)". */
export interface Counted {
  text: string
  /** Set when the list may be missing items: the coverage, for its tooltip. */
  incomplete?: Exclude<Coverage, 'COMPLETE'> | 'UNKNOWN'
}

export function counted(count: number, coverage: Coverage | 'UNKNOWN'): Counted {
  if (coverage === 'COMPLETE') return { text: count === 0 ? 'none' : String(count) }
  const words = COVERAGE_WORDS[coverage]
  if (count === 0) return { text: `unknown, ${words}`, incomplete: coverage }
  return {
    text: coverage === 'TRUNCATED' ? `${count}+, ${words}` : `${count}, ${words}`,
    incomplete: coverage,
  }
}

/** The Flow view's three change kinds from the plan's (added, removed, body, signature and the others). */
export function flowChangeKind(kinds: readonly string[] | undefined): ChangeKind {
  const lower = (kinds ?? []).map((k) => k.toLowerCase())
  if (lower.includes('added')) return 'added'
  if (lower.includes('removed')) return 'deleted'
  return lower.length > 0 ? 'modified' : 'unchanged'
}

/** Change kinds per symbol over every unit, for the Flow view. */
export function flowChangeKinds(units: readonly ReviewUnit[]): Record<string, ChangeKind> {
  const out: Record<string, ChangeKind> = {}
  for (const unit of units) {
    for (const [id, kinds] of Object.entries(unit.bundle?.changeKinds ?? {})) {
      out[id] = flowChangeKind(kinds)
    }
    for (const s of unit.bundle?.symbols ?? []) out[s.id] ??= flowChangeKind(s.changeKinds)
  }
  return out
}

/** Head-side symbol ranges over every unit, for the Flow view's findings and its jumps into the diff. */
export function symbolLocations(units: readonly ReviewUnit[]): Record<string, SymbolLocation> {
  const out: Record<string, SymbolLocation> = {}
  for (const unit of units) {
    for (const s of unit.bundle?.symbols ?? []) {
      if (s.side === 'BASE') continue
      out[s.id] =
        s.startLine !== undefined && s.endLine !== undefined
          ? { path: s.path, lines: { start: s.startLine, end: s.endLine } }
          : { path: s.path }
    }
  }
  return out
}

/** Where a symbol of a unit is, with its side: removed symbols are at the merge-base. */
export function symbolSite(
  unit: ReviewUnit,
  symbol: string,
): { path: string; side: 'BASE' | 'HEAD'; start: number; end: number } | undefined {
  const s = unit.bundle?.symbols?.find((x) => x.id === symbol)
  if (!s || s.startLine === undefined) return undefined
  return { path: s.path, side: s.side ?? 'HEAD', start: s.startLine, end: s.endLine ?? s.startLine }
}

/** The unit a symbol belongs to, the first by position. */
export function unitOfSymbol(
  units: readonly ReviewUnit[],
  symbol: string | undefined,
): ReviewUnit | undefined {
  if (!symbol) return undefined
  return units.find((u) => u.symbols.includes(symbol))
}

const OPEN = new Set<Finding['status']>(['OPEN', 'REGRESSED'])

function primaryAnchor(finding: Finding): Anchor | undefined {
  return finding.anchors.find((a) => a.role === 'PRIMARY') ?? finding.anchors[0]
}

/** The line ranges a unit knows in a file on one side: its symbols' and its hunks'. */
function rangesIn(unit: ReviewUnit, path: string, side: Anchor['side']) {
  const out: { start: number; end: number }[] = []
  for (const s of unit.bundle?.symbols ?? []) {
    if (s.path !== path || s.startLine === undefined) continue
    if ((s.side ?? 'HEAD') !== side) continue
    out.push({ start: s.startLine, end: s.endLine ?? s.startLine })
  }
  for (const h of unit.bundle?.hunks ?? []) {
    if (h.path !== path) continue
    const start = side === 'HEAD' ? h.headStart : h.baseStart
    const count = side === 'HEAD' ? h.headCount : h.baseCount
    if (start === undefined || count === undefined || count === 0) continue
    out.push({ start, end: start + count - 1 })
  }
  return out
}

/**
 * The open findings of each unit. `ReviewUnit` carries no finding list (UI-8), so a finding goes to the units whose
 * symbols or hunks hold its primary anchor's line, or failing that to the units of its file that know no lines there.
 */
export function findingsByUnit(
  units: readonly ReviewUnit[],
  findings: readonly Finding[],
): Map<string, Finding[]> {
  const out = new Map<string, Finding[]>(units.map((u) => [u.id, []]))
  for (const finding of findings) {
    if (!OPEN.has(finding.status)) continue
    const anchor = primaryAnchor(finding)
    if (!anchor) continue
    const inFile = units.filter((u) => u.paths.includes(anchor.path))
    const holding = inFile.filter((u) =>
      rangesIn(u, anchor.path, anchor.side).some(
        (r) => anchor.lines.start <= r.end && anchor.lines.end >= r.start,
      ),
    )
    const owners =
      holding.length > 0
        ? holding
        : inFile.filter(
            (u) =>
              rangesIn(u, anchor.path, 'HEAD').length === 0 &&
              rangesIn(u, anchor.path, 'BASE').length === 0,
          )
    for (const u of owners) out.get(u.id)!.push(finding)
  }
  return out
}

export function severityCounts(findings: readonly Finding[]): SeverityCounts {
  const counts: Partial<Record<Severity, number>> = {}
  for (const f of findings) counts[f.severity] = (counts[f.severity] ?? 0) + 1
  return counts as SeverityCounts
}

/**
 * The files of a unit whose symbols the plan could not name, because an index side was not ready or skipped them
 * (ANA-2's bundle note). Empty when its symbols are known.
 */
export function unknownSymbolFiles(unit: ReviewUnit): string[] {
  if (unit.symbols.length > 0) return []
  const out: string[] = []
  for (const note of unit.bundle?.notes ?? []) {
    const match = /^symbols unknown for (.+): an index side is not ready/.exec(note)
    if (match) out.push(match[1])
  }
  if (out.length === 0) {
    const coverage = Object.values(unit.bundle?.coverage ?? {})
    if (coverage.includes('INDEX_NOT_READY')) return [...unit.paths]
  }
  return out
}

/** The bundle's notes, less the ones shown as "symbols unavailable". */
export function otherNotes(unit: ReviewUnit): string[] {
  return (unit.bundle?.notes ?? []).filter((n) => !n.startsWith('symbols unknown for '))
}

/** A risk as shown: one decimal. */
export function formatRisk(risk: number): string {
  return Number.isFinite(risk) ? risk.toFixed(1) : '-'
}

/** The risk formula term by term (DESIGN §6.6), for the risk's tooltip. */
export function riskTerms(unit: ReviewUnit): string {
  const r = unit.bundle?.risk
  if (!r) return `Risk ${formatRisk(unit.risk)}`
  const terms: [string, number | undefined, number][] = [
    ['layer', r.layer, 1],
    ['callers', r.callers, 1],
    ['entry points', r.entryPoints, 1],
    ['signals', r.signals, 1],
    ['no test', r.noTest, 1],
    ['test or docs only', r.testOrDocsOnly, -1],
  ]
  const parts = terms
    .filter(([, v]) => v !== undefined && v !== 0)
    .map(([name, v, sign]) => `${sign < 0 ? '−' : '+'} ${formatRisk(v!)} ${name}`)
  return `Risk ${formatRisk(r.total ?? unit.risk)} = ${parts.join(' ').replace(/^\+ /, '')}`
}

/** A file's name, for a compact `name:line` link. */
export function fileName(path: string): string {
  return path.slice(path.lastIndexOf('/') + 1)
}

/** A story's call tree with each node's depth, in the preorder the plan sends. */
export function treeRows(story: Story): { node: StoryNode; depth: number }[] {
  const depth = new Map<number, number>()
  return story.tree.map((node) => {
    const d = node.parent === undefined ? 0 : (depth.get(node.parent) ?? 0) + 1
    depth.set(node.index, d)
    return { node, depth: d }
  })
}

/** The agent's intent hints on a story's units: its subtitle (explain-mode.md, Q1). */
export function storyIntent(story: Story, hints: readonly Hint[]): Hint | undefined {
  return hints.find(
    (h) => h.kind === 'INTENT' && h.state !== 'dismissed' && h.unit && story.units.includes(h.unit),
  )
}

/** The plan's head is not the PR's latest: the plan is behind. */
export function planIsBehind(plan: Plan, head: string | undefined): boolean {
  return head !== undefined && plan.head !== head
}

/** Hint kinds in the order the Hints section lists them. */
export const HINT_ORDER: readonly Hint['kind'][] = [
  'INTENT',
  'RISK',
  'QUESTION',
  'USE_CASE',
  'TEST_GAP',
]
