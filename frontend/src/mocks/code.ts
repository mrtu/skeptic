import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'
import { DIFF_MOCK_FILE_COUNT, DIFF_MOCK_HEAD } from './diff'

type Schemas = components['schemas']
type CodeSymbol = Schemas['Symbol']
type CallSite = Schemas['CallSite']
type IndexState = Schemas['IndexState']
type Reference = Schemas['Reference']
type ReferenceKind = Schemas['ReferenceKind']
type Confidence = Schemas['Confidence']
type EntryPoint = Schemas['EntryPoint']

/**
 * A five-file Java repository for code navigation (UI-4), shaped by contracts/openapi.yaml. The handlers answer
 * only for the commits below and fall through to the other mocks otherwise. Some Javadoc is hostile on purpose:
 * it must reach the page only as text.
 */
export const CODE_MOCK_SHA = 'c0de000000000000000000000000000000000001'
/** The same files at a commit whose index is `NOT_INDEXED`. */
export const CODE_MOCK_UNINDEXED_SHA = 'c0de000000000000000000000000000000000002'
/**
 * The same files at a commit whose index records every entry point kind, GraphQL and tests among them, as it will
 * after IDX-2. `CODE_MOCK_SHA` is indexed as the app indexes until then: main methods only (wave M3b review, N21-3).
 */
export const CODE_MOCK_FULL_SHA = 'c0de000000000000000000000000000000000003'

/** Whether the index at a commit records every entry point kind, not main methods only. */
const recordsEveryKind = (sha: string) => sha === CODE_MOCK_FULL_SHA

const P = 'io.netspring.polymon.experiments'
const G = 'io.netspring.polymon.handlers.graphql'

export const SERVICE_PATH =
  'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentService.java'
export const DAO_PATH = 'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentDao.java'
export const JDBI_PATH =
  'polymon/src/main/java/io/netspring/polymon/experiments/JdbiExperimentDao.java'
export const RESOLVER_PATH =
  'polymon/src/main/java/io/netspring/polymon/handlers/graphql/ExperimentResolver.java'
export const TEST_PATH =
  'polymon/src/test/java/io/netspring/polymon/experiments/ExperimentServiceTest.java'

export const HOSTILE_JAVADOC_MARK = 'window.__codeXss'

const FILES: Record<string, string[]> = {
  [SERVICE_PATH]: [
    `package ${P};`,
    '',
    '/** Loads and saves experiments for one organisation. */',
    'public class ExperimentService {',
    '  private final ExperimentDao dao;',
    '',
    '  public ExperimentService(ExperimentDao dao) {',
    '    this.dao = dao;',
    '  }',
    '',
    '  /**',
    '   * Finds an experiment by id, scoped to the organisation.',
    '   * <b>Never</b> unscoped. <img src=x onerror="window.__codeXss=true">',
    '   */',
    '  public Experiment findById(long orgId, long id) {',
    '    return dao.load(orgId, id);',
    '  }',
    '',
    '  public void save(Experiment experiment) {',
    '    dao.save(experiment);',
    '  }',
    '',
    '  /** Kept for the old admin page. [click](javascript:window.__codeXss=true) */',
    '  public void purgeArchived() {',
    '  }',
    '}',
  ],
  [DAO_PATH]: [
    `package ${P};`,
    '',
    '/** Storage for experiments. */',
    'public interface ExperimentDao {',
    '  Experiment load(long orgId, long id);',
    '',
    '  void save(Experiment experiment);',
    '}',
  ],
  [JDBI_PATH]: [
    `package ${P};`,
    '',
    'public class JdbiExperimentDao implements ExperimentDao {',
    '  @Override',
    '  public Experiment load(long orgId, long id) {',
    '    return null;',
    '  }',
    '',
    '  @Override',
    '  public void save(Experiment experiment) {',
    '  }',
    '}',
  ],
  [RESOLVER_PATH]: [
    `package ${G};`,
    '',
    `import ${P}.Experiment;`,
    `import ${P}.ExperimentService;`,
    '',
    'public class ExperimentResolver {',
    '  private final ExperimentService service;',
    '',
    '  public ExperimentResolver(ExperimentService service) {',
    '    this.service = service;',
    '  }',
    '',
    '  public Experiment experiment(long orgId, long id) {',
    '    return service.findById(orgId, id);',
    '  }',
    '',
    '  public void updateExperiment(Experiment experiment) {',
    '    service.save(experiment);',
    '  }',
    '}',
  ],
  [TEST_PATH]: [
    `package ${P};`,
    '',
    'class ExperimentServiceTest {',
    '  private final ExperimentService service = new ExperimentService(new JdbiExperimentDao());',
    '',
    '  @Test',
    '  void findsById() {',
    '    service.findById(1L, 2L);',
    '  }',
    '}',
  ],
}

export const SYMBOLS = {
  service: `${P}.ExperimentService`,
  serviceCtor: `${P}.ExperimentService#ExperimentService(${P}.ExperimentDao)`,
  findById: `${P}.ExperimentService#findById(long,long)`,
  save: `${P}.ExperimentService#save(${P}.Experiment)`,
  purgeArchived: `${P}.ExperimentService#purgeArchived()`,
  dao: `${P}.ExperimentDao`,
  daoLoad: `${P}.ExperimentDao#load(long,long)`,
  daoSave: `${P}.ExperimentDao#save(${P}.Experiment)`,
  jdbi: `${P}.JdbiExperimentDao`,
  jdbiLoad: `${P}.JdbiExperimentDao#load(long,long)`,
  jdbiSave: `${P}.JdbiExperimentDao#save(${P}.Experiment)`,
  resolver: `${G}.ExperimentResolver`,
  resolverQuery: `${G}.ExperimentResolver#experiment(long,long)`,
  resolverMutation: `${G}.ExperimentResolver#updateExperiment(${P}.Experiment)`,
  test: `${P}.ExperimentServiceTest`,
  testCase: `${P}.ExperimentServiceTest#findsById()`,
} as const

/** The 1-based column of `name` on a line, after `from` characters. */
function columnOf(path: string, line: number, name: string, from = 0): number {
  const at = FILES[path][line - 1].indexOf(name, from)
  if (at < 0) throw new Error(`No ${name} on ${path}:${line}`)
  return at + 1
}

interface Declaration {
  id: string
  kind: CodeSymbol['kind']
  name: string
  path: string
  start: number
  end: number
  signature: string
  javadoc?: string
  enclosing?: string
  entryPoint?: Omit<EntryPoint, 'symbol'>
}

const DECLARATIONS: Declaration[] = [
  {
    id: SYMBOLS.service,
    kind: 'CLASS',
    name: 'ExperimentService',
    path: SERVICE_PATH,
    start: 4,
    end: 26,
    signature: 'public class ExperimentService',
    javadoc: 'Loads and saves experiments for one organisation.',
  },
  {
    id: SYMBOLS.serviceCtor,
    kind: 'CONSTRUCTOR',
    name: 'ExperimentService',
    path: SERVICE_PATH,
    start: 7,
    end: 9,
    signature: 'public ExperimentService(ExperimentDao dao)',
    enclosing: SYMBOLS.service,
  },
  {
    id: SYMBOLS.findById,
    kind: 'METHOD',
    name: 'findById',
    path: SERVICE_PATH,
    start: 15,
    end: 17,
    signature: 'public Experiment findById(long orgId, long id)',
    javadoc:
      'Finds an experiment by id, scoped to the organisation.\n<b>Never</b> unscoped. <img src=x onerror="window.__codeXss=true">',
    enclosing: SYMBOLS.service,
  },
  {
    id: SYMBOLS.save,
    kind: 'METHOD',
    name: 'save',
    path: SERVICE_PATH,
    start: 19,
    end: 21,
    signature: 'public void save(Experiment experiment)',
    enclosing: SYMBOLS.service,
  },
  {
    id: SYMBOLS.purgeArchived,
    kind: 'METHOD',
    name: 'purgeArchived',
    path: SERVICE_PATH,
    start: 24,
    end: 25,
    signature: 'public void purgeArchived()',
    javadoc: 'Kept for the old admin page. [click](javascript:window.__codeXss=true)',
    enclosing: SYMBOLS.service,
  },
  {
    id: SYMBOLS.dao,
    kind: 'INTERFACE',
    name: 'ExperimentDao',
    path: DAO_PATH,
    start: 4,
    end: 8,
    signature: 'public interface ExperimentDao',
    javadoc: 'Storage for experiments.',
  },
  {
    id: SYMBOLS.daoLoad,
    kind: 'METHOD',
    name: 'load',
    path: DAO_PATH,
    start: 5,
    end: 5,
    signature: 'Experiment load(long orgId, long id)',
    enclosing: SYMBOLS.dao,
  },
  {
    id: SYMBOLS.daoSave,
    kind: 'METHOD',
    name: 'save',
    path: DAO_PATH,
    start: 7,
    end: 7,
    signature: 'void save(Experiment experiment)',
    enclosing: SYMBOLS.dao,
  },
  {
    id: SYMBOLS.jdbi,
    kind: 'CLASS',
    name: 'JdbiExperimentDao',
    path: JDBI_PATH,
    start: 3,
    end: 12,
    signature: 'public class JdbiExperimentDao implements ExperimentDao',
  },
  {
    id: SYMBOLS.jdbiLoad,
    kind: 'METHOD',
    name: 'load',
    path: JDBI_PATH,
    start: 5,
    end: 7,
    signature: 'public Experiment load(long orgId, long id)',
    enclosing: SYMBOLS.jdbi,
  },
  {
    id: SYMBOLS.jdbiSave,
    kind: 'METHOD',
    name: 'save',
    path: JDBI_PATH,
    start: 10,
    end: 11,
    signature: 'public void save(Experiment experiment)',
    enclosing: SYMBOLS.jdbi,
  },
  {
    id: SYMBOLS.resolver,
    kind: 'CLASS',
    name: 'ExperimentResolver',
    path: RESOLVER_PATH,
    start: 6,
    end: 20,
    signature: 'public class ExperimentResolver',
  },
  {
    id: SYMBOLS.resolverQuery,
    kind: 'METHOD',
    name: 'experiment',
    path: RESOLVER_PATH,
    start: 13,
    end: 15,
    signature: 'public Experiment experiment(long orgId, long id)',
    enclosing: SYMBOLS.resolver,
    entryPoint: {
      kind: 'GRAPHQL_QUERY',
      displayName: 'GraphQL query experiment',
      crossCutting: false,
    },
  },
  {
    id: SYMBOLS.resolverMutation,
    kind: 'METHOD',
    name: 'updateExperiment',
    path: RESOLVER_PATH,
    start: 17,
    end: 19,
    signature: 'public void updateExperiment(Experiment experiment)',
    enclosing: SYMBOLS.resolver,
    entryPoint: {
      kind: 'GRAPHQL_MUTATION',
      displayName: 'GraphQL mutation updateExperiment',
      crossCutting: false,
    },
  },
  {
    id: SYMBOLS.test,
    kind: 'CLASS',
    name: 'ExperimentServiceTest',
    path: TEST_PATH,
    start: 3,
    end: 10,
    signature: 'class ExperimentServiceTest',
  },
  {
    id: SYMBOLS.testCase,
    kind: 'METHOD',
    name: 'findsById',
    path: TEST_PATH,
    start: 7,
    end: 9,
    signature: 'void findsById()',
    enclosing: SYMBOLS.test,
    entryPoint: {
      kind: 'TEST',
      displayName: 'Test ExperimentServiceTest#findsById',
      crossCutting: false,
    },
  },
]

function toSymbol(d: Declaration): CodeSymbol {
  const column = columnOf(d.path, d.start, d.name)
  return {
    id: d.id,
    kind: d.kind,
    name: d.name,
    signature: d.signature,
    ...(d.javadoc ? { javadoc: d.javadoc } : {}),
    path: d.path,
    lines: { start: d.start, end: d.end },
    namePosition: { line: d.start, column, endColumn: column + d.name.length },
    ...(d.enclosing ? { enclosing: d.enclosing } : {}),
    modifiers: d.signature.startsWith('public') ? ['public'] : [],
    annotations: [],
    ...(d.entryPoint ? { entryPoint: { symbol: d.id, ...d.entryPoint } } : {}),
  }
}

const SYMBOL_BY_ID = new Map(DECLARATIONS.map((d) => [d.id, toSymbol(d)]))

interface Use {
  from: string
  target: string
  kind: ReferenceKind
  path: string
  line: number
  name: string
  confidence: Confidence
  /** Which occurrence of `name` on the line, from 0. */
  nth?: number
}

const USES: Use[] = [
  {
    from: SYMBOLS.service,
    target: SYMBOLS.dao,
    kind: 'TYPE_USE',
    path: SERVICE_PATH,
    line: 5,
    name: 'ExperimentDao',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.serviceCtor,
    target: SYMBOLS.dao,
    kind: 'TYPE_USE',
    path: SERVICE_PATH,
    line: 7,
    name: 'ExperimentDao',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.findById,
    target: SYMBOLS.daoLoad,
    kind: 'CALL',
    path: SERVICE_PATH,
    line: 16,
    name: 'load',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.save,
    target: SYMBOLS.daoSave,
    kind: 'CALL',
    path: SERVICE_PATH,
    line: 20,
    name: 'save',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.jdbi,
    target: SYMBOLS.dao,
    kind: 'TYPE_USE',
    path: JDBI_PATH,
    line: 3,
    name: 'ExperimentDao',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.resolver,
    target: SYMBOLS.service,
    kind: 'TYPE_USE',
    path: RESOLVER_PATH,
    line: 7,
    name: 'ExperimentService',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.resolverQuery,
    target: SYMBOLS.findById,
    kind: 'CALL',
    path: RESOLVER_PATH,
    line: 14,
    name: 'findById',
    confidence: 'RESOLVED',
  },
  // A receiver that did not resolve: matched by name only, drawn dashed
  {
    from: SYMBOLS.resolverMutation,
    target: SYMBOLS.save,
    kind: 'CALL',
    path: RESOLVER_PATH,
    line: 18,
    name: 'save',
    confidence: 'NAME',
  },
  {
    from: SYMBOLS.test,
    target: SYMBOLS.service,
    kind: 'TYPE_USE',
    path: TEST_PATH,
    line: 4,
    name: 'ExperimentService',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.test,
    target: SYMBOLS.serviceCtor,
    kind: 'CONSTRUCTOR_CALL',
    path: TEST_PATH,
    line: 4,
    name: 'ExperimentService',
    confidence: 'RESOLVED',
    nth: 1,
  },
  {
    from: SYMBOLS.test,
    target: SYMBOLS.jdbi,
    kind: 'CONSTRUCTOR_CALL',
    path: TEST_PATH,
    line: 4,
    name: 'JdbiExperimentDao',
    confidence: 'RESOLVED',
  },
  {
    from: SYMBOLS.testCase,
    target: SYMBOLS.findById,
    kind: 'CALL',
    path: TEST_PATH,
    line: 8,
    name: 'findById',
    confidence: 'RESOLVED',
  },
]

function useColumn(use: Use): number {
  let from = 0
  let column = 0
  for (let i = 0; i <= (use.nth ?? 0); i++) {
    column = columnOf(use.path, use.line, use.name, from)
    from = column
  }
  return column
}

const REFERENCES: Reference[] = USES.map((use) => {
  const column = useColumn(use)
  return {
    from: use.from,
    target: use.target,
    kind: use.kind,
    path: use.path,
    line: use.line,
    column,
    endLine: use.line,
    endColumn: column + use.name.length,
    confidence: use.confidence,
  }
})

/** Overridden method → its overrides. */
const OVERRIDES: Record<string, string[]> = {
  [SYMBOLS.daoLoad]: [SYMBOLS.jdbiLoad],
  [SYMBOLS.daoSave]: [SYMBOLS.jdbiSave],
}

/** Callers of these stop at a limit in the mock, to show the truncated state. */
const TRUNCATED_CALLERS = new Set<string>([SYMBOLS.daoSave])

const CALL_KINDS = new Set<ReferenceKind>(['CALL', 'SUPER_CALL', 'CONSTRUCTOR_CALL', 'METHOD_REF'])

/** Direct call sites into a symbol, with a call to an overridden method counted for its overrides too. */
function directCallers(sha: string, symbol: string): Omit<CallSite, 'depth'>[] {
  const sites: Omit<CallSite, 'depth'>[] = []
  for (const ref of REFERENCES) {
    if (!CALL_KINDS.has(ref.kind)) continue
    if (ref.target === symbol) {
      sites.push(site(sha, ref, symbol))
    } else if (ref.kind !== 'SUPER_CALL' && OVERRIDES[ref.target]?.includes(symbol)) {
      sites.push({ ...site(sha, ref, symbol), confidence: 'DISPATCH', via: ref.target })
    }
  }
  return sites
}

/** The entry point the index recorded for a symbol at a commit: none but main methods before IDX-2. */
function recordedEntry(sha: string, id: string): EntryPoint | undefined {
  const entry = SYMBOL_BY_ID.get(id)?.entryPoint
  return entry && (recordsEveryKind(sha) || entry.kind === 'MAIN') ? entry : undefined
}

/**
 * The entry point a path search starts from: a recorded one, or a test method found by its annotation where the
 * index records no tests, as the app counts them (APP4-2).
 */
function searchedEntry(sha: string, id: string): EntryPoint | undefined {
  const recorded = recordedEntry(sha, id)
  if (recorded) return recorded
  const entry = SYMBOL_BY_ID.get(id)?.entryPoint
  return entry?.kind === 'TEST' ? { ...entry, detail: { from: 'annotation' } } : undefined
}

/** A symbol as the index at a commit answers it: with the entry point it recorded only. */
function symbolAtCommit(sha: string, symbol: CodeSymbol): CodeSymbol {
  if (!symbol.entryPoint || recordedEntry(sha, symbol.id)) return symbol
  const { entryPoint: _, ...rest } = symbol
  return rest
}

function site(sha: string, ref: Reference, callee: string): Omit<CallSite, 'depth'> {
  const entry = recordedEntry(sha, ref.from)
  return {
    caller: ref.from,
    callee,
    path: ref.path,
    line: ref.line,
    kind: ref.kind,
    confidence: ref.confidence,
    ...(entry ? { callerEntryPoint: entry } : {}),
  }
}

/** Breadth first, stopping at entry points, as the app does. */
function callersOf(sha: string, symbol: string, depth: number): CallSite[] {
  const out: CallSite[] = []
  const seen = new Set([symbol])
  let frontier = [symbol]
  for (let level = 1; level <= depth && frontier.length > 0; level++) {
    const next: string[] = []
    for (const target of frontier) {
      for (const s of directCallers(sha, target)) {
        out.push({ ...s, depth: level })
        if (!seen.has(s.caller) && !s.callerEntryPoint) {
          seen.add(s.caller)
          next.push(s.caller)
        }
      }
    }
    frontier = next
  }
  return out
}

function entryPathsOf(sha: string, symbol: string): Schemas['EntryPath'][] {
  // Reverse breadth first: one shortest path per entry point
  const paths: Schemas['EntryPath'][] = []
  const seen = new Set([symbol])
  let frontier: { symbol: string; steps: CallSite[] }[] = [{ symbol, steps: [] }]
  for (let level = 1; level <= 8 && frontier.length > 0; level++) {
    const next: typeof frontier = []
    for (const node of frontier) {
      for (const s of directCallers(sha, node.symbol)) {
        if (seen.has(s.caller)) continue
        seen.add(s.caller)
        const steps = [{ ...s, depth: level }, ...node.steps]
        const entry = searchedEntry(sha, s.caller)
        if (entry) paths.push({ entryPoint: entry, steps })
        else next.push({ symbol: s.caller, steps })
      }
    }
    frontier = next
  }
  return paths
}

/** The entry point kinds the full mock index recorded, sorted by name as the app sends them. */
const RECORDED_KINDS = [
  ...new Set(DECLARATIONS.flatMap((d) => (d.entryPoint ? [d.entryPoint.kind] : []))),
].sort()

export const EMPTY_REASONS = [
  'Not proof of dead code: the index sees only calls written in Java source at this commit.',
  'Reflection: code called by name at run time (Class.forName, Method.invoke, Jackson, JDBI) has no call edge.',
  'Spring or framework wiring: beans, @Bean methods, listeners, GraphQL and servlet wiring call it without a call in the source.',
  'Unresolved types: a call whose receiver type did not resolve is matched by name only, or lost. 99.8% of call sites resolved at this commit',
  'Callers outside the indexed Java sources: generated code, other languages and other repositories.',
]

/** What the entry point search leaves out at a commit whose index records main methods only, as the app says it. */
export const COVERAGE_NOTES = [
  'Entry points: the index at this commit records only main methods, so GraphQL resolvers, REST handlers, servlet filters, migrations and background jobs are not entry points yet, and no path to them is found.',
  "Tests: methods annotated @Test (or another JUnit test annotation) count as test entry points, as the agent's tests_for counts them. A test reached only through reflection or Spring wiring is not found.",
]

function indexOf(sha: string): IndexState {
  return sha === CODE_MOCK_SHA || sha === CODE_MOCK_FULL_SHA
    ? {
        commit: sha,
        state: 'READY',
        files: 5,
        resolutionRate: 0.998,
        unresolvedTypes: {},
        skippedUnits: 0,
      }
    : { commit: sha, state: 'NOT_INDEXED' }
}

const isMockSha = (sha: unknown) =>
  sha === CODE_MOCK_SHA || sha === CODE_MOCK_UNINDEXED_SHA || sha === CODE_MOCK_FULL_SHA
const notFound = () => HttpResponse.json({ title: 'Not found', status: 404 }, { status: 404 })
const badRequest = () => HttpResponse.json({ title: 'Bad request', status: 400 }, { status: 400 })

/**
 * The symbol declared or used at a 1-based position, as the index would find it. Name ranges end exclusive, and a
 * caret just after a name, where a double-click leaves it, is on that name when nothing starts there, as the app
 * answers since FIX-22 (wave M3b review, N20-4).
 */
export function symbolAt(path: string, line: number, column: number): CodeSymbol | undefined {
  return symbolCovering(path, line, column) ?? symbolEndingAt(path, line, column)
}

function symbolCovering(path: string, line: number, column: number): CodeSymbol | undefined {
  for (const symbol of SYMBOL_BY_ID.values()) {
    const name = symbol.namePosition!
    if (
      symbol.path === path &&
      name.line === line &&
      column >= name.column &&
      column < name.endColumn
    ) {
      return symbol
    }
  }
  const ref = REFERENCES.find(
    (r) =>
      r.path === path &&
      r.line === line &&
      column >= r.column &&
      column < (r.endColumn ?? r.column),
  )
  return ref && SYMBOL_BY_ID.get(ref.target)
}

function symbolEndingAt(path: string, line: number, column: number): CodeSymbol | undefined {
  for (const symbol of SYMBOL_BY_ID.values()) {
    const name = symbol.namePosition!
    if (symbol.path === path && name.line === line && column === name.endColumn) return symbol
  }
  const ref = REFERENCES.find(
    (r) => r.path === path && r.line === line && column === (r.endColumn ?? r.column),
  )
  return ref && SYMBOL_BY_ID.get(ref.target)
}

function position(request: Request) {
  const params = new URL(request.url).searchParams
  const path = params.get('path') ?? ''
  const line = Number(params.get('line'))
  const column = Number(params.get('col'))
  if (!FILES[path] || !(line >= 1) || !(column >= 1)) return undefined
  return { path, line, column }
}

function symbolQuery(request: Request): string | undefined {
  const symbol = new URL(request.url).searchParams.get('symbol')
  return symbol && /^\S{1,2048}$/.test(symbol) ? symbol : undefined
}

/** A symbol the ready index neither declares nor records a call to is a 404. */
const known = (symbol: string) =>
  SYMBOL_BY_ID.has(symbol) || REFERENCES.some((r) => r.target === symbol)

/**
 * The workspace mock PR's head (mocks/diff.ts) as an indexed commit, so F12 in the PR diff reaches the code
 * screen: every position resolves to the class at the top of its own file. The files themselves are the diff
 * mocks'. Navigation views answer empty.
 */
function workspaceIndex(): IndexState {
  return {
    commit: DIFF_MOCK_HEAD,
    state: 'READY',
    files: DIFF_MOCK_FILE_COUNT,
    resolutionRate: 1,
    unresolvedTypes: {},
    skippedUnits: 0,
  }
}

function workspaceSymbol(path: string): CodeSymbol {
  const name = path.slice(path.lastIndexOf('/') + 1).replace(/\.java$/, '')
  return {
    id: `io.netspring.polymon.experiments.${name}`,
    kind: 'CLASS',
    name,
    signature: `public class ${name}`,
    path,
    lines: { start: 1, end: 1 },
    namePosition: { line: 1, column: 1, endColumn: 1 + name.length },
    modifiers: ['public'],
    annotations: [],
  }
}

const workspaceHandlers = [
  http.get(`/api/code/${DIFF_MOCK_HEAD}/definition`, ({ request }) => {
    const path = new URL(request.url).searchParams.get('path') ?? ''
    if (!path.endsWith('.java')) return HttpResponse.json({ index: workspaceIndex() })
    return HttpResponse.json({ index: workspaceIndex(), symbol: workspaceSymbol(path) })
  }),
  http.get(`/api/code/${DIFF_MOCK_HEAD}/hover`, () =>
    HttpResponse.json({ index: workspaceIndex() }),
  ),
  http.get(`/api/code/${DIFF_MOCK_HEAD}/references`, () =>
    HttpResponse.json({ index: workspaceIndex(), references: [], truncated: false }),
  ),
  ...(['callers', 'callees'] as const).map((view) =>
    http.get(`/api/code/${DIFF_MOCK_HEAD}/${view}`, ({ request }) =>
      HttpResponse.json({
        index: workspaceIndex(),
        symbol: new URL(request.url).searchParams.get('symbol') ?? '',
        sites: [],
        truncated: false,
        declared: true,
      }),
    ),
  ),
  http.get(`/api/code/${DIFF_MOCK_HEAD}/overrides`, ({ request }) =>
    HttpResponse.json({
      index: workspaceIndex(),
      symbol: new URL(request.url).searchParams.get('symbol') ?? '',
      overrides: [],
      truncated: false,
    }),
  ),
  http.get(`/api/code/${DIFF_MOCK_HEAD}/entry-paths`, ({ request }) =>
    HttpResponse.json({
      index: workspaceIndex(),
      symbol: new URL(request.url).searchParams.get('symbol') ?? '',
      paths: [],
      truncated: false,
    }),
  ),
]

export const codeHandlers = [
  ...workspaceHandlers,
  http.get('/api/code/:sha/file', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const path = new URL(request.url).searchParams.get('path') ?? ''
    const lines = FILES[path]
    if (!lines) return notFound()
    return HttpResponse.json({
      commit: params.sha as string,
      path,
      binary: false,
      content: lines.join('\n') + '\n',
      // As the app sends it (UI4-1): the commit's index state, and the deprecated flag beside it
      index: indexOf(params.sha as string),
      indexed: indexOf(params.sha as string).state === 'READY',
    })
  }),

  http.get('/api/code/:sha/definition', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const at = position(request)
    if (!at) return badRequest()
    const index = indexOf(params.sha as string)
    const symbol = index.state === 'READY' ? symbolAt(at.path, at.line, at.column) : undefined
    const sha = params.sha as string
    return HttpResponse.json({ index, ...(symbol ? { symbol: symbolAtCommit(sha, symbol) } : {}) })
  }),

  http.get('/api/code/:sha/hover', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const at = position(request)
    if (!at) return badRequest()
    const index = indexOf(params.sha as string)
    const symbol = index.state === 'READY' ? symbolAt(at.path, at.line, at.column) : undefined
    const sha = params.sha as string
    return HttpResponse.json({
      index,
      ...(symbol
        ? {
            hover: {
              symbol: symbolAtCommit(sha, symbol),
              signature: symbol.signature,
              ...(symbol.javadoc ? { javadoc: symbol.javadoc } : {}),
            },
          }
        : {}),
    })
  }),

  http.get('/api/code/:sha/references', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const at = position(request)
    if (!at) return badRequest()
    const index = indexOf(params.sha as string)
    const symbol = index.state === 'READY' ? symbolAt(at.path, at.line, at.column) : undefined
    const references = symbol
      ? REFERENCES.filter((r) => r.target === symbol.id).sort(
          (a, b) => a.path.localeCompare(b.path) || a.line - b.line,
        )
      : []
    return HttpResponse.json({
      index,
      ...(symbol ? { symbol: symbol.id } : {}),
      references,
      truncated: false,
    })
  }),

  http.get('/api/code/:sha/callers', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    const index = indexOf(params.sha as string)
    if (index.state !== 'READY') {
      return HttpResponse.json({ index, symbol, sites: [], truncated: false })
    }
    if (!known(symbol)) return notFound()
    const depth = Number(new URL(request.url).searchParams.get('depth') ?? 3)
    const sites = callersOf(params.sha as string, symbol, depth)
    return HttpResponse.json({
      index,
      symbol,
      sites,
      truncated: TRUNCATED_CALLERS.has(symbol),
      declared: SYMBOL_BY_ID.has(symbol),
      ...(sites.length === 0 ? { emptyReasons: EMPTY_REASONS } : {}),
    })
  }),

  http.get('/api/code/:sha/callees', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    const index = indexOf(params.sha as string)
    if (index.state !== 'READY') {
      return HttpResponse.json({ index, symbol, sites: [], truncated: false })
    }
    if (!known(symbol)) return notFound()
    const sites: CallSite[] = REFERENCES.filter(
      (r) => r.from === symbol && CALL_KINDS.has(r.kind),
    ).map((r) => ({ ...site(params.sha as string, r, r.target), depth: 1 }))
    return HttpResponse.json({
      index,
      symbol,
      sites,
      truncated: false,
      declared: SYMBOL_BY_ID.has(symbol),
    })
  }),

  http.get('/api/code/:sha/overrides', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    const index = indexOf(params.sha as string)
    if (index.state !== 'READY') {
      return HttpResponse.json({ index, symbol, overrides: [], truncated: false })
    }
    if (!known(symbol)) return notFound()
    const up = Object.entries(OVERRIDES)
      .filter(([, below]) => below.includes(symbol))
      .map(([above]) => above)
    const ids = [...up, ...(OVERRIDES[symbol] ?? [])]
    const overrides = ids.map((id) => symbolAtCommit(params.sha as string, SYMBOL_BY_ID.get(id)!))
    return HttpResponse.json({ index, symbol, overrides, truncated: false })
  }),

  http.get('/api/code/:sha/entry-paths', ({ params, request }) => {
    if (!isMockSha(params.sha)) return undefined
    const symbol = symbolQuery(request)
    if (!symbol) return badRequest()
    const index = indexOf(params.sha as string)
    if (index.state !== 'READY') {
      return HttpResponse.json({ index, symbol, paths: [], truncated: false })
    }
    if (!known(symbol)) return notFound()
    const sha = params.sha as string
    const paths = entryPathsOf(sha, symbol)
    // As the app sends them when the index is ready (FIX-20): the coverage notes once, in `coverageNotes`, never
    // repeated at the end of the reasons (`CodeIntelController.entryPaths`, FIX-23)
    const every = recordsEveryKind(sha)
    const coverage = every ? [] : COVERAGE_NOTES
    return HttpResponse.json({
      index,
      symbol,
      paths,
      truncated: false,
      ...(paths.length === 0 ? { emptyReasons: EMPTY_REASONS } : {}),
      entryPointKinds: every ? RECORDED_KINDS : ['MAIN'],
      testsFrom: every ? 'ENTRY_POINTS' : 'TEST_ANNOTATIONS',
      ...(coverage.length > 0 ? { coverageNotes: coverage } : {}),
    })
  }),
]

export function codeMockFile(path: string): string[] {
  return FILES[path]
}

/** Every file of the mock repository, for the tree mocks (`mocks/tree.ts`). */
export const CODE_MOCK_PATHS: readonly string[] = Object.keys(FILES)
