import { getResponse, http, HttpResponse } from 'msw'
import type { components } from '../api/schema'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR, diffMockFindings } from './diff'
import { FLOW, FLOW_ENTRIES, FLOW_MOCK_BASE, FLOW_MOCK_HEAD, flowHandlers } from './flow'

type Schemas = components['schemas']
type Plan = Schemas['Plan']
type ReviewUnit = Schemas['ReviewUnit']
type UnitBundle = Schemas['UnitBundle']
type Story = Schemas['Story']
type Anchor = Schemas['Anchor']

/**
 * The plan of the workspace mock PR (UI-8), shaped as ANA-2 renders it and APP-7 serves it at `/api/prs/{n}/units`
 * (contracts/openapi.yaml `Plan`): units in risk order with their bundles, PR-wide signals, pending decisions and
 * Explain's stories. Its units sit on the lines of the workspace mock's findings, so the badges and jumps land in the
 * mock diff. Every other PR has no plan: 404, as the app answers "analysis has not run".
 *
 * The plan's symbols are the Flow mock's (`mocks/flow.ts`): at the workspace head the Flow view is answered from that
 * graph, so the Flow tab draws something real. One signal message and one tree label are hostile on purpose.
 */
export const PLAN_MOCK_PR = DIFF_MOCK_PR
export const HOSTILE_PLAN_MARK = 'window.__planXss'
export const HOSTILE_SIGNAL = `Catch-all handler swallows <img src=x onerror="${HOSTILE_PLAN_MARK}=true"> errors`

/** The primary anchors of the workspace mock's findings, in their order (B1, W1, W2, S1, N1). */
const at = (i: number): Anchor => diffMockFindings[i].anchors[0]
const range = (a: Anchor, before = 3, after = 9) => ({
  startLine: Math.max(1, a.lines.start - before),
  endLine: a.lines.end + after,
})

const PATHS = {
  service: at(0).path,
  fetchers: at(1).path,
  archiver: at(2).path,
  policy: at(3).path,
  constants: at(4).path,
  firewatch: 'firewatch/src/main/java/io/netspring/firewatch/Experiment03Service.java',
  build: 'polymon/BUILD.bazel',
} as const

const COMPLETE = {
  callers: 'COMPLETE',
  entryPoints: 'COMPLETE',
  callees: 'COMPLETE',
  graphDiff: 'COMPLETE',
  tests: 'COMPLETE',
}

const site = (caller: string, callee: string, path: string, line: number) => ({
  symbol: callee,
  caller,
  callee,
  path,
  line,
  depth: 1,
  kind: 'CALL',
  confidence: 'RESOLVED' as const,
})

const unit1: ReviewUnit = {
  id: 'U1',
  position: 1,
  risk: 9.4,
  title: 'ExperimentService.save',
  symbols: [FLOW.save, FLOW.guard],
  paths: [PATHS.service],
  signals: [
    {
      kind: 'TENANT_SCOPE',
      symbol: FLOW.save,
      path: PATHS.service,
      line: at(0).lines.start,
      message: 'DAO access without an org id argument: dao.save(experiment)',
      weight: 3,
    },
    {
      kind: 'HIGH_FAN_IN',
      symbol: FLOW.save,
      path: PATHS.service,
      line: at(0).lines.start + 2,
      message: 'A symbol with 14 callers changed',
      weight: 1.5,
    },
  ],
  bundle: {
    id: 'U1',
    title: 'ExperimentService.save',
    kind: 'MEMBER',
    layer: 'SERVICE',
    risk: {
      total: 9.4,
      layer: 1,
      callers: 1.9,
      entryPoints: 2,
      signals: 4.5,
      noTest: 0,
      testOrDocsOnly: 0,
    },
    symbols: [
      {
        id: FLOW.save,
        kind: 'METHOD',
        changeKinds: ['body', 'signature'],
        path: PATHS.service,
        ...range(at(0)),
        side: 'HEAD',
      },
      {
        id: FLOW.guard,
        kind: 'METHOD',
        changeKinds: ['added'],
        path: PATHS.service,
        startLine: range(at(0)).endLine + 2,
        endLine: range(at(0)).endLine + 8,
        side: 'HEAD',
      },
    ],
    changeKinds: { [FLOW.save]: ['body', 'signature'], [FLOW.guard]: ['added'] },
    hunks: [],
    callers: [
      site(FLOW.saveMutation, FLOW.save, PATHS.fetchers, 41),
      site(FLOW.importer, FLOW.save, PATHS.service, 88),
    ],
    callees: [site(FLOW.save, FLOW.guard, PATHS.service, at(0).lines.start + 1)],
    entryPoints: [
      {
        symbol: FLOW.save,
        entryPoint: FLOW_ENTRIES.save,
        path: [FLOW.saveMutation, FLOW.sync, FLOW.save],
      },
      {
        symbol: FLOW.save,
        entryPoint: FLOW_ENTRIES.importAll,
        path: [FLOW.importAll, FLOW.importer, FLOW.save],
      },
    ],
    crossCutting: [
      {
        symbol: FLOW.save,
        crossCutting: FLOW.sync,
        kind: 'GRAPHQL_FETCHER_WRAPPER',
        wraps: 571,
        self: false,
        summary:
          'Reached through CommonFetchers.sync, which wraps every GraphQL field (571 fetchers)',
        sample: ['saveExperiment', 'duplicateExperiment'],
      },
    ],
    graphDiff: {
      added: [{ from: FLOW.save, to: FLOW.guard, kind: 'CALL' }],
      removed: [],
      coverage: 'COMPLETE',
    },
    tests: ['ExperimentServiceTest#savesPerOrg'],
    signals: [],
    files: [{ path: PATHS.service, status: 'MODIFIED', layer: 'SERVICE' }],
    coverage: COMPLETE,
    traced: true,
    notes: [],
    cut: [],
  },
}

const unit2: ReviewUnit = {
  id: 'U2',
  position: 2,
  risk: 7.1,
  title: 'ExperimentFetchers.saveExperiment',
  symbols: [FLOW.saveMutation],
  paths: [PATHS.fetchers],
  signals: [
    {
      kind: 'CATCH_ALL',
      symbol: FLOW.saveMutation,
      path: PATHS.fetchers,
      line: at(1).lines.start,
      message: HOSTILE_SIGNAL,
      weight: 2,
    },
    {
      kind: 'ENTRY_POINT_RETYPED',
      symbol: FLOW.saveMutation,
      message: 'GraphQL field saveExperiment retyped: check its clients',
      weight: 2,
    },
  ],
  bundle: {
    id: 'U2',
    title: 'ExperimentFetchers.saveExperiment',
    kind: 'MEMBER',
    layer: 'HANDLER',
    risk: {
      total: 7.1,
      layer: 1.5,
      callers: 0.6,
      entryPoints: 1,
      signals: 4,
      noTest: 0,
      testOrDocsOnly: 0,
    },
    symbols: [
      {
        id: FLOW.saveMutation,
        kind: 'METHOD',
        changeKinds: ['body'],
        path: PATHS.fetchers,
        ...range(at(1)),
        side: 'HEAD',
      },
    ],
    changeKinds: { [FLOW.saveMutation]: ['body'] },
    hunks: [],
    callers: Array.from({ length: 50 }, (_, i) =>
      site(`${FLOW.wiring}${i}`, FLOW.saveMutation, PATHS.fetchers, 10 + i),
    ),
    callees: [site(FLOW.saveMutation, FLOW.save, PATHS.fetchers, 41)],
    entryPoints: [{ symbol: FLOW.saveMutation, entryPoint: FLOW_ENTRIES.save, path: [] }],
    crossCutting: [],
    graphDiff: { added: [], removed: [], coverage: 'COMPLETE' },
    tests: [],
    signals: [],
    files: [{ path: PATHS.fetchers, status: 'MODIFIED', layer: 'HANDLER' }],
    // The callers search stopped at its limit, and the index records no tests: neither list means "none"
    coverage: { ...COMPLETE, callers: 'TRUNCATED', tests: 'NOT_RECORDED' },
    traced: true,
    notes: [],
    cut: ['callers: 50 of 212 listed'],
  },
}

const unit3: ReviewUnit = {
  id: 'U3',
  position: 3,
  risk: 5.2,
  title: 'ExperimentArchiver.archive and 1 more',
  symbols: [FLOW.archiver, FLOW.purge],
  paths: [PATHS.archiver, PATHS.policy],
  signals: [
    {
      kind: 'NO_TEST',
      symbol: FLOW.archiver,
      path: PATHS.archiver,
      message: 'No test reaches ExperimentArchiver.archive',
      weight: 1.5,
    },
  ],
  bundle: {
    id: 'U3',
    title: 'ExperimentArchiver.archive and 1 more',
    kind: 'MEMBER',
    layer: 'SERVICE',
    risk: {
      total: 5.2,
      layer: 1,
      callers: 0.7,
      entryPoints: 1,
      signals: 1.5,
      noTest: 1,
      testOrDocsOnly: 0,
    },
    symbols: [
      {
        id: FLOW.archiver,
        kind: 'METHOD',
        changeKinds: ['removed'],
        path: PATHS.archiver,
        ...range(at(2)),
        side: 'BASE',
      },
      {
        id: FLOW.purge,
        kind: 'METHOD',
        changeKinds: ['body'],
        path: PATHS.policy,
        ...range(at(3)),
        side: 'HEAD',
      },
    ],
    changeKinds: { [FLOW.archiver]: ['removed'], [FLOW.purge]: ['body'] },
    hunks: [],
    callers: [site(FLOW.cleanup, FLOW.archiver, PATHS.archiver, 12)],
    callees: [],
    entryPoints: [
      {
        symbol: FLOW.archiver,
        entryPoint: FLOW_ENTRIES.cleanup,
        path: [FLOW.cleanup, FLOW.archiver],
      },
    ],
    crossCutting: [],
    graphDiff: {
      added: [],
      removed: [{ from: FLOW.cleanup, to: FLOW.archiver, kind: 'CALL' }],
      coverage: 'COMPLETE',
    },
    tests: [],
    signals: [],
    files: [
      { path: PATHS.archiver, status: 'MODIFIED', layer: 'SERVICE' },
      { path: PATHS.policy, status: 'MODIFIED', layer: 'SERVICE' },
    ],
    coverage: { ...COMPLETE, entryPoints: 'INDEX_NOT_READY' },
    traced: true,
    notes: [],
    cut: [],
  },
}

/** A unit of Java files whose symbols are unknown: an index side was not ready when the plan was made. */
const unit4: ReviewUnit = {
  id: 'U4',
  position: 4,
  risk: 2,
  title: 'Experiment03Service.java',
  symbols: [],
  paths: [PATHS.firewatch],
  signals: [],
  bundle: {
    id: 'U4',
    title: 'Experiment03Service.java',
    kind: 'FILES',
    layer: 'SERVICE',
    risk: {
      total: 2,
      layer: 2,
      callers: 0,
      entryPoints: 0,
      signals: 0,
      noTest: 0,
      testOrDocsOnly: 0,
    },
    symbols: [],
    changeKinds: {},
    hunks: [],
    callers: [],
    callees: [],
    entryPoints: [],
    crossCutting: [],
    graphDiff: { added: [], removed: [] },
    tests: [],
    signals: [],
    files: [{ path: PATHS.firewatch, status: 'MODIFIED', layer: 'SERVICE' }],
    coverage: {},
    traced: false,
    notes: [`symbols unknown for ${PATHS.firewatch}: an index side is not ready or skipped it`],
    cut: [],
  },
}

const unit5: ReviewUnit = {
  id: 'U5',
  position: 5,
  risk: 0.4,
  title: 'Experiment39Service.java',
  symbols: [],
  paths: [PATHS.constants],
  signals: [],
  bundle: {
    id: 'U5',
    title: 'Experiment39Service.java',
    kind: 'FILES',
    layer: 'COMMON',
    risk: {
      total: 0.4,
      layer: 1.4,
      callers: 0,
      entryPoints: 0,
      signals: 0,
      noTest: 0,
      testOrDocsOnly: 1,
    },
    symbols: [],
    changeKinds: {},
    hunks: [],
    callers: [],
    callees: [],
    entryPoints: [],
    crossCutting: [],
    graphDiff: { added: [], removed: [] },
    tests: [],
    signals: [],
    files: [{ path: PATHS.constants, status: 'MODIFIED', layer: 'COMMON' }],
    coverage: {},
    traced: false,
    notes: [],
    cut: [],
  },
}

export const PLAN_UNITS: ReviewUnit[] = [unit1, unit2, unit3, unit4, unit5]

export const PLAN_STORIES: Story[] = [
  {
    id: 'S1',
    position: 1,
    kind: 'ENTRY_POINT',
    title: 'GraphQL mutation saveExperiment',
    entryPoint: FLOW_ENTRIES.save,
    source: 'INDEX',
    steps: [FLOW.saveMutation, FLOW.save, FLOW.guard],
    units: ['U2', 'U1'],
    risk: 9.4,
    traced: true,
    tree: [
      {
        index: 0,
        kind: 'ENTRY_POINT',
        symbol: FLOW.saveMutation,
        label: 'saveExperiment',
        changed: true,
        changeKinds: ['body'],
        unit: 'U2',
      },
      {
        index: 1,
        parent: 0,
        kind: 'CROSS_CUTTING',
        symbol: FLOW.sync,
        label: 'CommonFetchers.sync',
        changed: false,
        edge: 'RESOLVED',
        wraps: 571,
      },
      {
        index: 2,
        parent: 1,
        kind: 'FOLDED',
        label: '2 calls',
        changed: false,
        edge: 'RESOLVED',
        folded: [FLOW.scope, FLOW.store],
      },
      {
        index: 3,
        parent: 2,
        kind: 'CALL',
        symbol: FLOW.save,
        label: 'ExperimentService.save',
        changed: true,
        changeKinds: ['body', 'signature'],
        unit: 'U1',
        edge: 'BY_NAME',
      },
      {
        index: 4,
        parent: 3,
        kind: 'CALL',
        symbol: FLOW.guard,
        label: 'OrgGuard.require',
        changed: true,
        changeKinds: ['added'],
        unit: 'U1',
        edge: 'RESOLVED',
      },
    ],
    notes: [],
  },
  {
    id: 'S2',
    position: 2,
    kind: 'ENTRY_POINT',
    title: 'Scheduled task in ExperimentCleanupJob#start',
    entryPoint: FLOW_ENTRIES.cleanup,
    source: 'INDEX',
    steps: [FLOW.archiver],
    units: ['U3'],
    risk: 5.2,
    traced: true,
    tree: [
      {
        index: 0,
        kind: 'ENTRY_POINT',
        symbol: FLOW.cleanup,
        label: 'ExperimentCleanupJob.run',
        changed: false,
      },
      {
        index: 1,
        parent: 0,
        kind: 'CALL',
        symbol: FLOW.archiver,
        label: '<b>ExperimentArchiver</b>.archive',
        changed: true,
        changeKinds: ['removed'],
        unit: 'U3',
        edge: 'RESOLVED',
      },
    ],
    notes: ['the search for entry points stopped at a limit (truncated): other flows may reach it'],
  },
  {
    id: 'S3',
    position: 3,
    kind: 'NOT_ON_PATH',
    title: 'Not on any path: SERVICE',
    layer: 'SERVICE',
    source: 'INDEX',
    steps: [],
    units: ['U4', 'U5'],
    risk: 2,
    traced: false,
    files: [PATHS.firewatch, PATHS.constants],
    tree: [
      {
        index: 0,
        kind: 'FILES',
        label: '2 files',
        changed: true,
        changeKinds: ['MODIFIED'],
      },
    ],
    notes: [],
  },
]

export const PLAN_MOCK: Plan = {
  pr: PLAN_MOCK_PR,
  head: DIFF_MOCK_HEAD,
  units: PLAN_UNITS,
  signals: [
    {
      kind: 'NEW_DEPENDENCY',
      path: PATHS.build,
      line: 12,
      message: 'New dependency: com.example:retry 2.1',
      weight: 1,
    },
    { kind: 'TODO_WITHOUT_TICKET', message: 'A TODO without a ticket', weight: 0.5 },
  ],
  pendingDecisions: ['Keep W2 as a warning: the guard is re-added in a follow-up PR'],
  stories: PLAN_STORIES,
  verdicts: [],
}

/** The unit bundle a test can change one answer of. */
export function bundleOf(id: string): UnitBundle {
  return PLAN_UNITS.find((u) => u.id === id)!.bundle!
}

/** The problem the app answers for a PR with no stored plan. */
export function noPlan(pr: number) {
  return HttpResponse.json(
    {
      type: 'about:blank',
      title: 'Not Found',
      status: 404,
      detail: `Analysis has not run for #${pr}`,
    },
    { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
  )
}

/** The Flow mock's commits for the workspace's: its head and merge-base. */
const FLOW_COMMITS: Record<string, string> = {
  [DIFF_MOCK_HEAD]: FLOW_MOCK_HEAD,
  [DIFF_MOCK_BASE]: FLOW_MOCK_BASE,
}
const PLAN_SYMBOLS = new Set<string>(Object.values(FLOW))

/**
 * The graph at the workspace head, for the plan's symbols: the Flow mock's answer at its own commits, with the
 * commits named back. Anything else falls through to the code mocks.
 */
async function graphAtWorkspaceHead(request: Request) {
  const url = new URL(request.url)
  const symbol = url.searchParams.get('symbol')
  if (!symbol || !PLAN_SYMBOLS.has(symbol)) return undefined
  let rewritten = url.href.replace(DIFF_MOCK_HEAD, FLOW_MOCK_HEAD)
  const base = url.searchParams.get('base')
  if (base && FLOW_COMMITS[base]) rewritten = rewritten.replace(base, FLOW_COMMITS[base])
  const response = await getResponse(flowHandlers, new Request(rewritten))
  if (!response) return undefined
  const text = (await response.text())
    .replaceAll(FLOW_MOCK_HEAD, DIFF_MOCK_HEAD)
    .replaceAll(FLOW_MOCK_BASE, DIFF_MOCK_BASE)
  return new HttpResponse(text, {
    status: response.status,
    headers: { 'Content-Type': response.headers.get('Content-Type') ?? 'application/json' },
  })
}

export const planHandlers = [
  http.get('/api/prs/:n/units', ({ params }) => {
    const pr = Number(params.n)
    return pr === PLAN_MOCK_PR ? HttpResponse.json(PLAN_MOCK) : noPlan(pr)
  }),
  ...(['entry-paths', 'callers', 'callees', 'graph-diff'] as const).map((view) =>
    http.get(`/api/code/${DIFF_MOCK_HEAD}/${view}`, ({ request }) => graphAtWorkspaceHead(request)),
  ),
]
