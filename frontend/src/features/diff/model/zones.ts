import {
  compareAnnotations,
  type FileAnnotations,
  type LineTarget,
  type PlacedAnnotation,
} from '../../annotations'
import type { DiffLine, Hunk, Side } from '../types'

/** What sits under a diff line, or in its gutter: one target of an annotation (REF-3). */
export type ZoneItem = PlacedAnnotation
/** Where a target wants to be: a line range on one side of one file. */
export type ZoneTarget = LineTarget

export interface PlacedZones {
  /** Zones by slot key (see {@link slotKey}), in display order. */
  bySlot: Map<string, ZoneItem[]>
  /** Gutter marks by slot key: every annotation the filter shows on the line, zones included (§3.2). */
  marks: Map<string, ZoneItem[]>
  /** Zones whose lines are not part of the diff, shown above the file's hunks. */
  unplaced: ZoneItem[]
  /** Zones gone at the head (Q3), shown above the file's hunks, labelled lost. */
  lost: ZoneItem[]
  /** Annotations on the whole file, with no lines. */
  file: ZoneItem[]
}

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

const byOrder = (a: ZoneItem, b: ZoneItem) => compareAnnotations(a.annotation, b.annotation)

function push(map: Map<string, ZoneItem[]>, key: string, item: ZoneItem) {
  const items = map.get(key)
  if (items) items.push(item)
  else map.set(key, [item])
}

/**
 * Puts each target under the last line of its range that the diff shows, like GitHub puts a comment under the last
 * line of its selection: a zone there and a gutter mark on that line. A zone with no line in the diff is unplaced, a
 * gutter mark with none is not shown.
 */
export function placeZones(
  hunks: readonly Hunk[],
  annotations: FileAnnotations | readonly ZoneTarget[],
): PlacedZones {
  const file: FileAnnotations = Array.isArray(annotations)
    ? { lines: [...annotations], lost: [], file: [] }
    : (annotations as FileAnnotations)
  const shown = { BASE: new Set<number>(), HEAD: new Set<number>() }
  for (const hunk of hunks) {
    for (const line of hunk.lines) {
      if (line.kind !== 'ADDED' && line.baseLine !== undefined) shown.BASE.add(line.baseLine)
      if (line.kind !== 'REMOVED' && line.headLine !== undefined) shown.HEAD.add(line.headLine)
    }
  }

  const bySlot = new Map<string, ZoneItem[]>()
  const marks = new Map<string, ZoneItem[]>()
  const unplaced: ZoneItem[] = []
  for (const target of file.lines) {
    const lines = shown[target.side]
    let at: number | undefined
    for (let line = target.end; line >= target.start; line--) {
      if (lines.has(line)) {
        at = line
        break
      }
    }
    if (at === undefined) {
      if (target.item.surface === 'zone') unplaced.push(target.item)
      continue
    }
    const key = slotKey(target.side, at)
    push(marks, key, target.item)
    if (target.item.surface === 'zone') push(bySlot, key, target.item)
  }
  for (const items of bySlot.values()) items.sort(byOrder)
  for (const items of marks.values()) items.sort(byOrder)
  unplaced.sort(byOrder)
  return {
    bySlot,
    marks,
    unplaced,
    lost: [...file.lost].sort(byOrder),
    file: [...file.file].sort(byOrder),
  }
}

export const NO_ZONES: PlacedZones = placeZones([], [])
