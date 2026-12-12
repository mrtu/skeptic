import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'
import {
  DIFF_MOCK_BASE,
  DIFF_MOCK_FILE_COUNT,
  DIFF_MOCK_HEAD,
  DIFF_MOCK_PR,
  diffMockFile,
  diffMockFindings,
  diffMockHints,
  diffMockThreads,
  HOSTILE_MARKDOWN,
  HOSTILE_PATH,
} from './diff'
import { FLOW } from './flow'
import { PLAN_STORIES } from './plan'

type Schemas = components['schemas']
type Annotation = Schemas['Annotation']
type AnnotationData = Schemas['AnnotationData']
type AnnotationKind = Schemas['AnnotationKind']
type AnnotationPage = Schemas['AnnotationPage']
type AnnotationSource = Schemas['AnnotationSource']
type AnnotationSourceState = Schemas['AnnotationSourceState']
type AnnotationTarget = Schemas['AnnotationTarget']
type CodeRef = Schemas['CodeRef']
type ResolvedRef = Schemas['ResolvedRef']
type Definition = Schemas['Definition']
type Side = Schemas['Side']
type Finding = Schemas['Finding']
type Hint = Schemas['Hint']
type ReviewThread = Schemas['ReviewThread']
type PrDetail = Schemas['PrDetail']
type ChangedFile = Schemas['ChangedFile']

/**
 * The annotation page of the workspace mock PR (REF-0, `docs/design/code-refs-and-annotations.md` §3.4), the 40-file
 * PR of `mocks/diff.ts`: every kind of annotation (findings, flow steps, hints, GitHub threads, graph notes, impacted
 * points, story nodes, stage notes, signals, overlay notes and flags, proposal evidence), shaped as
 * `GET /api/prs/{n}/annotations` serves it, plus `GET /api/code/{sha}/symbol` for symbol-only refs.
 *
 * Some are stale on purpose: made at an older head and carried (`MOVED`, `CODE_CHANGED`), or `LOST`, or a symbol the
 * index cannot resolve. Some are hostile on purpose: markup and bidi controls in titles and excerpts, a path with
 * markup in it (its ref text percent-encoded), a symbol with `<` and `>`. They must reach the page as text only.
 *
 * PR 18301 (analysing, no plan) answers a page whose plan provider is `NOT_RUN` and whose overlay is `OFF`. Any other PR
 * the mocks know answers the page REF-1 builds from the kind endpoints: its findings, hints and threads, read from the
 * other mocks as the app serves them (`pageFromKindEndpoints`), so the two read paths agree as REF-1's contract test
 * makes them.
 *
 * `checkAnnotationMocks` (run by `annotations.test.ts`) fails if the mock breaks its own rules: the ref texts are the
 * canonical form of their fields, the registry's sources and anchorings hold, every kind is there.
 */
export const ANNOTATION_MOCK_PR = DIFF_MOCK_PR
export const ANNOTATION_ANALYSING_PR = 18301
/** The head the stale annotations were made at, before the last push. */
export const ANNOTATION_OLD_HEAD = 'c0ffee0000000000000000000000000000018339'
export const HOSTILE_ANNOTATION_MARK = 'window.__annotationXss'
export const HOSTILE_TITLE = `Guard <img src=x onerror="${HOSTILE_ANNOTATION_MARK}=true"> skipped`
/** A right-to-left override that would make `exe.txt` read as `txt.exe`. */
export const BIDI_TITLE = 'Opens evil‮txt.exe from the upload'

// ------------------------------------------------------------------ the text form

/** The kept characters of §2.2: unreserved, plus `/` in a path and `$ ( ) , [ ]` in a symbol. */
function kept(c: number, path: boolean): boolean {
  const ch = String.fromCharCode(c)
  if (/[A-Za-z0-9\-._~]/.test(ch)) return true
  return path ? ch === '/' : '$(),[]'.includes(ch)
}

function encode(text: string, path: boolean): string {
  let out = ''
  for (const b of new TextEncoder().encode(text)) {
    out +=
      b < 0x80 && kept(b, path)
        ? String.fromCharCode(b)
        : '%' + b.toString(16).toUpperCase().padStart(2, '0')
  }
  return out
}

interface RefFields {
  path?: string
  lines?: [number, number]
  symbol?: string
  callee?: string
}

/** A `CodeRef` with its canonical text, as `CodeRefs.format` writes it. REF-2 brings the real TypeScript twin. */
export function codeRef(commit: string, side: Side, f: RefFields): CodeRef {
  let text = `skeptic:${commit}:${side === 'HEAD' ? 'h' : 'b'}:`
  if (f.path) text += encode(f.path, true)
  if (f.lines) text += `:L${f.lines[0]}` + (f.lines[1] !== f.lines[0] ? `-${f.lines[1]}` : '')
  if (f.symbol) text += ':S' + encode(f.symbol, false)
  if (f.callee) text += ':C' + encode(f.callee, false)
  return {
    text,
    commit,
    side,
    ...(f.path ? { path: f.path } : {}),
    ...(f.lines ? { lines: { start: f.lines[0], end: f.lines[1] } } : {}),
    ...(f.symbol ? { symbol: f.symbol } : {}),
    ...(f.callee ? { callee: f.callee } : {}),
  }
}

const head = (f: RefFields) => codeRef(DIFF_MOCK_HEAD, 'HEAD', f)
const base = (f: RefFields) => codeRef(DIFF_MOCK_BASE, 'BASE', f)
const old = (f: RefFields) => codeRef(ANNOTATION_OLD_HEAD, 'HEAD', f)

// ------------------------------------------------------------------ the PR's files and symbols

const pathOf = (i: number) => diffMockFile(i).changed.path
const changedPaths = new Set(Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => pathOf(i)))

function headLines(i: number): number[] {
  return diffMockFile(i)
    .diff.hunks.flatMap((h) => h.lines)
    .filter((l) => l.kind === 'ADDED' && l.headLine)
    .map((l) => l.headLine!)
}

function baseLines(i: number): number[] {
  return diffMockFile(i)
    .diff.hunks.flatMap((h) => h.lines)
    .filter((l) => l.kind === 'REMOVED' && l.baseLine)
    .map((l) => l.baseLine!)
}

/** Files with added lines, for line annotations on the head. */
const withHeadLines = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => i).filter(
  (i) => headLines(i).length > 0,
)

/** A file's service method, declared in the file around its first added line. */
function methodOf(i: number): string {
  const name = pathOf(i).split('/').pop()!.replace('.java', '')
  return `io.netspring.polymon.experiments.${name}#save(io.netspring.polymon.experiments.Experiment)`
}

/** Declarations the mock index knows at the head: the files' methods and two of the Flow symbols. */
const UNCHANGED_PATH = 'common/src/main/java/io/netspring/common/util/OrgIds.java'
const declarations = new Map<string, { path: string; lines: [number, number] }>()
for (const i of withHeadLines) {
  const first = headLines(i)[0]
  declarations.set(methodOf(i), { path: pathOf(i), lines: [Math.max(1, first - 2), first + 8] })
}
declarations.set(FLOW.save, { path: pathOf(0), lines: [1, 12] })
declarations.set(FLOW.guard, { path: UNCHANGED_PATH, lines: [20, 34] })

// ------------------------------------------------------------------ resolution

const current = (at: CodeRef): ResolvedRef => ({
  state: 'CURRENT',
  at,
  inDiff: !!at.path && changedPaths.has(at.path),
})

/** A symbol ref given its declaration, as REF-1 resolves it, or `UNRESOLVED`. */
function resolveSymbol(ref: CodeRef): ResolvedRef {
  const decl = declarations.get(ref.symbol!)
  if (!decl) {
    return {
      state: 'UNRESOLVED',
      inDiff: false,
      reason: 'The index has no declaration of this symbol',
    }
  }
  return current(
    codeRef(ref.commit, ref.side, {
      path: decl.path,
      lines: decl.lines,
      symbol: ref.symbol,
      ...(ref.callee ? { callee: ref.callee } : {}),
    }),
  )
}

function target(
  ref: CodeRef,
  role: AnnotationTarget['role'] = 'PRIMARY',
  resolved?: ResolvedRef,
): AnnotationTarget {
  return { ref, role, resolved: resolved ?? (ref.path ? current(ref) : resolveSymbol(ref)) }
}

const AT = '2026-12-11T09:00:00Z'
const EARLIER = '2026-12-10T16:30:00Z'
const REVIEW_JOB = '01JF0REF000000000000000JB1'
const EXPLAIN_JOB = '01JF0REF000000000000000JB2'

interface Item {
  nativeId: string
  source: AnnotationSource
  targets: AnnotationTarget[]
  title: string
  excerpt?: string
  state: string
  tone: Annotation['status']['tone']
  data: AnnotationData
  owner: Annotation['owner']
  provenance?: Partial<Annotation['provenance']>
}

function annotation(it: Item): Annotation {
  return {
    id: `${it.data.kind}:${it.nativeId}`,
    kind: it.data.kind,
    source: it.source,
    targets: it.targets,
    title: it.title,
    ...(it.excerpt !== undefined ? { excerpt: it.excerpt } : {}),
    status: { state: it.state, tone: it.tone },
    data: it.data,
    provenance: { commit: DIFF_MOCK_HEAD, at: AT, ...it.provenance },
    owner: it.owner,
  }
}

const SEVERITY_TONE = {
  BLOCKER: 'danger',
  WARNING: 'attention',
  SUGGESTION: 'accent',
  NIT: 'neutral',
} as const

// ------------------------------------------------------------------ findings and their flow steps

const findings: Annotation[] = diffMockFindings.map((f) =>
  annotation({
    nativeId: f.key,
    source: 'AGENT',
    targets: f.anchors.map((a, n) =>
      target(
        codeRef(a.commit, a.side, { path: a.path, lines: [a.lines.start, a.lines.end] }),
        n ? 'RELATED' : 'PRIMARY',
      ),
    ),
    title: f.title,
    excerpt: (f.body ?? '').slice(0, 500),
    state: f.status,
    tone: SEVERITY_TONE[f.severity],
    data: { kind: 'finding', severity: f.severity, ...(f.fileId ? { fileId: f.fileId } : {}) },
    owner: { kind: 'finding', id: f.key },
    provenance: { job: REVIEW_JOB, by: 'claude-opus-5-5' },
  }),
)

const SEVERITIES = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT'] as const
const generatedFindings: Annotation[] = []
const flowSteps: Annotation[] = []
/** The file the diff smoke test focuses keeps only the kind mocks' finding, which it reads (REF-3). */
const SMOKE_FOCUS =
  'polymon/src/test/java/io/netspring/polymon/experiments/Experiment12Service.java'
const findingFiles = withHeadLines.filter((i) => pathOf(i) !== SMOKE_FOCUS)
for (let n = 0; n < 14; n++) {
  const i = findingFiles[(n * 3 + 2) % findingFiles.length]
  const j = findingFiles[(n * 7 + 5) % findingFiles.length]
  const severity = SEVERITIES[n % 4]
  const key = `01JF0REF0000000000000F${String(n).padStart(4, '0')}`
  const line = headLines(i)[0]
  const stale = n === 3
  const lost = n === 4
  const primary = stale
    ? target(old({ path: pathOf(i), lines: [line - 2, line] }), 'PRIMARY', {
        state: 'MOVED',
        at: head({ path: pathOf(i), lines: [line, line + 2] }),
        inDiff: true,
        reason: `Moved from :${line - 2} at ${ANNOTATION_OLD_HEAD.slice(0, 7)}`,
      })
    : lost
      ? target(old({ path: pathOf(i), lines: [line, line + 1] }), 'PRIMARY', {
          state: 'LOST',
          inDiff: false,
          reason: 'The lines are gone at the current head',
        })
      : target(head({ path: pathOf(i), lines: [line, line + (n % 3)] }))
  const related = target(
    head({ path: pathOf(j), lines: [headLines(j)[0], headLines(j)[0]] }),
    'RELATED',
  )
  generatedFindings.push(
    annotation({
      nativeId: key,
      source: n % 5 === 1 ? 'USER' : 'AGENT',
      targets: [primary, related],
      title:
        n === 6
          ? HOSTILE_TITLE
          : n === 7
            ? BIDI_TITLE
            : `Finding ${n + 1} on ${pathOf(i).split('/').pop()}`,
      excerpt: n === 6 ? HOSTILE_MARKDOWN : `Why finding ${n + 1} matters, cut to an excerpt.`,
      state: n === 9 ? 'FIXED' : 'OPEN',
      tone: n === 9 ? 'done' : SEVERITY_TONE[severity],
      data: { kind: 'finding', severity, fileId: `${DIFF_MOCK_PR}-${severity[0]}${n + 10}` },
      owner: { kind: 'finding', id: key },
      provenance:
        stale || lost
          ? { job: REVIEW_JOB, commit: ANNOTATION_OLD_HEAD, at: EARLIER, outOfDate: 'HEAD_CHANGED' }
          : { job: REVIEW_JOB },
    }),
  )
  // Every other finding has a flow of up to five steps: symbols, lines, and one symbol the index does not know
  if (n % 2 === 0) {
    const steps: CodeRef[] = [
      head({ symbol: FLOW.saveMutation }),
      head({ symbol: methodOf(i) }),
      head({ path: pathOf(i), lines: [line, line] }),
      head({ symbol: FLOW.guard }),
      head({ symbol: FLOW.daoSave }),
    ].slice(0, 3 + (n % 3))
    steps.forEach((ref, s) =>
      flowSteps.push(
        annotation({
          nativeId: `${key}:${s + 1}`,
          source: 'AGENT',
          targets: [target(ref, 'STEP')],
          title:
            s === 0
              ? 'Entry: the mutation'
              : `Step ${s + 1}: ${n === 6 && s === 1 ? HOSTILE_TITLE : 'reaches the store'}`,
          state: 'OPEN',
          tone: 'neutral',
          data: { kind: 'flow-step', step: s + 1, computed: s === 4 },
          owner: { kind: 'finding', id: key },
          provenance: { job: REVIEW_JOB },
        }),
      ),
    )
  }
}

// ------------------------------------------------------------------ hints

const hints: Annotation[] = [
  ...diffMockHints
    .filter((h) => h.anchor)
    .map((h) =>
      annotation({
        nativeId: h.id,
        source: 'AGENT',
        targets: [
          target(
            codeRef(h.anchor!.commit, h.anchor!.side, {
              path: h.anchor!.path,
              lines: [h.anchor!.lines.start, h.anchor!.lines.end],
            }),
          ),
        ],
        title: h.text.slice(0, 200),
        state: h.state,
        tone: 'accent',
        data: { kind: 'hint', hint: h.kind },
        owner: { kind: 'hint', id: h.id },
      }),
    ),
  ...withHeadLines.slice(0, 12).map((i, n) =>
    annotation({
      nativeId: `hint-g${n}`,
      source: 'AGENT',
      targets: [
        target(head({ path: pathOf(i), lines: [headLines(i).at(-1)!, headLines(i).at(-1)!] })),
      ],
      title: n === 2 ? HOSTILE_TITLE : `Check what calls ${pathOf(i).split('/').pop()}`,
      state: n % 4 === 3 ? 'dismissed' : 'new',
      tone: 'accent',
      data: {
        kind: 'hint',
        hint: (['INTENT', 'RISK', 'QUESTION', 'USE_CASE', 'TEST_GAP'] as const)[n % 5],
      },
      owner: { kind: 'hint', id: `hint-g${n}` },
      provenance: { job: REVIEW_JOB },
    }),
  ),
]

// ------------------------------------------------------------------ GitHub threads

const threads: Annotation[] = [
  ...diffMockThreads.map((t) =>
    annotation({
      nativeId: t.id,
      source: 'GITHUB',
      targets: [target(head({ path: t.path, lines: [t.line, t.line] }))],
      title: t.comments[0].body.slice(0, 200),
      state: t.resolved ? 'resolved' : 'open',
      tone: t.resolved ? 'done' : 'attention',
      data: {
        kind: 'github-thread',
        resolved: t.resolved,
        outdated: false,
        comments: t.comments.length,
      },
      owner: { kind: 'thread', id: t.id },
      provenance: { by: t.comments[0].author },
    }),
  ),
  ...withHeadLines.slice(4, 22).map((i, n) => {
    const line = headLines(i)[0]
    const outdated = n === 5
    return annotation({
      nativeId: `PRRT_kwDOmock${n}`,
      source: 'GITHUB',
      targets: [
        outdated
          ? target(old({ path: pathOf(i), lines: [line, line] }), 'PRIMARY', {
              state: 'CODE_CHANGED',
              at: head({ path: pathOf(i), lines: [line, line] }),
              inDiff: true,
              reason: 'The line changed in the last push',
            })
          : target(head({ path: pathOf(i), lines: [line, line] })),
      ],
      title: n === 8 ? BIDI_TITLE : `Could this ${n % 2 ? 'leak' : 'race'}?`,
      excerpt:
        n === 8
          ? '<script>window.__annotationXss=true</script>'
          : 'A reviewer asks about the change.',
      state: n % 3 === 0 ? 'resolved' : 'open',
      tone: n % 3 === 0 ? 'done' : 'attention',
      data: { kind: 'github-thread', resolved: n % 3 === 0, outdated, comments: 1 + (n % 4) },
      owner: { kind: 'thread', id: `PRRT_kwDOmock${n}` },
      provenance: outdated
        ? { by: 'alice', commit: ANNOTATION_OLD_HEAD, at: EARLIER, outOfDate: 'HEAD_CHANGED' }
        : { by: n % 2 ? 'bob' : 'charlie' },
    })
  }),
]

// ------------------------------------------------------------------ graph notes

const NOTE_TYPES = ['CONDITION', 'GUARD', 'EFFECT', 'NOTE'] as const
const graphNotes: Annotation[] = withHeadLines.slice(0, 24).map((i, n) => {
  const onCall = n % 2 === 1
  const line = headLines(i)[0]
  const ref = onCall
    ? head({
        path: pathOf(i),
        lines: [line, line],
        symbol: methodOf(i),
        callee: n === 5 ? FLOW.violation : FLOW.daoSave,
      })
    : head({ symbol: methodOf(i) })
  const stale = n === 9
  return annotation({
    nativeId: `gn${n}`,
    source: n % 6 === 4 ? 'USER' : 'AGENT',
    targets: [
      stale
        ? target(old({ symbol: methodOf(i) }), 'PRIMARY', {
            state: 'MOVED',
            at: codeRef(DIFF_MOCK_HEAD, 'HEAD', {
              symbol: methodOf(i),
              path: declarations.get(methodOf(i))!.path,
              lines: declarations.get(methodOf(i))!.lines,
            }),
            inDiff: true,
            reason: `Written at ${ANNOTATION_OLD_HEAD.slice(0, 7)}`,
          })
        : target(ref),
    ],
    title:
      n === 3
        ? HOSTILE_TITLE
        : onCall
          ? 'Only reached when the cache misses'
          : 'When `org` is null the save is refused',
    state: stale ? 'stale' : 'current',
    tone: stale ? 'neutral' : 'accent',
    data: {
      kind: 'graph-note',
      note: NOTE_TYPES[n % 4],
      ...(onCall ? { confidence: n % 4 === 3 ? 'NAME' : 'RESOLVED' } : {}),
    },
    owner: { kind: 'graph-note', id: `gn${n}` },
    provenance: stale
      ? { job: REVIEW_JOB, commit: ANNOTATION_OLD_HEAD, at: EARLIER, outOfDate: 'HEAD_CHANGED' }
      : { job: REVIEW_JOB },
  })
})

// ------------------------------------------------------------------ stories: nodes, impacted points, stage notes

const storyNodes: Annotation[] = []
const impactedPoints: Annotation[] = []
for (const story of PLAN_STORIES) {
  for (const node of story.tree) {
    if (!node.symbol) continue
    const parent = node.parent !== undefined ? story.tree[node.parent]?.symbol : undefined
    const ref = parent
      ? head({ symbol: parent, callee: node.symbol })
      : head({ symbol: node.symbol })
    const source: AnnotationSource = node.overlay ? 'OVERLAY' : 'ANALYSIS'
    storyNodes.push(
      annotation({
        nativeId: `${story.id}:${node.index}`,
        source,
        targets: [target(ref)],
        title: node.label.slice(0, 200) || node.symbol,
        state: node.changed ? 'changed' : 'unchanged',
        tone: node.changed ? 'attention' : 'neutral',
        data: {
          kind: 'story-node',
          story: story.id,
          index: node.index,
          ...(node.edge ? { edge: node.edge } : {}),
        },
        owner: { kind: 'plan', id: `${DIFF_MOCK_PR}:${story.id}` },
      }),
    )
    if (node.changed) {
      impactedPoints.push(
        annotation({
          nativeId: `${story.id}:${node.index}`,
          source: 'ANALYSIS',
          targets: [target(ref)],
          title: `${node.label.slice(0, 180) || node.symbol} changed`,
          state: 'changed',
          tone: 'attention',
          data: {
            kind: 'impacted-point',
            story: story.id,
            changeKinds: (node.changeKinds ?? []).slice(0, 10),
          },
          owner: { kind: 'plan', id: `${DIFF_MOCK_PR}:${story.id}` },
        }),
      )
    }
  }
}

const stageNotes: Annotation[] = PLAN_STORIES.flatMap((story) =>
  story.steps.map((symbol, n) =>
    annotation({
      nativeId: `${DIFF_MOCK_PR}:${story.id}:${n + 1}`,
      source: 'AGENT',
      targets: [target(head({ symbol }))],
      title:
        n === 1 && story.id === 'S1'
          ? HOSTILE_TITLE
          : `Stage ${n + 1} of ${story.id}: what this step does`,
      excerpt: 'The explanation of this stage, in the order a reader follows it.',
      state: n === 2 ? 'stale' : 'current',
      tone: 'neutral',
      data: { kind: 'stage-note', story: story.id, order: n + 1 },
      owner: { kind: 'explanation', id: `${DIFF_MOCK_PR}:${DIFF_MOCK_HEAD.slice(0, 10)}` },
      provenance:
        n === 2 ? { job: EXPLAIN_JOB, outOfDate: 'OVERLAY_CHANGED' } : { job: EXPLAIN_JOB },
    }),
  ),
)

// ------------------------------------------------------------------ signals

const SIGNAL_KINDS = ['new-public-api', 'catch-all', 'migration', 'concurrency', 'test-gap']
const signals: Annotation[] = Array.from({ length: 30 }, (_, n) => {
  const i = (n * 11) % DIFF_MOCK_FILE_COUNT
  const lines = headLines(i)
  const ref =
    n % 3 === 0 || lines.length === 0
      ? head({ path: pathOf(i) })
      : n % 3 === 1
        ? head({ path: pathOf(i), lines: [lines[0], lines[0]] })
        : head({ symbol: lines.length ? methodOf(i) : FLOW.cleanup })
  return annotation({
    nativeId: `p1:${n}`,
    source: 'ANALYSIS',
    targets: [target(ref)],
    title:
      n === 4
        ? HOSTILE_TITLE
        : `${SIGNAL_KINDS[n % 5]} in ${pathOf(i).split('/').pop()}`.slice(0, 200),
    state: 'signal',
    tone: 'neutral',
    data: {
      kind: 'signal',
      signal: SIGNAL_KINDS[n % 5],
      weight: Math.round(((n % 7) / 7) * 100) / 100,
    },
    owner: { kind: 'plan', id: `${DIFF_MOCK_PR}:signals` },
  })
})

// ------------------------------------------------------------------ overlay notes and flags

const overlaySymbols = [
  FLOW.save,
  FLOW.guard,
  FLOW.store,
  FLOW.violation,
  ...withHeadLines.slice(0, 16).map(methodOf),
]
const overlayNotes: Annotation[] = overlaySymbols.map((symbol, n) =>
  annotation({
    nativeId: `polymon:n${n}`,
    source: 'OVERLAY',
    targets: [target(head({ symbol }))],
    title:
      n === 2 ? BIDI_TITLE : n === 3 ? HOSTILE_TITLE : 'Every write is scoped to the caller’s org',
    excerpt: 'The overlay’s note on this symbol.',
    state: n % 5 === 4 ? 'stale' : 'current',
    tone: 'neutral',
    data: {
      kind: 'overlay-note',
      module: 'polymon',
      note: n % 2 ? 'invariant' : 'context',
      byName: n % 7 === 6,
    },
    owner: { kind: 'overlay-note', id: `polymon:n${n}` },
    provenance: n % 5 === 4 ? { outOfDate: 'OVERLAY_CHANGED' } : {},
  }),
)
const overlayFlags: Annotation[] = overlaySymbols.slice(0, 8).map((symbol, n) =>
  annotation({
    nativeId: `polymon:f${n}`,
    source: 'OVERLAY',
    targets: [target(head({ symbol }))],
    title: n % 2 ? 'Hot path: keep it allocation-free' : 'Security boundary',
    state: 'flagged',
    tone: n % 2 ? 'attention' : 'danger',
    data: { kind: 'overlay-flag', module: 'polymon', flag: n % 2 ? 'hot-path' : 'security' },
    owner: { kind: 'overlay-note', id: `polymon:f${n}` },
  }),
)

// ------------------------------------------------------------------ proposal evidence

const removedIn = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => i).filter(
  (i) => baseLines(i).length > 0,
)
const evidence: Annotation[] = removedIn.slice(0, 6).map((i, n) => {
  const line = baseLines(i)[0]
  return annotation({
    nativeId: `edit-${n}`,
    source: 'AGENT',
    targets: [
      target(
        base({ path: diffMockFile(i).changed.basePath ?? pathOf(i), lines: [line, line] }),
        'RELATED',
      ),
      target(head({ path: UNCHANGED_PATH, lines: [20, 22] }), 'RELATED', {
        state: 'CURRENT',
        at: head({ path: UNCHANGED_PATH, lines: [20, 22] }),
        inDiff: false,
      }),
    ],
    title: 'The removed check was the only guard',
    state: 'proposed',
    tone: 'accent',
    data: {
      kind: 'proposal-evidence',
      proposal: `edit-${n}`,
      proposalKind: n % 2 ? 'severity' : 'anchor',
    },
    owner: { kind: 'finding', id: diffMockFindings[2].key },
    provenance: { job: REVIEW_JOB },
  })
})

// The hostile path's file: its ref text percent-encodes the markup
const hostileIndex = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => i).find(
  (i) => pathOf(i) === HOSTILE_PATH,
)
const hostilePath: Annotation[] =
  hostileIndex !== undefined && headLines(hostileIndex).length > 0
    ? [
        annotation({
          nativeId: 'hint-hostile-path',
          source: 'AGENT',
          targets: [
            target(
              head({
                path: HOSTILE_PATH,
                lines: [headLines(hostileIndex)[0], headLines(hostileIndex)[0]],
              }),
            ),
          ],
          title: 'A file whose name is markup',
          state: 'new',
          tone: 'accent',
          data: { kind: 'hint', hint: 'RISK' },
          owner: { kind: 'hint', id: 'hint-hostile-path' },
        }),
      ]
    : []

export const ANNOTATION_MOCK_ITEMS: readonly Annotation[] = [
  ...findings,
  ...generatedFindings,
  ...flowSteps,
  ...hints,
  ...hostilePath,
  ...threads,
  ...graphNotes,
  ...impactedPoints,
  ...storyNodes,
  ...stageNotes,
  ...signals,
  ...overlayNotes,
  ...overlayFlags,
  ...evidence,
]

const PROVIDERS: { source: string; kinds: AnnotationKind[] }[] = [
  { source: 'findings', kinds: ['finding', 'flow-step', 'proposal-evidence'] },
  { source: 'hints', kinds: ['hint'] },
  { source: 'threads', kinds: ['github-thread'] },
  { source: 'graph-notes', kinds: ['graph-note'] },
  { source: 'plan', kinds: ['signal', 'story-node', 'impacted-point'] },
  { source: 'explanation', kinds: ['stage-note'] },
  { source: 'overlay', kinds: ['overlay-note', 'overlay-flag'] },
]

// ------------------------------------------------------------------ the mock's own rules

/** The registry of `core.annotation.AnnotationKinds`: sources and anchorings per kind. */
const REGISTRY: Record<
  AnnotationKind,
  { sources: AnnotationSource[]; anchorings: string[]; maxTargets: number }
> = {
  finding: { sources: ['AGENT', 'USER'], anchorings: ['LINES'], maxTargets: 20 },
  hint: { sources: ['AGENT'], anchorings: ['LINES'], maxTargets: 1 },
  'github-thread': { sources: ['GITHUB'], anchorings: ['LINES'], maxTargets: 1 },
  'graph-note': { sources: ['AGENT', 'USER'], anchorings: ['SYMBOL', 'EDGE'], maxTargets: 1 },
  'flow-step': { sources: ['AGENT'], anchorings: ['LINES', 'SYMBOL'], maxTargets: 1 },
  'impacted-point': { sources: ['ANALYSIS'], anchorings: ['SYMBOL', 'EDGE'], maxTargets: 1 },
  'story-node': { sources: ['ANALYSIS', 'OVERLAY'], anchorings: ['SYMBOL', 'EDGE'], maxTargets: 1 },
  'stage-note': { sources: ['AGENT'], anchorings: ['SYMBOL', 'EDGE'], maxTargets: 1 },
  signal: { sources: ['ANALYSIS'], anchorings: ['FILE', 'LINES', 'SYMBOL'], maxTargets: 1 },
  'overlay-note': { sources: ['OVERLAY'], anchorings: ['SYMBOL'], maxTargets: 1 },
  'overlay-flag': { sources: ['OVERLAY'], anchorings: ['SYMBOL'], maxTargets: 1 },
  'proposal-evidence': { sources: ['AGENT'], anchorings: ['LINES'], maxTargets: 20 },
}

function anchoring(ref: CodeRef): string {
  if (ref.callee) return 'EDGE'
  if (ref.symbol) return 'SYMBOL'
  return ref.lines ? 'LINES' : 'FILE'
}

function checkRef(ref: CodeRef, where: string) {
  const again = codeRef(ref.commit, ref.side, {
    ...(ref.path ? { path: ref.path } : {}),
    ...(ref.lines ? { lines: [ref.lines.start, ref.lines.end] as [number, number] } : {}),
    ...(ref.symbol ? { symbol: ref.symbol } : {}),
    ...(ref.callee ? { callee: ref.callee } : {}),
  })
  if (again.text !== ref.text) throw new Error(`${where}: ref text is not canonical: ${ref.text}`)
  if (
    !/^skeptic:[0-9a-f]{40}:[hb]:[A-Za-z0-9._~%/$(),[\]:-]*$/.test(ref.text) ||
    ref.text.length > 4096
  ) {
    throw new Error(`${where}: ref text is not URL-safe: ${ref.text}`)
  }
  if (!ref.path && !ref.symbol) throw new Error(`${where}: a ref needs a path or a symbol`)
  if (
    ref.lines &&
    (ref.lines.start < 1 ||
      ref.lines.end < ref.lines.start ||
      ref.lines.end - ref.lines.start >= 5000)
  ) {
    throw new Error(`${where}: bad lines`)
  }
}

/** Throws when the mock breaks the contract's rules or misses a kind. */
export function checkAnnotationMocks(items: readonly Annotation[] = ANNOTATION_MOCK_ITEMS) {
  const ids = new Set<string>()
  const files = new Set<string>()
  const kinds = new Set<string>()
  let stale = 0
  for (const a of items) {
    if (ids.has(a.id)) throw new Error(`duplicate annotation id ${a.id}`)
    ids.add(a.id)
    if (!a.id.startsWith(`${a.kind}:`) || a.data.kind !== a.kind)
      throw new Error(`${a.id}: kind mismatch`)
    const spec = REGISTRY[a.kind]
    if (!spec.sources.includes(a.source))
      throw new Error(`${a.id}: ${a.kind} does not come from ${a.source}`)
    if (a.targets.length < 1 || a.targets.length > spec.maxTargets)
      throw new Error(`${a.id}: target count`)
    if ([...a.title].length > 200 || a.title.trim() === '') throw new Error(`${a.id}: title`)
    if (a.excerpt && [...a.excerpt].length > 500) throw new Error(`${a.id}: excerpt`)
    kinds.add(a.kind)
    for (const t of a.targets) {
      checkRef(t.ref, a.id)
      if (!spec.anchorings.includes(anchoring(t.ref)))
        throw new Error(`${a.id}: anchored on ${anchoring(t.ref)}`)
      const placed = t.resolved.state !== 'LOST' && t.resolved.state !== 'UNRESOLVED'
      if (placed !== !!t.resolved.at) throw new Error(`${a.id}: resolved.at`)
      if (!placed && !t.resolved.reason) throw new Error(`${a.id}: an unplaced ref needs a reason`)
      if (t.resolved.inDiff && !t.resolved.at) throw new Error(`${a.id}: inDiff without at`)
      if (t.resolved.at) checkRef(t.resolved.at, `${a.id} resolved`)
      if (t.resolved.state !== 'CURRENT') stale++
      const at = t.resolved.at ?? t.ref
      if (at.path && changedPaths.has(at.path)) files.add(at.path)
    }
  }
  const missing = Object.keys(REGISTRY).filter((k) => !kinds.has(k))
  if (missing.length) throw new Error(`annotation mocks miss kinds: ${missing.join(', ')}`)
  if (files.size < 30) throw new Error(`annotation mocks touch only ${files.size} files`)
  if (stale < 5) throw new Error('annotation mocks need stale targets')
}

// ------------------------------------------------------------------ handlers

/** `kinds` and `sources` come comma-separated (`explode: false`), `paths` repeated. */
function listParam(url: URL, name: string): string[] {
  return url.searchParams
    .getAll(name)
    .flatMap((v) => v.split(','))
    .filter((v) => v !== '')
}

/** The page as the app builds it: filters, then each provider's state. */
export function annotationPage(pr: number, url: URL): AnnotationPage {
  const kinds = listParam(url, 'kinds')
  const sources = listParam(url, 'sources')
  const paths = url.searchParams.getAll('paths')
  const analysing = pr === ANNOTATION_ANALYSING_PR
  const states: AnnotationSourceState[] = PROVIDERS.map((p) =>
    analysing && p.source === 'plan'
      ? { ...p, state: 'NOT_RUN', detail: 'No plan at this head yet: the analysis is running' }
      : analysing && p.source === 'overlay'
        ? { ...p, state: 'OFF', detail: 'No overlay is configured' }
        : analysing && p.source !== 'threads'
          ? { ...p, state: 'NOT_RUN', detail: 'Nothing at this head yet' }
          : { ...p, state: 'OK' },
  )
  const items = analysing
    ? threads.slice(0, 2)
    : ANNOTATION_MOCK_ITEMS.filter(
        (a) =>
          (kinds.length === 0 || kinds.includes(a.kind)) &&
          (sources.length === 0 || sources.includes(a.source)) &&
          (paths.length === 0 ||
            a.targets.some((t) => {
              const p = (t.resolved.at ?? t.ref).path
              return p !== undefined && paths.includes(p)
            })),
      )
  return {
    pr,
    head: DIFF_MOCK_HEAD,
    mergeBase: DIFF_MOCK_BASE,
    items: [...items],
    sources: states,
    cut: {},
  }
}

// ------------------------------------------------------------------ any other PR: the kind endpoints' items

async function getJson<T>(base: string, path: string): Promise<T | undefined> {
  const response = await fetch(new URL(path, base))
  return response.ok ? ((await response.json()) as T) : undefined
}

/**
 * The page of a PR from what the kind endpoints serve (§3.5): each finding anchor, anchored hint and thread line as a
 * target, current at the head when made there, carried unchanged when made at another commit. Undefined for a PR the
 * mocks do not know.
 */
export async function pageFromKindEndpoints(
  pr: number,
  url: URL,
): Promise<AnnotationPage | undefined> {
  const detail = await getJson<PrDetail>(url.href, `/api/prs/${pr}`)
  if (!detail) return undefined
  const prHead = detail.head ?? detail.heads[0]?.head
  if (!prHead) return undefined
  const head = url.searchParams.get('head') ?? prHead
  const mergeBase = detail.heads.find((h) => h.head === head)?.mergeBase ?? detail.mergeBase
  const at = `?head=${head}`
  const [files, findingList, hintList, threadList] = await Promise.all([
    getJson<ChangedFile[]>(url.href, `/api/prs/${pr}/files${at}`),
    getJson<Finding[]>(url.href, `/api/prs/${pr}/findings`),
    getJson<Hint[]>(url.href, `/api/prs/${pr}/hints${at}`),
    getJson<ReviewThread[]>(url.href, `/api/prs/${pr}/threads${at}`),
  ])
  const changed = new Set(
    (files ?? []).flatMap((f) => [f.path, ...(f.basePath ? [f.basePath] : [])]),
  )
  const lineTarget = (
    commit: string,
    side: Side,
    path: string,
    lines: [number, number],
    role: AnnotationTarget['role'],
  ): AnnotationTarget => {
    const ref = codeRef(commit, side, { path, lines })
    const now = side === 'HEAD' ? head : (mergeBase ?? commit)
    const carried = codeRef(now, side, { path, lines })
    return {
      ref,
      role,
      resolved: {
        state: commit === now ? 'CURRENT' : 'UNCHANGED',
        at: carried,
        inDiff: changed.has(path),
      },
    }
  }
  const items: Annotation[] = [
    ...(findingList ?? [])
      .filter((f) => f.anchors.length > 0)
      .map((f) =>
        annotation({
          nativeId: f.key,
          source: f.origin === 'HUMAN' ? 'USER' : 'AGENT',
          targets: f.anchors
            .slice(0, 20)
            .map((a, n) =>
              lineTarget(
                a.commit,
                a.side,
                a.path,
                [a.lines.start, a.lines.end],
                n ? 'RELATED' : 'PRIMARY',
              ),
            ),
          title: f.title.slice(0, 200) || f.key,
          excerpt: (f.body ?? '').slice(0, 500),
          state: f.status,
          tone: SEVERITY_TONE[f.severity],
          data: {
            kind: 'finding',
            severity: f.severity,
            ...(f.fileId ? { fileId: f.fileId } : {}),
          },
          owner: { kind: 'finding', id: f.key },
          provenance: { commit: head },
        }),
      ),
    ...(hintList ?? [])
      .filter((h) => h.anchor)
      .map((h) =>
        annotation({
          nativeId: h.id,
          source: 'AGENT',
          targets: [
            lineTarget(
              h.anchor!.commit,
              h.anchor!.side,
              h.anchor!.path,
              [h.anchor!.lines.start, h.anchor!.lines.end],
              'PRIMARY',
            ),
          ],
          title: h.text.slice(0, 200) || h.id,
          state: h.state,
          tone: 'accent',
          data: { kind: 'hint', hint: h.kind },
          owner: { kind: 'hint', id: h.id },
          provenance: { commit: head },
        }),
      ),
    ...(threadList ?? []).map((t) =>
      annotation({
        nativeId: t.id,
        source: 'GITHUB',
        targets: [lineTarget(head, t.side ?? 'HEAD', t.path, [t.line, t.line], 'PRIMARY')],
        title: t.comments[0]?.body.slice(0, 200) || 'A review thread',
        state: t.resolved ? 'resolved' : 'open',
        tone: t.resolved ? 'done' : 'attention',
        data: {
          kind: 'github-thread',
          resolved: t.resolved,
          outdated: false,
          comments: Math.max(1, t.comments.length),
        },
        owner: { kind: 'thread', id: t.id },
        provenance: {
          commit: head,
          ...(t.comments[0]?.author ? { by: t.comments[0].author.slice(0, 100) } : {}),
        },
      }),
    ),
  ]
  const answered = (list: unknown) => (list === undefined ? 'FAILED' : 'OK')
  return {
    pr,
    head,
    mergeBase: mergeBase ?? head,
    items,
    sources: [
      {
        source: 'findings',
        kinds: ['finding', 'flow-step', 'proposal-evidence'],
        state: answered(findingList),
      },
      { source: 'hints', kinds: ['hint'], state: answered(hintList) },
      { source: 'threads', kinds: ['github-thread'], state: answered(threadList) },
      { source: 'graph-notes', kinds: ['graph-note'], state: 'OK' },
      {
        source: 'plan',
        kinds: ['signal', 'story-node', 'impacted-point'],
        state: 'NOT_RUN',
        detail: 'No plan at this head',
      },
      {
        source: 'explanation',
        kinds: ['stage-note'],
        state: 'NOT_RUN',
        detail: 'No explanation at this head',
      },
      {
        source: 'overlay',
        kinds: ['overlay-note', 'overlay-flag'],
        state: 'OFF',
        detail: 'No overlay is configured',
      },
    ],
    cut: {},
  }
}

export const annotationHandlers = [
  http.get('/api/prs/:n/annotations', async ({ params, request }) => {
    const pr = Number(params.n)
    const url = new URL(request.url)
    if (pr !== ANNOTATION_MOCK_PR && pr !== ANNOTATION_ANALYSING_PR) {
      if (!Number.isSafeInteger(pr) || pr < 1) return undefined
      const page = await pageFromKindEndpoints(pr, url)
      if (!page) return new HttpResponse(null, { status: 404 })
      return HttpResponse.json(page)
    }
    const known = new Set<string>(Object.keys(REGISTRY))
    const unknown = listParam(url, 'kinds').filter((k) => !known.has(k))
    if (unknown.length) {
      return HttpResponse.json(
        {
          type: 'about:blank',
          title: 'Bad request',
          status: 400,
          detail: `Unknown kind: ${unknown[0]}`,
        },
        { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    const etag = `"ann-${pr}-v1-${url.search.length}"`
    if (request.headers.get('If-None-Match') === etag) {
      return new HttpResponse(null, { status: 304, headers: { ETag: etag } })
    }
    return HttpResponse.json(annotationPage(pr, url), { headers: { ETag: etag } })
  }),

  http.get('/api/code/:sha/symbol', ({ params, request }) => {
    if (params.sha !== DIFF_MOCK_HEAD) return undefined
    const id = new URL(request.url).searchParams.get('symbol') ?? ''
    const decl = declarations.get(id)
    const index = { commit: DIFF_MOCK_HEAD, state: 'READY' as const }
    const answer: Definition = decl
      ? {
          index,
          symbol: {
            id,
            kind: 'METHOD',
            name: id.slice(id.indexOf('#') + 1, id.indexOf('(')),
            signature: `void ${id.slice(id.indexOf('#') + 1)}`,
            path: decl.path,
            lines: { start: decl.lines[0], end: decl.lines[1] },
          },
        }
      : { index }
    return HttpResponse.json(answer)
  }),
]
