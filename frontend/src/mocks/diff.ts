import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

type Schemas = components['schemas']
type ChangedFile = Schemas['ChangedFile']
type FileDiff = Schemas['FileDiff']
type Hunk = Schemas['Hunk']
type DiffLine = Schemas['DiffLine']
type Finding = Schemas['Finding']
type Hint = Schemas['Hint']
type ReviewThread = Schemas['ReviewThread']
type PrDetail = Schemas['PrDetail']

/**
 * A synthetic 40-file PR for the workspace diff (UI-3), shaped by contracts/openapi.yaml. Files are
 * generated from a fixed seed, so every run sees the same lines. Some strings are hostile on purpose:
 * they must reach the page only as text or through the sanitiser.
 */
export const DIFF_MOCK_PR = 18340
export const DIFF_MOCK_HEAD = 'c0ffee0000000000000000000000000000018340'
export const DIFF_MOCK_BASE = 'ba5e000000000000000000000000000000018340'
export const DIFF_MOCK_FILE_COUNT = 40

export const HOSTILE_PATH = 'docs/<img src=x onerror=alert(1)>.md'
export const HOSTILE_LINE = '<script>window.__diffXss = true</script>'
export const HOSTILE_MARKDOWN =
  'Look <img src=x onerror="window.__diffXss=true"> here [click](javascript:window.__diffXss=true) ![t](https://evil.example/t.gif)'

const CONTEXT = 3

interface MockFile {
  changed: ChangedFile
  diff: FileDiff
  base?: string[]
  head?: string[]
}

interface Edit {
  /** Base index (0-based) where the edit starts. */
  at: number
  remove: number
  add: string[]
}

/** Deterministic pseudo-random numbers (mulberry32). */
function random(seed: number) {
  let state = seed >>> 0
  return () => {
    state = (state + 0x6d2b79f5) >>> 0
    let t = state
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

const DIRS = [
  'polymon/src/main/java/io/netspring/polymon/experiments',
  'polymon/src/main/java/io/netspring/polymon/handlers',
  'polymon/src/test/java/io/netspring/polymon/experiments',
  'firewatch/src/main/java/io/netspring/firewatch',
  'common/src/main/java/io/netspring/common/util',
]

function pathOf(i: number): string {
  if (i === 33) return HOSTILE_PATH
  if (i === 29) return 'docs/images/diagram.png'
  return `${DIRS[i % DIRS.length]}/Experiment${String(i).padStart(2, '0')}Service.java`
}

function javaLine(file: number, n: number, variant: string): string {
  return `        int value${n} = compute${variant}(${file}, ${n}); // ${variant} line ${n}`
}

/** Turns base lines and edits into head lines and hunks with three lines of context. */
function applyEdits(base: string[], edits: Edit[]): { head: string[]; hunks: Hunk[] } {
  const ops: DiffLine[] = []
  const head: string[] = []
  let b = 0
  const pushContext = (until: number) => {
    for (; b < until; b++) {
      head.push(base[b])
      ops.push({ kind: 'CONTEXT', baseLine: b + 1, headLine: head.length, text: base[b] })
    }
  }
  for (const edit of edits) {
    pushContext(edit.at)
    for (let k = 0; k < edit.remove; k++, b++) {
      ops.push({ kind: 'REMOVED', baseLine: b + 1, text: base[b] })
    }
    for (const text of edit.add) {
      head.push(text)
      ops.push({ kind: 'ADDED', headLine: head.length, text })
    }
  }
  pushContext(base.length)

  const changed = ops.flatMap((op, index) => (op.kind === 'CONTEXT' ? [] : [index]))
  const ranges: [number, number][] = []
  for (const index of changed) {
    const start = Math.max(0, index - CONTEXT)
    const end = Math.min(ops.length - 1, index + CONTEXT)
    const last = ranges[ranges.length - 1]
    if (last && start <= last[1] + 1) last[1] = Math.max(last[1], end)
    else ranges.push([start, end])
  }
  const hunks = ranges.map(([start, end]) => {
    const lines = ops.slice(start, end + 1)
    let baseBefore = 0
    let headBefore = 0
    for (const op of ops.slice(0, start)) {
      if (op.kind !== 'ADDED') baseBefore++
      if (op.kind !== 'REMOVED') headBefore++
    }
    const baseCount = lines.filter((line) => line.kind !== 'ADDED').length
    const headCount = lines.filter((line) => line.kind !== 'REMOVED').length
    return {
      baseStart: baseCount === 0 ? baseBefore : baseBefore + 1,
      baseCount,
      headStart: headCount === 0 ? headBefore : headBefore + 1,
      headCount,
      section: 'public void process()',
      lines,
    }
  })
  return { head, hunks }
}

function generateFile(i: number): MockFile {
  const rand = random(1000 + i)
  const path = pathOf(i)
  if (i === 29) {
    const changed: ChangedFile = {
      path,
      change: 'MODIFIED',
      additions: 0,
      deletions: 0,
      binary: true,
      layer: 'docs',
      viewed: false,
    }
    return { changed, diff: { path, change: 'MODIFIED', binary: true, hunks: [] } }
  }
  const size = i % 13 === 0 ? 1200 : 60 + Math.floor(rand() * 300)
  const change: ChangedFile['change'] =
    i === 7 ? 'ADDED' : i === 13 ? 'DELETED' : i === 21 ? 'RENAMED' : 'MODIFIED'
  const basePath = change === 'RENAMED' ? path.replace('Service', 'OldService') : undefined
  const base =
    change === 'ADDED' ? [] : Array.from({ length: size }, (_, n) => javaLine(i, n + 1, 'Old'))

  let edits: Edit[]
  if (change === 'ADDED') {
    edits = [
      { at: 0, remove: 0, add: Array.from({ length: 40 }, (_, n) => javaLine(i, n + 1, 'New')) },
    ]
  } else if (change === 'DELETED') {
    edits = [{ at: 0, remove: base.length, add: [] }]
  } else {
    const count = 1 + Math.floor(rand() * 4)
    edits = []
    let at = 5 + Math.floor(rand() * 20)
    for (let e = 0; e < count && at < size - 10; e++) {
      const remove = Math.floor(rand() * 4)
      const add = Array.from({ length: (remove === 0 ? 1 : 0) + Math.floor(rand() * 6) }, (_, n) =>
        javaLine(i, at + n + 1, 'New'),
      )
      if (i === 33 && e === 0) add.push(HOSTILE_LINE)
      edits.push({ at, remove, add })
      at += remove + 15 + Math.floor(rand() * 60)
    }
  }
  const { head, hunks } = applyEdits(base, edits)
  const additions = hunks.flatMap((h) => h.lines).filter((l) => l.kind === 'ADDED').length
  const deletions = hunks.flatMap((h) => h.lines).filter((l) => l.kind === 'REMOVED').length
  const changed: ChangedFile = {
    path,
    ...(basePath ? { basePath, similarity: 92 } : {}),
    change,
    additions,
    deletions,
    binary: false,
    layer: path.startsWith('docs/') ? 'docs' : path.includes('/test/') ? 'test' : 'polymon',
    viewed: i % 9 === 4,
  }
  const diff: FileDiff = {
    path,
    ...(basePath ? { basePath } : {}),
    change,
    binary: false,
    mergeBase: DIFF_MOCK_BASE,
    head: DIFF_MOCK_HEAD,
    hunks,
  }
  return {
    changed,
    diff,
    base: change === 'ADDED' ? undefined : base,
    head: change === 'DELETED' ? undefined : head,
  }
}

const files: MockFile[] = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => generateFile(i))

function linesOf(file: number, kind: DiffLine['kind']): DiffLine[] {
  return files[file].diff.hunks.flatMap((hunk) => hunk.lines).filter((line) => line.kind === kind)
}

function firstAdded(file: number): number {
  return linesOf(file, 'ADDED')[0].headLine!
}

const ULID_PREFIX = '01JE0DFF'
const ulid = (n: number) => `${ULID_PREFIX}${'A'.repeat(16)}${String(n).padStart(2, '0')}`

function anchor(file: number, side: 'BASE' | 'HEAD', start: number, end = start) {
  return {
    commit: side === 'HEAD' ? DIFF_MOCK_HEAD : DIFF_MOCK_BASE,
    path: files[file].changed.path,
    side,
    lines: { start, end },
    role: 'PRIMARY' as const,
    derived: false,
  }
}

function finding(
  n: number,
  severity: Finding['severity'],
  title: string,
  body: string,
  anchors: Finding['anchors'],
): Finding {
  const letter = severity[0]
  return {
    key: ulid(n),
    pr: DIFF_MOCK_PR,
    fileId: `${DIFF_MOCK_PR}-${letter}${n}`,
    severity,
    title,
    body,
    introduced: 'INTRODUCED',
    origin: 'FILE',
    status: 'OPEN',
    anchors,
    flow: [],
    pendingEdits: [],
  }
}

/** A head line of file 0 that is not part of any hunk, for an anchor outside the diff. */
function lineOutsideHunks(file: number): number {
  const shown = new Set(
    files[file].diff.hunks.flatMap((h) => h.lines.map((l) => l.headLine).filter(Boolean)),
  )
  let line = files[file].head!.length
  while (shown.has(line)) line--
  return line
}

export const diffMockFindings: Finding[] = [
  finding(1, 'BLOCKER', 'Missing org scope on experiment lookup', 'The lookup ignores the org.', [
    anchor(0, 'HEAD', firstAdded(0)),
  ]),
  finding(2, 'WARNING', '<b>Unescaped</b> title stays text', HOSTILE_MARKDOWN, [
    anchor(1, 'HEAD', firstAdded(1)),
  ]),
  finding(3, 'WARNING', 'Removed guard was load-bearing', 'The removed check protected callers.', [
    anchor(2, 'BASE', linesOf(2, 'REMOVED')[0]?.baseLine ?? 1),
  ]),
  finding(4, 'SUGGESTION', 'Extract the retry policy', 'Use the shared policy.', [
    anchor(12, 'HEAD', firstAdded(12)),
  ]),
  finding(5, 'NIT', 'Name the constant', 'A named constant reads better.', [
    anchor(39, 'HEAD', firstAdded(39)),
  ]),
  finding(6, 'SUGGESTION', 'Pre-existing duplication nearby', 'Not part of this change.', [
    anchor(0, 'HEAD', lineOutsideHunks(0)),
  ]),
]

export const diffMockHints: Hint[] = [
  {
    id: 'hint-1',
    kind: 'RISK',
    text: 'Check the cache key <iframe src="https://evil.example/frame"></iframe> here.',
    state: 'new',
    anchor: anchor(0, 'HEAD', firstAdded(0)),
  },
  { id: 'hint-2', kind: 'INTENT', text: 'No anchor, so not in the diff.', state: 'new' },
]

export const diffMockThreads: ReviewThread[] = [
  {
    id: 'thread-1',
    path: files[1].changed.path,
    line: firstAdded(1),
    side: 'HEAD',
    resolved: false,
    comments: [
      { author: 'charlie', body: 'Is this <script>window.__diffXss=true</script> safe?' },
      { author: 'alice', body: 'Yes, **it is**.', createdAt: '2026-12-04T09:15:00Z' },
      // As a review bot writes on GitHub: an HTML comment and a picture of remote images before its Markdown
      {
        author: 'review-bot',
        body: '<!-- This is an auto-generated comment by a review bot -->\n<picture>\n<source media="(prefers-color-scheme: dark)" srcset="https://bot.example/dark.svg">\n<img alt="Bot" src="https://bot.example/light.svg">\n</picture>\n\n**Potential issue:** the cache key ignores the org.',
      },
    ],
  },
  {
    id: 'thread-2',
    path: files[5].changed.path,
    line: firstAdded(5),
    side: 'HEAD',
    resolved: true,
    comments: [{ author: 'bob', body: 'Fixed in the last push.' }],
  },
]

const findingCounts = new Map<string, number>()
for (const f of diffMockFindings) {
  for (const path of new Set(f.anchors.map((a) => a.path))) {
    findingCounts.set(path, (findingCounts.get(path) ?? 0) + 1)
  }
}

const initiallyViewed = new Map(files.map((f) => [f.changed.path, f.changed.viewed]))
const viewed = new Map(initiallyViewed)

/** Restores the mock's viewed state, for tests. */
export function resetDiffMocks() {
  viewed.clear()
  for (const [path, value] of initiallyViewed) viewed.set(path, value)
}

export function diffMockFile(index: number): MockFile {
  return files[index]
}

const prDetail: PrDetail = {
  number: DIFF_MOCK_PR,
  title: 'Experiment services refactor (40 files)',
  author: 'alice',
  url: `https://github.com/netspringio/netspring/pull/${DIFF_MOCK_PR}`,
  state: 'OPEN',
  head: DIFF_MOCK_HEAD,
  reviewedHead: DIFF_MOCK_HEAD,
  reviewState: 'reviewed',
  updatedAt: '2026-12-04T10:00:00Z',
  baseRef: 'master',
  mergeBase: DIFF_MOCK_BASE,
  baseTip: DIFF_MOCK_BASE,
  heads: [
    {
      head: DIFF_MOCK_HEAD,
      mergeBase: DIFF_MOCK_BASE,
      syncedAt: '2026-12-04T10:00:00Z',
      analysed: true,
      indexed: true,
    },
  ],
  stackParents: [],
  linearIds: [],
  body: 'A synthetic PR with forty files.',
}

const isMockPr = (params: Record<string, unknown>) => Number(params.n) === DIFF_MOCK_PR
const notFound = () => HttpResponse.json({ title: 'Not found', status: 404 }, { status: 404 })

function byPath(request: Request): MockFile | undefined {
  const path = new URL(request.url).searchParams.get('path')
  return files.find((f) => f.changed.path === path)
}

/** Handlers answer only for {@link DIFF_MOCK_PR} and fall through to the other mocks otherwise. */
export const diffHandlers = [
  http.get('/api/prs/:n', ({ params }) => {
    if (!isMockPr(params)) return undefined
    return HttpResponse.json(prDetail)
  }),

  http.get('/api/prs/:n/files', ({ params }) => {
    if (!isMockPr(params)) return undefined
    return HttpResponse.json(
      files.map((f) => ({
        ...f.changed,
        viewed: viewed.get(f.changed.path) ?? false,
        ...(findingCounts.has(f.changed.path)
          ? { findingCount: findingCounts.get(f.changed.path) }
          : {}),
      })),
    )
  }),

  http.get('/api/prs/:n/diff', ({ params, request }) => {
    if (!isMockPr(params)) return undefined
    const file = byPath(request)
    return file ? HttpResponse.json(file.diff) : notFound()
  }),

  http.get('/api/prs/:n/findings', ({ params }) => {
    if (!isMockPr(params)) return undefined
    return HttpResponse.json(diffMockFindings)
  }),

  http.get('/api/prs/:n/hints', ({ params }) => {
    if (!isMockPr(params)) return undefined
    return HttpResponse.json(diffMockHints)
  }),

  http.get('/api/prs/:n/threads', ({ params }) => {
    if (!isMockPr(params)) return undefined
    return HttpResponse.json(diffMockThreads)
  }),

  http.get('/api/prs/:n/review-file', ({ params }) => {
    if (!isMockPr(params)) return undefined
    return notFound()
  }),

  http.get('/api/prs/:n/viewed', ({ params, request }) => {
    if (!isMockPr(params)) return undefined
    const file = byPath(request)
    return file ? HttpResponse.json({ viewed: viewed.get(file.changed.path) ?? false }) : notFound()
  }),

  http.put('/api/prs/:n/viewed', async ({ params, request }) => {
    if (!isMockPr(params)) return undefined
    if (request.headers.get('X-Skeptic') !== '1') {
      return HttpResponse.json({ title: 'Forbidden', status: 403 }, { status: 403 })
    }
    const file = byPath(request)
    if (!file) return notFound()
    const body = (await request.json()) as { viewed: boolean }
    viewed.set(file.changed.path, body.viewed)
    return new HttpResponse(null, { status: 200 })
  }),

  http.get('/api/code/:sha/file', ({ params, request }) => {
    const path = new URL(request.url).searchParams.get('path')
    if (params.sha === DIFF_MOCK_HEAD) {
      const file = files.find((f) => f.changed.path === path)
      if (!file) return undefined
      return file.head
        ? HttpResponse.json({
            commit: DIFF_MOCK_HEAD,
            path,
            binary: false,
            content: file.head.join('\n'),
            // As the app sends it: the head is indexed (mocks/code.ts answers its navigation)
            index: {
              commit: DIFF_MOCK_HEAD,
              state: 'READY',
              files: DIFF_MOCK_FILE_COUNT,
              resolutionRate: 1,
              unresolvedTypes: {},
              skippedUnits: 0,
            },
            indexed: true,
          })
        : notFound()
    }
    if (params.sha === DIFF_MOCK_BASE) {
      const file = files.find((f) => (f.changed.basePath ?? f.changed.path) === path)
      if (!file) return undefined
      return file.base
        ? HttpResponse.json({
            commit: DIFF_MOCK_BASE,
            path,
            binary: false,
            content: file.base.join('\n'),
            index: { commit: DIFF_MOCK_BASE, state: 'NOT_INDEXED' },
            indexed: false,
          })
        : notFound()
    }
    return undefined
  }),
]

let installed: Promise<void> | undefined

/**
 * Adds these handlers to the running browser worker, in front of the shared ones. Only needed until
 * `diffHandlers` is listed in `handlers.ts`, which belongs to the coordinator.
 */
export function installDiffMocks(): Promise<void> {
  installed ??= import('./browser').then(({ worker }) => worker.use(...diffHandlers))
  return installed
}
