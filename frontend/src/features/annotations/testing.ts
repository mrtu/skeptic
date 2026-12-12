// Builders for tests: annotations shaped as `GET /api/prs/{n}/annotations` serves them
import { codeRef } from '../../mocks/annotations'
import type {
  Annotation,
  AnnotationData,
  AnnotationTarget,
  ResolvedRef,
  Severity,
  Side,
  Tone,
} from './types'

export const TEST_HEAD = 'a'.repeat(40)
export const TEST_OLD = 'b'.repeat(40)

type Data = AnnotationData

/** A target on lines of a file at the head, current unless `resolved` says otherwise. */
export function linesTarget(
  path: string,
  side: Side,
  start: number,
  end = start,
  options: {
    role?: AnnotationTarget['role']
    resolved?: Partial<ResolvedRef>
    commit?: string
  } = {},
): AnnotationTarget {
  const ref = codeRef(options.commit ?? TEST_HEAD, side, { path, lines: [start, end] })
  return {
    ref,
    role: options.role ?? 'PRIMARY',
    resolved: { state: 'CURRENT', at: ref, inDiff: true, ...options.resolved },
  }
}

/** A target on a symbol whose declaration the index knows, or not (`at` undefined). */
export function symbolTarget(
  symbol: string,
  at?: { path: string; start: number; end?: number },
): AnnotationTarget {
  const ref = codeRef(TEST_HEAD, 'HEAD', { symbol })
  return {
    ref,
    role: 'PRIMARY',
    resolved: at
      ? {
          state: 'CURRENT',
          at: codeRef(TEST_HEAD, 'HEAD', {
            symbol,
            path: at.path,
            lines: [at.start, at.end ?? at.start],
          }),
          inDiff: true,
        }
      : {
          state: 'UNRESOLVED',
          inDiff: false,
          reason: 'The index has no declaration of this symbol',
        },
  }
}

const DEFAULT_DATA: Record<string, Data> = {
  finding: { kind: 'finding', severity: 'WARNING' },
  hint: { kind: 'hint', hint: 'RISK' },
  'github-thread': { kind: 'github-thread', resolved: false, outdated: false, comments: 1 },
  'graph-note': { kind: 'graph-note', note: 'CONDITION' },
  'flow-step': { kind: 'flow-step', step: 1, computed: false },
  'impacted-point': { kind: 'impacted-point', story: 'S1', changeKinds: [] },
  'story-node': { kind: 'story-node', story: 'S1', index: 0 },
  'stage-note': { kind: 'stage-note', story: 'S1', order: 1 },
  signal: { kind: 'signal', signal: 'catch-all', weight: 0.5 },
  'overlay-note': { kind: 'overlay-note', module: 'polymon', note: 'context', byName: false },
  'overlay-flag': { kind: 'overlay-flag', module: 'polymon', flag: 'security' },
  'proposal-evidence': {
    kind: 'proposal-evidence',
    proposal: 'edit-1',
    proposalKind: 'anchor',
  },
}

const OWNER: Record<string, string> = { 'github-thread': 'thread' }

export interface AnnotationOptions {
  kind: string
  id: string
  targets: AnnotationTarget[]
  title?: string
  excerpt?: string
  source?: string
  severity?: Severity
  tone?: Tone
  state?: string
  data?: Partial<Data>
  outOfDate?: 'HEAD_CHANGED' | 'OVERLAY_CHANGED'
}

/** An annotation of any kind, unknown ones too, with what the contract requires filled in. */
export function annotation(o: AnnotationOptions): Annotation {
  const base = DEFAULT_DATA[o.kind] ?? ({ kind: o.kind } as unknown as Data)
  const data = {
    ...base,
    ...(o.severity ? { severity: o.severity } : {}),
    ...o.data,
  } as Data
  return {
    id: `${o.kind}:${o.id}`,
    kind: o.kind as Annotation['kind'],
    source: (o.source ?? (o.kind === 'github-thread' ? 'GITHUB' : 'AGENT')) as Annotation['source'],
    targets: o.targets,
    title: o.title ?? `${o.kind} ${o.id}`,
    ...(o.excerpt !== undefined ? { excerpt: o.excerpt } : {}),
    status: { state: o.state ?? 'OPEN', tone: o.tone ?? 'neutral' },
    data,
    provenance: {
      commit: o.outOfDate ? TEST_OLD : TEST_HEAD,
      at: '2026-12-11T09:00:00Z',
      ...(o.outOfDate ? { outOfDate: o.outOfDate } : {}),
    },
    owner: { kind: OWNER[o.kind] ?? o.kind, id: o.id },
  }
}
