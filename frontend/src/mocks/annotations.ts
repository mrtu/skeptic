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
import { FLOW, FLOW_MOCK_BASE, FLOW_MOCK_HEAD, FLOW_MOCK_PR, FLOW_PATHS } from './flow'
import { MOCK_GITHUB_URL } from './drafts'
import { MOCK_META } from './meta'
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

/**
 * Notes in a file the PR does not change (REF-5), one the tree mock serves at the head: the code screen shows them
 * there too. A method note on its one method, and a call note on the call that method makes.
 */
export const UNCHANGED_NOTE_PATH =
  'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentRepository.java'
export const UNCHANGED_NOTE_SYMBOL = 'io.netspring.mock.ExperimentRepository#answer()'
const UNCHANGED_CALLEE = 'io.netspring.mock.Answers#of(int)'
declarations.set(UNCHANGED_NOTE_SYMBOL, { path: UNCHANGED_NOTE_PATH, lines: [5, 7] })
export const UNCHANGED_NOTE_TITLE = 'Only called once the org is known'
const unchangedNotes: Annotation[] = [
  annotation({
    nativeId: 'gn-unchanged-0',
    source: 'AGENT',
    targets: [target(head({ symbol: UNCHANGED_NOTE_SYMBOL }))],
    title: UNCHANGED_NOTE_TITLE,
    state: 'current',
    tone: 'accent',
    data: { kind: 'graph-note', note: 'GUARD' },
    owner: { kind: 'graph-note', id: 'gn-unchanged-0' },
    provenance: { job: REVIEW_JOB },
  }),
  annotation({
    nativeId: 'gn-unchanged-1',
    source: 'USER',
    targets: [
      target(
        head({
          path: UNCHANGED_NOTE_PATH,
          lines: [6, 6],
          symbol: UNCHANGED_NOTE_SYMBOL,
          callee: UNCHANGED_CALLEE,
        }),
      ),
    ],
    title: 'The answer is cached per org',
    state: 'current',
    tone: 'accent',
    data: { kind: 'graph-note', note: 'EFFECT', confidence: 'RESOLVED' },
    owner: { kind: 'graph-note', id: 'gn-unchanged-1' },
    provenance: { at: '2026-12-11T11:30:00Z' },
  }),
]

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
  ...unchangedNotes,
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

// ------------------------------------------------------------------ the Flow mock's PR (REF-5)

/** Where the Flow mock's symbols are declared at its head, for their notes' `resolved.at`. */
const FLOW_DECLARATIONS = new Map<string, { path: string; lines: [number, number] }>([
  [FLOW.save, { path: FLOW_PATHS.service, lines: [38, 52] }],
  [FLOW.purge, { path: FLOW_PATHS.service, lines: [60, 72] }],
  [FLOW.saveMutation, { path: FLOW_PATHS.fetchers, lines: [44, 55] }],
  [FLOW.guard, { path: FLOW_PATHS.guard, lines: [8, 20] }],
  [FLOW.importer, { path: FLOW_PATHS.importer, lines: [15, 30] }],
  [FLOW.daoSave, { path: java('ExperimentDao'), lines: [20, 31] }],
])

function java(name: string): string {
  return `polymon/src/main/java/io/netspring/polymon/experiments/${name}.java`
}

const flowRef = (f: RefFields) => codeRef(FLOW_MOCK_HEAD, 'HEAD', f)
const FLOW_OLD_HEAD = 'f10e0000000000000000000000000000000000aa'

/** A Flow mock ref resolved at its head: a symbol given its declaration, a call its site as it is. */
function flowTarget(ref: CodeRef): AnnotationTarget {
  const decl = ref.symbol && !ref.callee ? FLOW_DECLARATIONS.get(ref.symbol) : undefined
  const at = decl
    ? codeRef(ref.commit, ref.side, { path: decl.path, lines: decl.lines, symbol: ref.symbol })
    : ref
  return { ref, role: 'PRIMARY', resolved: { state: 'CURRENT', at, inDiff: false } }
}

export const FLOW_NOTE_TEXTS = {
  method: 'When `org` is null the save is refused',
  guardCall: 'Only when the experiment is new',
  daoCall: 'Writes one row per org',
  user: 'Checked again in the DAO',
  elsewhere: 'Runs nightly, outside any request',
  stage: 'Stage 2: the service checks the org, then saves',
} as const

const flowNote = (
  n: number,
  ref: CodeRef,
  title: string,
  note: (typeof NOTE_TYPES)[number],
  extra: Partial<Item> = {},
): Annotation =>
  annotation({
    nativeId: `fn${n}`,
    source: 'AGENT',
    targets: [flowTarget(ref)],
    title,
    state: 'current',
    tone: 'accent',
    data: {
      kind: 'graph-note',
      note,
      ...(ref.callee ? { confidence: 'RESOLVED' as const } : {}),
    },
    owner: { kind: 'graph-note', id: `fn${n}` },
    ...extra,
    provenance: { commit: FLOW_MOCK_HEAD, job: REVIEW_JOB, ...extra.provenance },
  })

const flowStage = (
  n: number,
  ref: CodeRef,
  title: string,
  outOfDate?: 'OVERLAY_CHANGED',
): Annotation =>
  annotation({
    nativeId: `${FLOW_MOCK_PR}:S1:${n}`,
    source: 'AGENT',
    targets: [flowTarget(ref)],
    title,
    excerpt: 'The explanation of this stage, in the order a reader follows it.',
    state: outOfDate ? 'stale' : 'current',
    tone: 'neutral',
    data: { kind: 'stage-note', story: 'S1', order: n },
    owner: { kind: 'explanation', id: `${FLOW_MOCK_PR}:${FLOW_MOCK_HEAD.slice(0, 10)}` },
    provenance: {
      commit: FLOW_MOCK_HEAD,
      job: EXPLAIN_JOB,
      at: EARLIER,
      ...(outOfDate ? { outOfDate } : {}),
    },
  })

/**
 * The page of the Flow mock's PR (`mocks/flow.ts`): graph notes on its methods and calls, one by the user, one on a
 * symbol the graph does not draw, one written before the last push, a hostile one; stage notes on a method and a call;
 * an impacted point and an overlay flag, which the Flow view draws as chips.
 */
export const FLOW_ANNOTATION_ITEMS: readonly Annotation[] = [
  flowNote(1, flowRef({ symbol: FLOW.save }), FLOW_NOTE_TEXTS.method, 'CONDITION'),
  flowNote(
    2,
    flowRef({ path: FLOW_PATHS.service, lines: [43, 43], symbol: FLOW.save, callee: FLOW.guard }),
    FLOW_NOTE_TEXTS.guardCall,
    'GUARD',
  ),
  flowNote(
    3,
    flowRef({ path: FLOW_PATHS.service, lines: [45, 45], symbol: FLOW.save, callee: FLOW.daoSave }),
    FLOW_NOTE_TEXTS.daoCall,
    'EFFECT',
  ),
  flowNote(
    4,
    flowRef({
      path: FLOW_PATHS.guard,
      lines: [13, 13],
      symbol: FLOW.guard,
      callee: FLOW.violation,
    }),
    HOSTILE_TITLE,
    'CONDITION',
  ),
  flowNote(5, flowRef({ symbol: FLOW.guard }), FLOW_NOTE_TEXTS.user, 'NOTE', {
    source: 'USER',
    provenance: { at: '2026-12-11T10:00:00Z' },
  }),
  flowNote(6, flowRef({ symbol: FLOW.purge }), FLOW_NOTE_TEXTS.elsewhere, 'NOTE'),
  annotation({
    nativeId: 'fn7',
    source: 'AGENT',
    targets: [
      {
        ref: codeRef(FLOW_OLD_HEAD, 'HEAD', { symbol: FLOW.importer }),
        role: 'PRIMARY',
        resolved: {
          state: 'MOVED',
          at: flowRef({
            symbol: FLOW.importer,
            path: FLOW_PATHS.importer,
            lines: [15, 30],
          }),
          inDiff: false,
          reason: `Written at ${FLOW_OLD_HEAD.slice(0, 7)}`,
        },
      },
    ],
    title: 'Matched by name: may not be this importer',
    state: 'stale',
    tone: 'neutral',
    data: { kind: 'graph-note', note: 'NOTE' },
    owner: { kind: 'graph-note', id: 'fn7' },
    provenance: {
      commit: FLOW_OLD_HEAD,
      at: EARLIER,
      job: REVIEW_JOB,
      outOfDate: 'HEAD_CHANGED',
    },
  }),
  flowStage(1, flowRef({ symbol: FLOW.saveMutation }), 'Stage 1: the mutation takes the request'),
  flowStage(2, flowRef({ symbol: FLOW.save }), FLOW_NOTE_TEXTS.stage),
  flowStage(
    3,
    flowRef({ path: FLOW_PATHS.service, lines: [45, 45], symbol: FLOW.save, callee: FLOW.daoSave }),
    'Stage 3: the row is written',
    'OVERLAY_CHANGED',
  ),
  annotation({
    nativeId: `${FLOW_MOCK_PR}:S1:2`,
    source: 'ANALYSIS',
    targets: [flowTarget(flowRef({ symbol: FLOW.save }))],
    title: 'ExperimentService.save changed',
    state: 'changed',
    tone: 'attention',
    data: { kind: 'impacted-point', story: 'S1', changeKinds: ['BODY'] },
    owner: { kind: 'plan', id: `${FLOW_MOCK_PR}:S1` },
    provenance: { commit: FLOW_MOCK_HEAD },
  }),
  annotation({
    nativeId: 'polymon:flow-f0',
    source: 'OVERLAY',
    targets: [flowTarget(flowRef({ symbol: FLOW.guard }))],
    title: 'Security boundary',
    state: 'flagged',
    tone: 'danger',
    data: { kind: 'overlay-flag', module: 'polymon', flag: 'security' },
    owner: { kind: 'overlay-note', id: 'polymon:flow-f0' },
    provenance: { commit: FLOW_MOCK_HEAD },
  }),
]

// ------------------------------------------------------------------ user-written graph notes (REF-5, Q6)

/**
 * The notes the user wrote through `POST /api/prs/{n}/graph-notes`, by PR: the endpoint a later package adds, answered
 * here as `features/annotations/notes.ts` sends it. Kept for the session (the browser mocks) or until `resetUserNotes`.
 */
const userNotes = new Map<number, Annotation[]>()
let userNoteSeq = 0

export function resetUserNotes() {
  userNotes.clear()
  userNoteSeq = 0
}

export function userNotesOf(pr: number): readonly Annotation[] {
  return userNotes.get(pr) ?? []
}

/** The commits a PR's notes may be written at: its head and merge-base, for the PRs these mocks know. */
const NOTE_COMMITS: Record<number, { HEAD: string; BASE: string }> = {
  [DIFF_MOCK_PR]: { HEAD: DIFF_MOCK_HEAD, BASE: DIFF_MOCK_BASE },
  [FLOW_MOCK_PR]: { HEAD: FLOW_MOCK_HEAD, BASE: FLOW_MOCK_BASE },
}

const KNOWN_SYMBOLS = new Set<string>([
  ...declarations.keys(),
  ...FLOW_DECLARATIONS.keys(),
  ...Object.values(FLOW),
])

const NOTE_WORDS = new Set<string>(NOTE_TYPES)
const SYMBOL_TEXT = /^[^\s\p{Cc}]{1,2048}$/u

interface NoteBody {
  commit?: unknown
  side?: unknown
  target?: { symbol?: unknown; caller?: unknown; callee?: unknown; line?: unknown }
  note?: unknown
  text?: unknown
}

/** The app's checks of a new note, as fix-it sentences: what `submit_graph_note` checks, plus the commit and side. */
export function noteBodyErrors(pr: number, body: NoteBody): string[] {
  const errors: string[] = []
  const side = body.side === 'HEAD' || body.side === 'BASE' ? body.side : undefined
  if (!side) errors.push('side must be HEAD or BASE')
  const commit = typeof body.commit === 'string' ? body.commit : ''
  if (!/^[0-9a-f]{40}$/.test(commit)) errors.push('commit must be a full 40-character sha')
  else if (side && NOTE_COMMITS[pr] && NOTE_COMMITS[pr][side] !== commit) {
    errors.push(
      `The note is on the ${side === 'HEAD' ? 'head' : 'merge-base'} side, but ${commit.slice(0, 7)} is not the PR's ${side === 'HEAD' ? 'head' : 'merge-base'}: reload the PR and try again`,
    )
  }
  if (typeof body.note !== 'string' || !NOTE_WORDS.has(body.note))
    errors.push('note must be CONDITION, GUARD, EFFECT or NOTE')
  const text = typeof body.text === 'string' ? body.text : ''
  if (text.trim() === '' || [...text].length > 300) errors.push('The note is 1 to 300 characters')
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u001f\u007f]/.test(text)) errors.push('The note is one line of plain text')
  const t = body.target ?? {}
  const symbolOk = (s: unknown): s is string => typeof s === 'string' && SYMBOL_TEXT.test(s)
  const known = (s: string) => KNOWN_SYMBOLS.has(s) || !NOTE_COMMITS[pr]
  if (t.symbol !== undefined) {
    if (t.caller !== undefined || t.callee !== undefined)
      errors.push('target is either {symbol} or {caller, callee}, not both')
    else if (!symbolOk(t.symbol)) errors.push('target.symbol is not a symbol id')
    else if (!known(t.symbol))
      errors.push(`The index has no symbol ${t.symbol} at this commit: pick a method it knows`)
  } else if (symbolOk(t.caller) && symbolOk(t.callee)) {
    if (!known(t.caller) || !known(t.callee))
      errors.push('The index has no call between these two methods at this commit')
    if (
      t.line !== undefined &&
      !(typeof t.line === 'number' && Number.isInteger(t.line) && t.line >= 1)
    )
      errors.push('target.line is a line number from 1')
  } else {
    errors.push('target needs {symbol}, or {caller, callee} with an optional line')
  }
  return errors
}

/** The new note as the page serves it: source USER, its target resolved at the commit it was written at. */
function userNote(pr: number, body: Required<NoteBody>): Annotation {
  const n = ++userNoteSeq
  const side = body.side as Side
  const commit = body.commit as string
  const t = body.target
  const decls = pr === FLOW_MOCK_PR ? FLOW_DECLARATIONS : declarations
  const ref =
    typeof t.symbol === 'string'
      ? codeRef(commit, side, { symbol: t.symbol })
      : (() => {
          const caller = t.caller as string
          const at = decls.get(caller)
          const line = typeof t.line === 'number' ? t.line : undefined
          return codeRef(commit, side, {
            ...(at && line ? { path: at.path, lines: [line, line] as [number, number] } : {}),
            symbol: caller,
            callee: t.callee as string,
          })
        })()
  const decl = ref.symbol && !ref.callee ? decls.get(ref.symbol) : undefined
  const at = decl
    ? codeRef(commit, side, { path: decl.path, lines: decl.lines, symbol: ref.symbol })
    : ref
  return annotation({
    nativeId: `user-${n}`,
    source: 'USER',
    targets: [
      {
        ref,
        role: 'PRIMARY',
        resolved: {
          state: 'CURRENT',
          at,
          inDiff: !!at.path && changedPaths.has(at.path) && pr === DIFF_MOCK_PR,
        },
      },
    ],
    title: (body.text as string).trim(),
    state: 'current',
    tone: 'accent',
    data: {
      kind: 'graph-note',
      note: body.note as (typeof NOTE_TYPES)[number],
      ...(ref.callee ? { confidence: 'RESOLVED' as const } : {}),
    },
    owner: { kind: 'graph-note', id: `user-${n}` },
    provenance: { commit, at: new Date().toISOString(), by: 'you' },
  })
}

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
  const { files, kinds, stale } = checkItems(items)
  const missing = Object.keys(REGISTRY).filter((k) => !kinds.has(k))
  if (missing.length) throw new Error(`annotation mocks miss kinds: ${missing.join(', ')}`)
  if (files.size < 30) throw new Error(`annotation mocks touch only ${files.size} files`)
  if (stale < 5) throw new Error('annotation mocks need stale targets')
}

/** The Flow mock PR's page and any user note keep the same per-item rules. */
export function checkItemMocks(items: readonly Annotation[]) {
  checkItems(items)
}

function checkItems(items: readonly Annotation[]) {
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
  return { files, kinds, stale }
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
  const all =
    pr === FLOW_MOCK_PR
      ? [...FLOW_ANNOTATION_ITEMS, ...userNotesOf(pr)]
      : [...ANNOTATION_MOCK_ITEMS, ...userNotesOf(pr)]
  const items = analysing
    ? threads.slice(0, 2)
    : all.filter(
        (a) =>
          (kinds.length === 0 || kinds.includes(a.kind)) &&
          (sources.length === 0 || sources.includes(a.source)) &&
          (paths.length === 0 ||
            a.targets.some((t) => {
              const p = (t.resolved.at ?? t.ref).path
              return p !== undefined && paths.includes(p)
            })),
      )
  const flow = pr === FLOW_MOCK_PR
  return {
    pr,
    head: flow ? FLOW_MOCK_HEAD : DIFF_MOCK_HEAD,
    mergeBase: flow ? FLOW_MOCK_BASE : DIFF_MOCK_BASE,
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
    ...userNotesOf(pr),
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

/**
 * `/api/meta` with "Add a note" turned on (`user-graph-notes`, REF-5) for the mocked app and its e2e: the mock serves
 * the endpoint the real app does not yet. The rest is `mocks/meta.ts`'s, as the app sends it. It belongs in that file
 * (the coordinator's): kept here until it moves.
 */
export const USER_NOTES_META = {
  ...MOCK_META,
  // As the drafts mock serves it, which this handler goes before
  githubUrl: MOCK_GITHUB_URL,
  features: { ...MOCK_META.features, 'user-graph-notes': true },
}
export const userNotesMetaHandler = http.get('/api/meta', () => HttpResponse.json(USER_NOTES_META))

export const annotationHandlers = [
  userNotesMetaHandler,
  http.get('/api/prs/:n/annotations', async ({ params, request }) => {
    const pr = Number(params.n)
    const url = new URL(request.url)
    if (pr !== ANNOTATION_MOCK_PR && pr !== ANNOTATION_ANALYSING_PR && pr !== FLOW_MOCK_PR) {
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
    // A note the user adds changes the page: its ETag with it
    const etag = `"ann-${pr}-v1-${url.search.length}-${userNotesOf(pr).length}"`
    if (request.headers.get('If-None-Match') === etag) {
      return new HttpResponse(null, {
        status: 304,
        headers: { ETag: etag },
      })
    }
    return HttpResponse.json(annotationPage(pr, url), {
      headers: { ETag: etag },
    })
  }),

  // A user-written graph note (Q6): not in the contract yet, answered as the app will (features/annotations/notes.ts)
  http.post('/api/prs/:n/graph-notes', async ({ params, request }) => {
    const pr = Number(params.n)
    if (!Number.isSafeInteger(pr) || pr < 1) return new HttpResponse(null, { status: 404 })
    if (!request.headers.get('X-Skeptic-Session')) {
      return HttpResponse.json(
        { type: 'about:blank', title: 'Forbidden', status: 403 },
        { status: 403, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    const body = (await request.json().catch(() => ({}))) as NoteBody
    const errors = noteBodyErrors(pr, body ?? {})
    if (errors.length > 0) {
      return HttpResponse.json(
        { type: 'about:blank', title: 'The note was refused', status: 400, errors },
        { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    const note = userNote(pr, body as Required<NoteBody>)
    userNotes.set(pr, [...userNotesOf(pr), note])
    return HttpResponse.json(note, { status: 201 })
  }),

  http.get('/api/code/:sha/symbol', ({ params, request }) => {
    const flow = params.sha === FLOW_MOCK_HEAD
    if (params.sha !== DIFF_MOCK_HEAD && !flow) return undefined
    const id = new URL(request.url).searchParams.get('symbol') ?? ''
    const decl = (flow ? FLOW_DECLARATIONS : declarations).get(id)
    const index = { commit: flow ? FLOW_MOCK_HEAD : DIFF_MOCK_HEAD, state: 'READY' as const }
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
