import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

type Schemas = components['schemas']
type CallSite = Schemas['CallSite']
type CallSites = Schemas['CallSites']
type EntryPoint = Schemas['EntryPoint']
type EntryPaths = Schemas['EntryPaths']
type Edge = Schemas['Edge']
type Finding = Schemas['Finding']
type IndexState = Schemas['IndexState']
type NewFlow = Schemas['NewFlow']
type Proposal = Schemas['Proposal']

/**
 * A small call graph around `ExperimentService.save` for the Flow view (UI-5), shaped by contracts/openapi.yaml:
 * five entry points of different kinds, a GraphQL wrapper, a dispatch edge, a by-name edge, and a graph diff
 * against a base. The handlers answer for the commits and the PR below only and fall through otherwise, so they
 * go first in `handlers.ts`. One display name is hostile on purpose: it must reach the page only as text.
 */
export const FLOW_MOCK_HEAD = 'f10e000000000000000000000000000000000001'
export const FLOW_MOCK_BASE = 'f10e000000000000000000000000000000000002'
export const FLOW_NOT_INDEXED = 'f10e000000000000000000000000000000000003'
export const FLOW_INDEXING = 'f10e000000000000000000000000000000000004'
export const FLOW_FAILED = 'f10e000000000000000000000000000000000005'
/** Indexed as before IDX-2: main methods and tests only, so the answer carries `coverageNotes`. */
export const FLOW_MAIN_ONLY = 'f10e000000000000000000000000000000000006'
export const FLOW_MOCK_PR = 18400

export const HOSTILE_FLOW_MARK = 'window.__flowXss'

const P = 'io.netspring.polymon.experiments'
const G = 'io.netspring.polymon.handlers.graphql'
const R = 'io.netspring.polymon.handlers.rest'
const DFE = 'graphql.schema.DataFetchingEnvironment'

const java = (pkg: string, name: string) =>
  `polymon/src/main/java/${pkg.replaceAll('.', '/')}/${name}.java`

export const FLOW_PATHS = {
  service: java(P, 'ExperimentService'),
  fetchers: java(G, 'ExperimentFetchers'),
  common: java(G, 'CommonFetchers'),
  wiring: java(G, 'ExperimentWiring'),
  copier: java(P, 'ExperimentCopier'),
  importer: java(P, 'ExperimentImporter'),
  controller: java(R, 'ExperimentImportController'),
  cleanup: java(P, 'ExperimentCleanupJob'),
  archiver: java(P, 'ExperimentArchiver'),
  guard: java(P, 'OrgGuard'),
  seeder: java(P, 'ExperimentSeeder'),
  test: `polymon/src/test/java/${P.replaceAll('.', '/')}/ExperimentServiceTest.java`,
}

export const FLOW = {
  save: `${P}.ExperimentService#save(${P}.Experiment,${P}.OrgId)`,
  purge: `${P}.ExperimentService#purgeArchived()`,
  saveMutation: `${G}.ExperimentFetchers#saveExperiment(${DFE})`,
  duplicateMutation: `${G}.ExperimentFetchers#duplicateExperiment(${DFE})`,
  sync: `${G}.CommonFetchers#sync(java.util.function.Function)`,
  wiring: `${G}.ExperimentWiring#register(graphql.schema.idl.RuntimeWiring.Builder)`,
  copier: `${P}.ExperimentCopier#copy(${P}.Experiment)`,
  importer: `${P}.ExperimentImporter#importOne(${P}.ExperimentDto)`,
  importAll: `${R}.ExperimentImportController#importAll(java.util.List)`,
  cleanup: `${P}.ExperimentCleanupJob#run()`,
  archiver: `${P}.ExperimentArchiver#archive(${P}.Experiment)`,
  store: `${P}.ExperimentStore#save(${P}.Experiment,${P}.OrgId)`,
  test: `${P}.ExperimentServiceTest#savesPerOrg()`,
  guard: `${P}.OrgGuard#require(${P}.OrgId,${P}.Experiment)`,
  daoSave: `${P}.ExperimentDao#save(${P}.Experiment)`,
  audit: `${P}.AuditLog#record(java.lang.String)`,
  orgEquals: `${P}.OrgId#equals(java.lang.Object)`,
  violation: `${P}.TenantViolation#<init>(java.lang.String)`,
  seeder: `${P}.ExperimentSeeder#main(java.lang.String[])`,
  /** Called only from inside the wrapper: a path search stops at the wrapper (GRF-2). */
  scope: `${G}.CommonFetchers#scopeToOrg(${DFE})`,
} as const

const entry = (
  symbol: string,
  kind: EntryPoint['kind'],
  displayName: string,
  detail?: Record<string, string>,
): EntryPoint => ({ symbol, kind, displayName, crossCutting: false, ...(detail ? { detail } : {}) })

export const FLOW_ENTRIES = {
  save: entry(FLOW.saveMutation, 'GRAPHQL_MUTATION', 'GraphQL mutation saveExperiment', {
    at: `${FLOW_PATHS.wiring}:31`,
    type: 'Mutation',
    field: 'saveExperiment',
    wrapper: FLOW.sync,
  }),
  duplicate: entry(
    FLOW.duplicateMutation,
    'GRAPHQL_MUTATION',
    'GraphQL mutation duplicateExperiment',
    {
      at: `${FLOW_PATHS.wiring}:34`,
      type: 'Mutation',
      field: 'duplicateExperiment',
      wrapper: FLOW.sync,
    },
  ),
  importAll: entry(FLOW.importAll, 'REST', 'POST /api/experiments/import', {
    verb: 'POST',
    path: '/api/experiments/import',
    class: `${R}.ExperimentImportController`,
  }),
  cleanup: entry(FLOW.cleanup, 'BACKGROUND', 'Scheduled task in ExperimentCleanupJob#start', {
    scheduler: 'ScheduledExecutorService#scheduleAtFixedRate',
  }),
  test: entry(FLOW.test, 'TEST', 'Test ExperimentServiceTest#savesPerOrg'),
  seeder: entry(
    FLOW.seeder,
    'MAIN',
    `Main ExperimentSeeder <img src=x onerror="${HOSTILE_FLOW_MARK}=true">`,
  ),
}

const ENTRY_BY_SYMBOL = new Map(Object.values(FLOW_ENTRIES).map((e) => [e.symbol, e]))

interface MockEdge {
  caller: string
  callee: string
  path: string
  line: number
  confidence?: CallSite['confidence']
  via?: string
  kind?: CallSite['kind']
}

/** The call edges at the head. */
const HEAD_EDGES: MockEdge[] = [
  { caller: FLOW.saveMutation, callee: FLOW.save, path: FLOW_PATHS.fetchers, line: 48 },
  { caller: FLOW.duplicateMutation, callee: FLOW.copier, path: FLOW_PATHS.fetchers, line: 61 },
  { caller: FLOW.copier, callee: FLOW.save, path: FLOW_PATHS.copier, line: 19 },
  { caller: FLOW.importAll, callee: FLOW.importer, path: FLOW_PATHS.controller, line: 27 },
  {
    caller: FLOW.importer,
    callee: FLOW.save,
    path: FLOW_PATHS.importer,
    line: 22,
    confidence: 'NAME',
  },
  { caller: FLOW.cleanup, callee: FLOW.archiver, path: FLOW_PATHS.cleanup, line: 15 },
  {
    caller: FLOW.archiver,
    callee: FLOW.save,
    path: FLOW_PATHS.archiver,
    line: 33,
    confidence: 'DISPATCH',
    via: FLOW.store,
  },
  { caller: FLOW.test, callee: FLOW.save, path: FLOW_PATHS.test, line: 40 },
  { caller: FLOW.save, callee: FLOW.guard, path: FLOW_PATHS.service, line: 43 },
  { caller: FLOW.save, callee: FLOW.daoSave, path: FLOW_PATHS.service, line: 45 },
  { caller: FLOW.guard, callee: FLOW.orgEquals, path: FLOW_PATHS.guard, line: 12 },
  {
    caller: FLOW.guard,
    callee: FLOW.violation,
    path: FLOW_PATHS.guard,
    line: 13,
    kind: 'CONSTRUCTOR_CALL',
  },
  { caller: FLOW.seeder, callee: FLOW.importer, path: FLOW_PATHS.seeder, line: 9 },
  { caller: FLOW.wiring, callee: FLOW.sync, path: FLOW_PATHS.wiring, line: 31 },
  { caller: FLOW.sync, callee: FLOW.scope, path: FLOW_PATHS.common, line: 18 },
]

/** The edges the PR added and removed: `save` now checks the org, no longer audits, and the importer saves. */
export const FLOW_DIFF: { added: Edge[]; removed: Edge[] } = {
  added: [
    { from: FLOW.save, to: FLOW.guard, kind: 'CALL' },
    { from: FLOW.importer, to: FLOW.save, kind: 'CALL' },
  ],
  removed: [{ from: FLOW.save, to: FLOW.audit, kind: 'CALL' }],
}

/** How many GraphQL fields the wrapper wraps at the head, as GRF-2 counts them. */
export const FLOW_SYNC_WRAPS = 571

/** GRF-2's answer for the wrapper, as the app sends it on both endpoints. */
function syncCrossCutting(): NonNullable<EntryPaths['crossCutting']> {
  return {
    symbol: FLOW.sync,
    kind: 'GRAPHQL_WRAPPER',
    wraps: FLOW_SYNC_WRAPS,
    wrappedKinds: ['GRAPHQL_MUTATION', 'GRAPHQL_FIELD', 'GRAPHQL_QUERY'],
    sample: [FLOW_ENTRIES.save, FLOW_ENTRIES.duplicate],
    note: `Every GraphQL fetcher registered through CommonFetchers#sync: ${FLOW_SYNC_WRAPS} fields.`,
  }
}

const site = (edge: MockEdge, depth: number): CallSite => {
  const callerEntry = ENTRY_BY_SYMBOL.get(edge.caller)
  return {
    caller: edge.caller,
    callee: edge.callee,
    path: edge.path,
    line: edge.line,
    kind: edge.kind ?? 'CALL',
    confidence: edge.confidence ?? 'RESOLVED',
    ...(edge.via ? { via: edge.via } : {}),
    depth,
    ...(callerEntry ? { callerEntryPoint: callerEntry } : {}),
  }
}

const KNOWN = new Set<string>([
  ...HEAD_EDGES.flatMap((e) => [e.caller, e.callee]),
  FLOW.purge,
  FLOW.audit,
])

function indexOf(sha: string): IndexState {
  const ready = (commit: string): IndexState => ({
    commit,
    state: 'READY',
    files: 4210,
    resolutionRate: 0.998,
    unresolvedTypes: {},
    skippedUnits: 0,
  })
  switch (sha) {
    case FLOW_NOT_INDEXED:
      return { commit: sha, state: 'NOT_INDEXED' }
    case FLOW_INDEXING:
      return { commit: sha, state: 'INDEXING' }
    case FLOW_FAILED:
      return { commit: sha, state: 'FAILED' }
    default:
      return ready(sha)
  }
}

const isFlowSha = (sha: unknown): sha is string =>
  typeof sha === 'string' && sha.startsWith('f10e00000000000000000000000000000000000')

const notFound = () => HttpResponse.json({ title: 'Not found', status: 404 }, { status: 404 })
const badRequest = (errors?: string[]) =>
  HttpResponse.json(
    { title: 'Bad request', status: 400, ...(errors ? { errors } : {}) },
    { status: 400 },
  )

function symbolQuery(request: Request): string | undefined {
  const symbol = new URL(request.url).searchParams.get('symbol')
  return symbol && /^\S{1,2048}$/.test(symbol) ? symbol : undefined
}

export const FLOW_EMPTY_REASONS = [
  'Not proof of dead code: the index sees only calls written in Java source at this commit.',
  'Spring or framework wiring: beans, listeners, GraphQL and servlet wiring call it without a call in the source.',
]

export const FLOW_COVERAGE_NOTES = [
  'Entry points: the index at this commit records only main methods, so GraphQL resolvers, REST handlers, servlet filters, migrations and background jobs are not entry points yet, and no path to them is found.',
]

const ALL_KINDS: NonNullable<EntryPaths['entryPointKinds']> = [
  'BACKGROUND',
  'GRAPHQL_MUTATION',
  'GRAPHQL_QUERY',
  'MAIN',
  'REST',
  'TEST',
]

/** One shortest path per entry point reaching `symbol`, breadth first up the callers. */
function entryPathsOf(symbol: string, kinds: ReadonlySet<EntryPoint['kind']>) {
  const paths: Schemas['EntryPath'][] = []
  const seen = new Set<string>([symbol])
  let frontier: { symbol: string; steps: CallSite[] }[] = [{ symbol, steps: [] }]
  for (let depth = 1; depth <= 8 && frontier.length > 0; depth++) {
    const next: typeof frontier = []
    for (const item of frontier) {
      for (const edge of HEAD_EDGES.filter((e) => e.callee === item.symbol)) {
        if (seen.has(edge.caller)) continue
        seen.add(edge.caller)
        const steps = [site(edge, depth), ...item.steps]
        const entryPoint = ENTRY_BY_SYMBOL.get(edge.caller)
        if (entryPoint && kinds.has(entryPoint.kind)) paths.push({ entryPoint, steps })
        else if (!entryPoint) next.push({ symbol: edge.caller, steps })
      }
    }
    frontier = next
  }
  // Steps run from the entry point down: depth counts from the entry point
  return paths.map((p) => ({
    ...p,
    steps: p.steps.map((s, i) => ({ ...s, depth: i + 1 })),
  }))
}

// -------------------------------------------------------------------- findings of the mock PR

const finding = (
  n: string,
  severity: Finding['severity'],
  title: string,
  anchor: { path: string; start: number; end: number },
  flow: Finding['flow'],
): Finding => ({
  key: `01JF6F10W00000000000000${n}`,
  pr: FLOW_MOCK_PR,
  fileId: `${FLOW_MOCK_PR}-${severity[0]}${n.slice(-1)}`,
  severity,
  title,
  origin: 'FILE',
  status: 'OPEN',
  anchors: [
    {
      commit: FLOW_MOCK_HEAD,
      path: anchor.path,
      side: 'HEAD',
      lines: { start: anchor.start, end: anchor.end },
      role: 'PRIMARY',
      derived: false,
    },
  ],
  flow,
  pendingEdits: [],
})

export const FLOW_FINDINGS: Finding[] = [
  finding(
    'B01',
    'BLOCKER',
    'Tenant leak when the guard is skipped',
    { path: FLOW_PATHS.service, start: 43, end: 45 },
    [
      { symbol: FLOW.saveMutation, path: FLOW_PATHS.fetchers, line: 48, note: '', computed: true },
      { symbol: FLOW.save, path: FLOW_PATHS.service, line: 43, note: '', computed: true },
    ],
  ),
  finding(
    'W01',
    'WARNING',
    'Import saves without an org',
    { path: FLOW_PATHS.importer, start: 22, end: 22 },
    [{ symbol: FLOW.importer, path: FLOW_PATHS.importer, line: 22, note: '', computed: true }],
  ),
  finding(
    'S01',
    'SUGGESTION',
    'Name the retry limit',
    { path: 'polymon/src/main/resources/application.yaml', start: 12, end: 12 },
    [],
  ),
]

// -------------------------------------------------------------------- flow proposals

/** A question the overlay already has: proposing it again is refused (DESIGN §10). */
export const FLOW_EXISTING_TITLE = 'How is an experiment saved?'

const NOTE_MAX = 200

/** The flows the mock took, for tests. */
export const proposedFlows: NewFlow[] = []

function validateFlow(body: Partial<NewFlow>): string[] {
  const errors: string[] = []
  if (!body.module) errors.push('module: a module is required')
  if (!body.title || body.title.length > 200) errors.push('title: 1 to 200 characters')
  if (!body.commit || !/^[0-9a-f]{40}$/.test(body.commit)) errors.push('commit: a full commit')
  if (!Array.isArray(body.steps) || body.steps.length < 2) errors.push('steps: at least two')
  for (const [i, step] of (body.steps ?? []).entries()) {
    if ((step.note ?? '').length > NOTE_MAX) errors.push(`steps[${i}].note: at most 200 characters`)
  }
  if (body.title === FLOW_EXISTING_TITLE) {
    errors.push(
      `A flow with the question "${FLOW_EXISTING_TITLE}" already exists in module ${body.module}. Replace it from the overlay view.`,
    )
  }
  return errors
}

// -------------------------------------------------------------------- handlers

function callSites(sha: string, symbol: string, sites: CallSite[], extra: Partial<CallSites> = {}) {
  return HttpResponse.json({
    index: indexOf(sha),
    symbol,
    sites,
    truncated: false,
    declared: true,
    ...extra,
  } satisfies CallSites)
}

export const flowHandlers = [
  http.get('/api/code/:sha/entry-paths', ({ params, request }) => {
    if (!isFlowSha(params.sha)) return undefined
    const sha = params.sha
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    const index = indexOf(sha)
    if (index.state !== 'READY') {
      return HttpResponse.json({ index, symbol, paths: [], truncated: false } satisfies EntryPaths)
    }
    if (!KNOWN.has(symbol)) return notFound()
    const mainOnly = sha === FLOW_MAIN_ONLY
    const kinds = new Set<EntryPoint['kind']>(mainOnly ? ['MAIN', 'TEST'] : ALL_KINDS)
    // GRF-2: a path search from a wrapper, or from code only the wrapper calls, traces nothing and says how much the
    // wrapper wraps
    const wrapper = symbol === FLOW.sync || symbol === FLOW.scope
    const paths = wrapper ? [] : entryPathsOf(symbol, kinds)
    return HttpResponse.json({
      index,
      symbol,
      paths,
      truncated: false,
      ...(paths.length === 0 && !wrapper ? { emptyReasons: FLOW_EMPTY_REASONS } : {}),
      entryPointKinds: mainOnly ? ['MAIN'] : ALL_KINDS.filter((k) => k !== 'TEST'),
      testsFrom: mainOnly ? 'TEST_ANNOTATIONS' : 'ENTRY_POINTS',
      ...(mainOnly ? { coverageNotes: FLOW_COVERAGE_NOTES } : {}),
      ...(wrapper ? { crossCutting: syncCrossCutting() } : {}),
    } satisfies EntryPaths)
  }),

  http.get('/api/code/:sha/callers', ({ params, request }) => {
    if (!isFlowSha(params.sha)) return undefined
    const sha = params.sha
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    if (indexOf(sha).state !== 'READY') return callSites(sha, symbol, [])
    if (!KNOWN.has(symbol)) return notFound()
    const sites = HEAD_EDGES.filter((e) => e.callee === symbol).map((e) => site(e, 1))
    return callSites(sha, symbol, sites, {
      ...(sites.length === 0 ? { emptyReasons: FLOW_EMPTY_REASONS } : {}),
      ...(symbol === FLOW.sync ? { crossCutting: syncCrossCutting() } : {}),
    })
  }),

  http.get('/api/code/:sha/callees', ({ params, request }) => {
    if (!isFlowSha(params.sha)) return undefined
    const sha = params.sha
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    if (indexOf(sha).state !== 'READY') return callSites(sha, symbol, [])
    if (!KNOWN.has(symbol)) return notFound()
    return callSites(
      sha,
      symbol,
      HEAD_EDGES.filter((e) => e.caller === symbol).map((e) => site(e, 1)),
    )
  }),

  http.get('/api/code/:sha/graph-diff', ({ params, request }) => {
    if (!isFlowSha(params.sha)) return undefined
    const sha = params.sha
    const url = new URL(request.url)
    const base = url.searchParams.get('base') ?? ''
    if (!/^[0-9a-f]{40}$/.test(base)) return badRequest()
    if (!isFlowSha(base)) return notFound()
    const symbol = url.searchParams.get('symbol')
    const notReady = [sha, base].filter((c) => indexOf(c).state !== 'READY')
    const touches = (e: Edge) => !symbol || e.from === symbol || e.to === symbol
    const same = sha === base || notReady.length > 0
    return HttpResponse.json({
      index: indexOf(sha),
      baseIndex: indexOf(base),
      added: same ? [] : FLOW_DIFF.added.filter(touches),
      removed: same ? [] : FLOW_DIFF.removed.filter(touches),
      truncated: false,
      notReady,
    } satisfies Schemas['GraphDiff'])
  }),

  http.get('/api/prs/:n/findings', ({ params }) => {
    if (Number(params.n) !== FLOW_MOCK_PR) return undefined
    return HttpResponse.json(FLOW_FINDINGS)
  }),

  http.post('/api/overlay/flow', async ({ request }) => {
    const body = (await request.json()) as Partial<NewFlow>
    const errors = validateFlow(body)
    if (errors.length > 0) return badRequest(errors)
    proposedFlows.push(body as NewFlow)
    const proposal: Proposal = {
      id: `flow-${proposedFlows.length}`,
      kind: 'FLOW',
      module: body.module!,
      payload: body as Proposal['payload'],
      validation: { ok: true, errors: [] },
      status: 'proposed',
      createdAt: '2026-12-11T10:00:00Z',
    }
    return HttpResponse.json(proposal, { status: 201 })
  }),
]
