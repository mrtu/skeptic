import type { Anchor, DiffLine, Finding, Hint, Hunk, ReviewThread, Severity, Side } from '../types'

/** Something shown in place under a diff line: a finding, a hint or a GitHub review thread. */
export type ZoneItem =
  | { kind: 'finding'; id: string; finding: Finding; anchor: Anchor }
  | { kind: 'hint'; id: string; hint: Hint; anchor: Anchor }
  | { kind: 'thread'; id: string; thread: ReviewThread }

/** Where an item wants to be: a line range on one side of one file. */
export interface ZoneTarget {
  item: ZoneItem
  side: Side
  start: number
  end: number
}

export interface PlacedZones {
  /** Items by slot key (see {@link slotKey}), in display order. */
  bySlot: Map<string, ZoneItem[]>
  /** Items whose lines are not part of the diff, shown above the file's hunks. */
  unplaced: ZoneItem[]
}

const SEVERITY_ORDER: Record<Severity, number> = { BLOCKER: 0, WARNING: 1, SUGGESTION: 2, NIT: 3 }
const KIND_ORDER: Record<ZoneItem['kind'], number> = { finding: 0, hint: 1, thread: 2 }

export function slotKey(side: Side, line: number): string {
  return `${side}:${line}`
}

/** The slots a diff line occupies: a context line sits on both sides. */
export function slotsOf(line: DiffLine): string[] {
  const slots: string[] = []
  if (line.kind !== 'ADDED' && line.baseLine !== undefined)
    slots.push(slotKey('BASE', line.baseLine))
  if (line.kind !== 'REMOVED' && line.headLine !== undefined)
    slots.push(slotKey('HEAD', line.headLine))
  return slots
}

/** Every finding anchor, anchored hint and thread that points into `path`. */
export function targetsForPath(
  path: string,
  findings: readonly Finding[],
  hints: readonly Hint[],
  threads: readonly ReviewThread[],
): ZoneTarget[] {
  const targets: ZoneTarget[] = []
  for (const finding of findings) {
    finding.anchors.forEach((anchor, index) => {
      if (anchor.path !== path) return
      targets.push({
        item: { kind: 'finding', id: `finding:${finding.key}:${index}`, finding, anchor },
        side: anchor.side,
        start: anchor.lines.start,
        end: anchor.lines.end,
      })
    })
  }
  for (const hint of hints) {
    const anchor = hint.anchor
    if (!anchor || anchor.path !== path) continue
    targets.push({
      item: { kind: 'hint', id: `hint:${hint.id}`, hint, anchor },
      side: anchor.side,
      start: anchor.lines.start,
      end: anchor.lines.end,
    })
  }
  for (const thread of threads) {
    if (thread.path !== path) continue
    targets.push({
      item: { kind: 'thread', id: `thread:${thread.id}`, thread },
      side: thread.side ?? 'HEAD',
      start: thread.line,
      end: thread.line,
    })
  }
  return targets
}

function compareItems(a: ZoneItem, b: ZoneItem): number {
  const byKind = KIND_ORDER[a.kind] - KIND_ORDER[b.kind]
  if (byKind !== 0) return byKind
  if (a.kind === 'finding' && b.kind === 'finding') {
    return SEVERITY_ORDER[a.finding.severity] - SEVERITY_ORDER[b.finding.severity]
  }
  return 0
}

/**
 * Puts each target under the last line of its range that the diff shows, like GitHub puts a comment
 * under the last line of its selection. Targets with no line in the diff are returned as unplaced.
 */
export function placeZones(hunks: readonly Hunk[], targets: readonly ZoneTarget[]): PlacedZones {
  const shown = { BASE: new Set<number>(), HEAD: new Set<number>() }
  for (const hunk of hunks) {
    for (const line of hunk.lines) {
      if (line.kind !== 'ADDED' && line.baseLine !== undefined) shown.BASE.add(line.baseLine)
      if (line.kind !== 'REMOVED' && line.headLine !== undefined) shown.HEAD.add(line.headLine)
    }
  }

  const bySlot = new Map<string, ZoneItem[]>()
  const unplaced: ZoneItem[] = []
  for (const target of targets) {
    const lines = shown[target.side]
    let at: number | undefined
    for (let line = target.end; line >= target.start; line--) {
      if (lines.has(line)) {
        at = line
        break
      }
    }
    if (at === undefined) {
      unplaced.push(target.item)
      continue
    }
    const key = slotKey(target.side, at)
    const items = bySlot.get(key) ?? []
    items.push(target.item)
    bySlot.set(key, items)
  }
  for (const items of bySlot.values()) items.sort(compareItems)
  unplaced.sort(compareItems)
  return { bySlot, unplaced }
}

export interface FindingSummary {
  count: number
  worst: Severity
}

/**
 * Findings per path, counting a finding once per file however many anchors it has there, with the
 * worst severity among them.
 */
export function findingSummaryByPath(findings: readonly Finding[]): Map<string, FindingSummary> {
  const summaries = new Map<string, FindingSummary>()
  for (const finding of findings) {
    const paths = new Set(finding.anchors.map((anchor) => anchor.path))
    for (const path of paths) {
      const current = summaries.get(path)
      if (!current) {
        summaries.set(path, { count: 1, worst: finding.severity })
      } else {
        current.count += 1
        if (SEVERITY_ORDER[finding.severity] < SEVERITY_ORDER[current.worst]) {
          current.worst = finding.severity
        }
      }
    }
  }
  return summaries
}
