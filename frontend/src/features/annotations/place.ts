import { buildCodeRef, formatCodeRef } from '../refs'
import { shownAs, type AnnotationFilter } from './filter'
import { kindSpec } from './registry'
import type {
  Annotation,
  AnnotationPage,
  AnnotationSourceState,
  FileAnnotations,
  Finding,
  KindCount,
  PlacedAnnotation,
  Severity,
  Tone,
} from './types'

/**
 * The zone id of an annotation's target, as `data-zone` names it and a reveal asks for. Findings, hints and GitHub
 * threads keep the ids the diff has always used (`finding:<key>:<n>`, `hint:<id>`, `thread:<id>`), every other kind is
 * its annotation id and the target's index.
 */
export function zoneId(annotation: Annotation, target: number): string {
  switch (annotation.kind) {
    case 'finding':
      return `finding:${annotation.owner.id}:${target}`
    case 'hint':
      return `hint:${annotation.owner.id}`
    case 'github-thread':
      return `thread:${annotation.owner.id}`
    default:
      return `${annotation.id}:${target}`
  }
}

function emptyFile(): FileAnnotations {
  return { lines: [], lost: [], file: [] }
}

/**
 * Each file's annotations under the filter (Q3, Q7): a target goes where its ref is at the head, a moved one at its
 * new lines. A zone target gone at the head is kept for its file's "lost" list, a gutter one is not shown. A target
 * the index cannot place (a symbol with no declaration) is in no file.
 */
export function annotationsByPath(
  items: readonly Annotation[],
  filter: AnnotationFilter,
): Map<string, FileAnnotations> {
  const out = new Map<string, FileAnnotations>()
  const fileOf = (path: string) => {
    let file = out.get(path)
    if (!file) out.set(path, (file = emptyFile()))
    return file
  }
  for (const annotation of items) {
    const shown = shownAs(filter, annotation)
    if (shown === 'off') continue
    const spec = kindSpec(annotation.kind)
    const surface = shown === 'zone' && spec.surfaces.includes('zone') ? 'zone' : 'gutter'
    annotation.targets.forEach((target, index) => {
      const item: PlacedAnnotation = {
        id: zoneId(annotation, index),
        annotation,
        target: index,
        surface,
      }
      const { state, at } = target.resolved
      if (state === 'LOST') {
        if (surface === 'zone' && target.ref.path) fileOf(target.ref.path).lost.push(item)
        return
      }
      if (state === 'UNRESOLVED' || !at?.path) return
      if (!at.lines) {
        fileOf(at.path).file.push(item)
        return
      }
      fileOf(at.path).lines.push({
        item,
        side: at.side,
        start: at.lines.start,
        end: at.lines.end,
      })
    })
  }
  return out
}

/** The annotations of one card: its own path's, and the base side's under its old path when it was renamed. */
export function annotationsOfFile(
  byPath: ReadonlyMap<string, FileAnnotations>,
  path: string,
  basePath: string | undefined,
): FileAnnotations {
  const own = byPath.get(path)
  if (!basePath || basePath === path) return own ?? emptyFile()
  const old = byPath.get(basePath)
  if (!old) return own ?? emptyFile()
  return {
    lines: [...(own?.lines ?? []), ...old.lines.filter((t) => t.side === 'BASE')],
    lost: [...(own?.lost ?? []), ...old.lost],
    file: own?.file ?? [],
  }
}

const SEVERITY_ORDER: Record<Severity, number> = { BLOCKER: 0, WARNING: 1, SUGGESTION: 2, NIT: 3 }
const TONE_ORDER: Record<Tone, number> = { danger: 0, attention: 1, accent: 2, neutral: 3, done: 4 }

export function severityOf(annotation: Annotation): Severity | undefined {
  return annotation.data.kind === 'finding' && annotation.kind === 'finding'
    ? annotation.data.severity
    : undefined
}

/** Zones and marks on one line, in the registry's order, findings by severity. */
export function compareAnnotations(a: Annotation, b: Annotation): number {
  const byKind = kindSpec(a.kind).order - kindSpec(b.kind).order
  if (byKind !== 0) return byKind
  const sa = severityOf(a)
  const sb = severityOf(b)
  if (sa && sb) return SEVERITY_ORDER[sa] - SEVERITY_ORDER[sb]
  return 0
}

/** The strongest of some tones: danger before attention before accent. */
export function strongestTone(tones: readonly Tone[]): Tone {
  return tones.reduce<Tone>((best, t) => (TONE_ORDER[t] < TONE_ORDER[best] ? t : best), 'done')
}

/**
 * Each file's tree badges under the filter: a count per kind that has a tree badge, an annotation counted once per
 * file however many of its targets are there, with the worst severity and the strongest tone.
 */
export function badgesByPath(
  items: readonly Annotation[],
  filter: AnnotationFilter,
): Map<string, KindCount[]> {
  const byPath = new Map<string, Map<string, KindCount>>()
  for (const annotation of items) {
    if (shownAs(filter, annotation) === 'off') continue
    const spec = kindSpec(annotation.kind)
    if (!spec.renderers.TreeBadge) continue
    const paths = new Set<string>()
    for (const target of annotation.targets) {
      const path =
        target.resolved.state === 'LOST' ? target.ref.path : (target.resolved.at ?? target.ref).path
      if (path && target.resolved.state !== 'UNRESOLVED') paths.add(path)
    }
    const severity = severityOf(annotation)
    for (const path of paths) {
      let kinds = byPath.get(path)
      if (!kinds) byPath.set(path, (kinds = new Map()))
      const count = kinds.get(annotation.kind)
      if (!count) {
        kinds.set(annotation.kind, {
          kind: annotation.kind,
          count: 1,
          ...(severity ? { worst: severity } : {}),
          tone: annotation.status.tone,
        })
        continue
      }
      count.count += 1
      if (severity && (!count.worst || SEVERITY_ORDER[severity] < SEVERITY_ORDER[count.worst])) {
        count.worst = severity
      }
      count.tone = strongestTone([count.tone, annotation.status.tone])
    }
  }
  const out = new Map<string, KindCount[]>()
  for (const [path, kinds] of byPath) {
    out.set(
      path,
      [...kinds.values()].sort((a, b) => kindSpec(a.kind).order - kindSpec(b.kind).order),
    )
  }
  return out
}

export type SourceStateWord = Exclude<AnnotationSourceState['state'], 'OK'>

/**
 * The state of the provider of a kind when it is not OK (§3.4): `OFF`, `NOT_RUN` or `FAILED`. Its kinds then say
 * nothing at this head, which is never "none". Undefined when every provider of the kind answered.
 */
export function kindState(
  page: AnnotationPage | undefined,
  kind: string,
): AnnotationSourceState | undefined {
  return page?.sources.find((s) => s.state !== 'OK' && s.kinds.includes(kind as never))
}

/** The providers that did not answer, in the page's order. */
export function unavailableSources(page: AnnotationPage | undefined): AnnotationSourceState[] {
  return (page?.sources ?? []).filter((s) => s.state !== 'OK')
}

/** Annotations per kind and per source on the whole page, before the filter, for the filter's counts. */
export function pageCounts(items: readonly Annotation[]): {
  kinds: Map<string, number>
  sources: Map<string, number>
} {
  const kinds = new Map<string, number>()
  const sources = new Map<string, number>()
  for (const a of items) {
    kinds.set(a.kind, (kinds.get(a.kind) ?? 0) + 1)
    sources.set(a.source, (sources.get(a.source) ?? 0) + 1)
  }
  return { kinds, sources }
}

/**
 * Findings `/findings` has and the page does not carry yet: one just added, or the page still on its way back after an
 * edit. Each is drawn from its anchors until the page has it (§3.4: the page is fetched again whenever the findings
 * are), as it was written. Once the page carries a finding, the page's resolution (moved, lost) is the one shown.
 */
export function findingsNotOnPage(
  page: AnnotationPage | undefined,
  findings: readonly Finding[] | undefined,
  head: string | undefined,
): Annotation[] {
  if (!page || !findings) return []
  // A provider that did not answer is said as such, never filled in from elsewhere
  if (kindState(page, 'finding')) return []
  const carried = new Set(page.items.filter((a) => a.kind === 'finding').map((a) => a.owner.id))
  const at = head ?? page.head
  const out: Annotation[] = []
  for (const f of findings) {
    if (carried.has(f.key) || f.anchors.length === 0) continue
    const targets = f.anchors.slice(0, 20).flatMap((a, n): Annotation['targets'] => {
      const ref = buildCodeRef({
        commit: a.commit,
        side: a.side,
        path: a.path,
        lines: { start: a.lines.start, end: a.lines.end },
      })
      if (!ref) return []
      const contract = {
        text: formatCodeRef(ref),
        commit: ref.commit,
        side: ref.side,
        path: a.path,
        lines: { start: a.lines.start, end: a.lines.end },
      }
      return [
        {
          ref: contract,
          role: n === 0 ? 'PRIMARY' : 'RELATED',
          resolved: {
            state: a.commit === at || a.side === 'BASE' ? 'CURRENT' : 'UNCHANGED',
            at: contract,
            inDiff: true,
          },
        },
      ]
    })
    if (targets.length === 0) continue
    out.push({
      id: `finding:${f.key}`,
      kind: 'finding',
      source: f.origin === 'HUMAN' ? 'USER' : 'AGENT',
      targets,
      title: f.title.slice(0, 200) || f.key,
      status: { state: f.status, tone: SEVERITY_TONE[f.severity] },
      data: { kind: 'finding', severity: f.severity, ...(f.fileId ? { fileId: f.fileId } : {}) },
      provenance: { commit: at, at: new Date(0).toISOString() },
      owner: { kind: 'finding', id: f.key },
    })
  }
  return out
}

const SEVERITY_TONE: Record<Severity, Tone> = {
  BLOCKER: 'danger',
  WARNING: 'attention',
  SUGGESTION: 'accent',
  NIT: 'neutral',
}
