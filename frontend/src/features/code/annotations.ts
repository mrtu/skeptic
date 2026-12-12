import {
  annotationsByPath,
  compareAnnotations,
  DEFAULT_FILTER,
  type AnnotationFilter,
  type AnnotationPage,
  type PlacedAnnotation,
} from '../annotations'

/** The annotations under one line of the code screen: a zone, a gutter mark, or both. */
export interface LineAnnotations {
  line: number
  items: PlacedAnnotation[]
}

/**
 * A PR's annotations on one file at the commit the code screen shows (REF-5, §3.4 "the code screen asks for one path"):
 * zones and gutter marks by line, as the diff draws them, the whole-file ones and the ones gone at the head.
 */
export interface CodeAnnotations {
  /** Which side of the PR the shown commit is: its head, its merge-base, or neither. */
  side: 'HEAD' | 'BASE' | undefined
  /** Zones by the line they sit under, in line order. */
  zones: LineAnnotations[]
  /** Gutter marks by line: every annotation the filter shows on the line, zones included. */
  marks: LineAnnotations[]
  /** Targets on the whole file, with no lines. */
  file: PlacedAnnotation[]
  /** Zone targets gone at the head (Q3): listed above the file. */
  lost: PlacedAnnotation[]
  /** How many annotations have a target here. */
  count: number
}

const EMPTY: CodeAnnotations = {
  side: undefined,
  zones: [],
  marks: [],
  file: [],
  lost: [],
  count: 0,
}

function byLine(map: Map<number, PlacedAnnotation[]>): LineAnnotations[] {
  return [...map]
    .sort(([a], [b]) => a - b)
    .map(([line, items]) => ({
      line,
      items: [...items].sort((a, b) => compareAnnotations(a.annotation, b.annotation)),
    }))
}

/**
 * Places a page's annotations on `path` at `sha`: the head side's when `sha` is the page's head, the base side's when it
 * is its merge-base, nothing at any other commit (the page resolves its refs at its head only). A target sits under the
 * last line of its range, as in the diff. The filter's defaults apply (Q7): graph notes and findings as zones, signals
 * and overlay notes as gutter marks.
 */
export function codeAnnotations(
  page: AnnotationPage | undefined,
  path: string,
  sha: string,
  filter: AnnotationFilter = DEFAULT_FILTER,
): CodeAnnotations {
  if (!page) return EMPTY
  const side = sha === page.head ? 'HEAD' : sha === page.mergeBase ? 'BASE' : undefined
  if (!side) return { ...EMPTY }
  const file = annotationsByPath(page.items, filter).get(path)
  if (!file) return { ...EMPTY, side }
  const zones = new Map<number, PlacedAnnotation[]>()
  const marks = new Map<number, PlacedAnnotation[]>()
  const ids = new Set<string>()
  for (const target of file.lines) {
    if (target.side !== side) continue
    const push = (map: Map<number, PlacedAnnotation[]>) =>
      map.set(target.end, [...(map.get(target.end) ?? []), target.item])
    push(marks)
    if (target.item.surface === 'zone') push(zones)
    ids.add(target.item.annotation.id)
  }
  // Lost and whole-file targets are the head's: the merge-base side never shows them
  const lost = side === 'HEAD' ? file.lost : []
  const whole = side === 'HEAD' ? file.file : []
  for (const item of [...lost, ...whole]) ids.add(item.annotation.id)
  return {
    side,
    zones: byLine(zones),
    marks: byLine(marks),
    file: whole,
    lost,
    count: ids.size,
  }
}
