import { describe, expect, it } from 'vitest'
import { READY, entryPoint, pathsAnswer, site, sitesAnswer } from './fixtures'
import {
  FALLBACK_REASONS,
  MAIN_ONLY_NOTE,
  TRUNCATED_NOTE,
  buildGraph,
  crossCuttingText,
  flowNotes,
  flowState,
  foldRuns,
  formErrors,
  moduleOf,
  storyGraph,
  toNewFlow,
  type GraphAnswer,
} from './model'
import type { EntryPaths, Finding, GraphDiff } from './types'

const answers: GraphAnswer[] = [
  {
    kind: 'entryPaths',
    symbol: 'T',
    answer: pathsAnswer('T', [
      ['A', 'M', 'T'],
      ['B', 'T'],
    ]),
  },
]

const diff = (added: [string, string][], removed: [string, string][] = []): GraphDiff => ({
  index: READY,
  baseIndex: { ...READY, commit: 'b'.repeat(40) },
  added: added.map(([from, to]) => ({ from, to, kind: 'CALL' })),
  removed: removed.map(([from, to]) => ({ from, to, kind: 'CALL' })),
  truncated: false,
  notReady: [],
})

const nodeOf = (graph: ReturnType<typeof buildGraph>, id: string) =>
  graph.nodes.find((n) => n.id === id)!
const edgeOf = (graph: ReturnType<typeof buildGraph>, source: string, target: string) =>
  graph.edges.find((e) => e.source === source && e.target === target)!

describe('buildGraph', () => {
  it('draws each path from its entry point, named by its display name', () => {
    const graph = buildGraph({ focus: 'T', answers })
    expect(graph.nodes.map((n) => n.id)).toEqual(['T', 'A', 'M', 'B'])
    expect(nodeOf(graph, 'A').label).toBe('GRAPHQL_QUERY A')
    expect(nodeOf(graph, 'A').entry?.kind).toBe('GRAPHQL_QUERY')
    expect(nodeOf(graph, 'T').focus).toBe(true)
    expect(graph.paths.map((p) => p.symbols)).toEqual([
      ['A', 'M', 'T'],
      ['B', 'T'],
    ])
    expect(nodeOf(graph, 'T').loaded.callers).toBe(true)
  })

  it('styles added and removed edges, by-name edges and the "via" of dispatch', () => {
    const graph = buildGraph({
      focus: 'T',
      answers: [
        {
          kind: 'entryPaths',
          symbol: 'T',
          answer: {
            ...pathsAnswer('T', []),
            paths: [
              {
                entryPoint: entryPoint('A'),
                steps: [
                  site('A', 'M', { confidence: 'NAME' }),
                  site('M', 'T', { confidence: 'DISPATCH', via: 'p.I#t()', depth: 2 }),
                ],
              },
            ],
          },
        },
      ],
      diff: diff([['M', 'T']], [['T', 'Gone']]),
    })
    expect(edgeOf(graph, 'A', 'M')).toMatchObject({ confidence: 'NAME', change: 'same' })
    expect(edgeOf(graph, 'M', 'T')).toMatchObject({
      confidence: 'DISPATCH',
      via: 'p.I#t()',
      change: 'added',
    })
    // A removed edge is drawn, to a node that exists only for it
    expect(edgeOf(graph, 'T', 'Gone').change).toBe('removed')
    // The graph diff's guess: a symbol whose calls changed was modified
    expect(nodeOf(graph, 'M').change).toBe('modified')
    expect(nodeOf(graph, 'T').change).toBe('modified')
    expect(nodeOf(graph, 'A').change).toBe('unchanged')
  })

  it('ignores graph diff edges away from the drawing, and a diff that is not ready', () => {
    const away = buildGraph({ focus: 'T', answers, diff: diff([['P', 'Q']]) })
    expect(away.nodes.map((n) => n.id)).not.toContain('P')
    const notReady = buildGraph({
      focus: 'T',
      answers,
      diff: { ...diff([['M', 'T']]), notReady: ['b'.repeat(40)] },
    })
    expect(edgeOf(notReady, 'M', 'T').change).toBe('same')
  })

  it('takes change kinds from the plan over the guess', () => {
    const graph = buildGraph({
      focus: 'T',
      answers,
      diff: diff([['M', 'T']]),
      changeKinds: { M: 'added', B: 'deleted' },
    })
    expect(nodeOf(graph, 'M').change).toBe('added')
    expect(nodeOf(graph, 'B').change).toBe('deleted')
    expect(nodeOf(graph, 'T').change).toBe('unchanged')
  })

  it('shows a wrapper as a cross-cutting node with the count it wraps, and traces nothing below it', () => {
    const wrapped = pathsAnswer('T', [['A', 'T']])
    wrapped.paths[0].entryPoint = entryPoint('A', 'GRAPHQL_MUTATION', {
      detail: { wrapper: 'W#sync(F)' },
    })
    const graph = buildGraph({
      focus: 'T',
      answers: [
        { kind: 'entryPaths', symbol: 'T', answer: wrapped },
        // Expand the wrapper's callers: GRF-2 answers with the count, and its callers are wiring, not paths
        {
          kind: 'callers',
          symbol: 'W#sync(F)',
          answer: sitesAnswer('W#sync(F)', [site('Wiring', 'W#sync(F)')], {
            crossCutting: { wraps: 571, kind: 'GRAPHQL_WRAPPER' },
          }),
        },
      ],
    })
    const wrapper = nodeOf(graph, 'W#sync(F)')
    expect(wrapper.crossCutting).toEqual({ wraps: 571, kind: 'GRAPHQL_WRAPPER' })
    expect(crossCuttingText(wrapper.crossCutting!)).toBe(
      'affects every GraphQL field it wraps (571)',
    )
    expect(edgeOf(graph, 'W#sync(F)', 'A').kind).toBe('wraps')
    expect(graph.nodes.map((n) => n.id)).not.toContain('Wiring')
  })

  it('marks a filter entry point cross-cutting, for every matching request', () => {
    const graph = buildGraph({
      focus: 'T',
      answers: [
        {
          kind: 'entryPaths',
          symbol: 'T',
          answer: {
            ...pathsAnswer('T', []),
            paths: [
              {
                entryPoint: entryPoint('F', 'SERVLET_FILTER', { crossCutting: true }),
                steps: [site('F', 'T')],
              },
            ],
          },
        },
      ],
    })
    expect(crossCuttingText(nodeOf(graph, 'F').crossCutting!)).toBe(
      'affects every matching request',
    )
    expect(nodeOf(graph, 'T').crossCutting).toBeUndefined()
  })

  it('merges an expansion after what is drawn, keeping the order', () => {
    const graph = buildGraph({
      focus: 'T',
      answers: [
        ...answers,
        { kind: 'callees', symbol: 'T', answer: sitesAnswer('T', [site('T', 'X')]) },
        { kind: 'callers', symbol: 'A', answer: sitesAnswer('A', [site('C', 'A')]) },
      ],
    })
    expect(graph.nodes.map((n) => n.id)).toEqual(['T', 'A', 'M', 'B', 'X', 'C'])
    expect(nodeOf(graph, 'T').loaded).toEqual({ callers: true, callees: true })
    expect(nodeOf(graph, 'A').loaded).toEqual({ callers: true, callees: false })
  })

  it('carries each symbol file: the call site file, a known line, or the range the host gave', () => {
    const graph = buildGraph({
      focus: 'T',
      answers,
      locations: { T: { path: 'mod/src/T.java', lines: { start: 3, end: 9 } } },
    })
    expect(nodeOf(graph, 'M').location).toEqual({ path: 'mod/src/M.java', line: 10 })
    expect(nodeOf(graph, 'T').location).toEqual({
      path: 'mod/src/T.java',
      lines: { start: 3, end: 9 },
    })
  })

  it('puts findings on the node their anchor falls in, the rest elsewhere', () => {
    const finding = (
      key: string,
      path: string,
      start: number,
      flow: Finding['flow'] = [],
      status: Finding['status'] = 'OPEN',
    ): Finding => ({
      key,
      pr: 1,
      severity: 'WARNING',
      title: `<b>${key}</b>`,
      origin: 'FILE',
      status,
      anchors: [
        {
          commit: 'a'.repeat(40),
          path,
          side: 'HEAD',
          lines: { start, end: start + 1 },
          role: 'PRIMARY',
          derived: false,
        },
      ],
      flow,
      pendingEdits: [],
    })
    const graph = buildGraph({
      focus: 'T',
      answers,
      locations: { T: { path: 'mod/src/T.java', lines: { start: 3, end: 9 } } },
      findings: [
        finding('inRange', 'mod/src/T.java', 5),
        finding('byStep', 'mod/src/M.java', 10, [
          { symbol: 'M', path: 'mod/src/M.java', line: 10, note: '', computed: true },
        ]),
        finding('nowhere', 'config/app.yaml', 1),
        finding('voided', 'mod/src/T.java', 5, [], 'VOIDED'),
      ],
    })
    expect(nodeOf(graph, 'T').findings.map((f) => f.key)).toEqual(['inRange'])
    expect(nodeOf(graph, 'M').findings.map((f) => f.key)).toEqual(['byStep'])
    expect(graph.elsewhere.map((f) => f.key)).toEqual(['nowhere'])
  })
})

describe('flowState', () => {
  const at = (state: EntryPaths['index']['state']): EntryPaths => ({
    index: { commit: 'c'.repeat(40), state },
    symbol: 'T',
    paths: [],
    truncated: false,
  })

  it('waits while loading', () => {
    expect(flowState(undefined, 'T')).toEqual({ kind: 'loading' })
  })

  it.each([
    ['NOT_INDEXED', 'is not indexed'],
    ['INDEXING', 'is being indexed'],
    ['FAILED', 'failed'],
    ['UNKNOWN', 'too busy'],
  ] as const)('says %s plainly', (state, text) => {
    const result = flowState(at(state), 'T')
    expect(result.kind).toBe('not-ready')
    expect(result.kind === 'not-ready' && result.text).toContain(text)
  })

  it('gives the reasons for no paths, its own or the fallback', () => {
    expect(flowState({ ...at('READY'), emptyReasons: ['Reflection'] }, 'T')).toEqual({
      kind: 'empty',
      title: 'No entry point reaches this symbol',
      reasons: ['Reflection'],
    })
    const fallback = flowState(at('READY'), 'T')
    expect(fallback.kind === 'empty' && fallback.reasons).toEqual(FALLBACK_REASONS)
  })

  const wrapperCut = (symbol: string): NonNullable<EntryPaths['crossCutting']> => ({
    symbol,
    kind: 'GRAPHQL_WRAPPER',
    wraps: 12,
    wrappedKinds: ['GRAPHQL_FIELD'],
    sample: [],
    note: 'Twelve fields.',
  })

  it('says a cross-cutting symbol is not traced', () => {
    const answer = {
      ...at('READY'),
      symbol: 'p.W#sync(F)',
      crossCutting: wrapperCut('p.W#sync(F)'),
    }
    const result = flowState(answer, 'p.W#sync(F)')
    expect(result).toEqual({
      kind: 'cross-cutting',
      text: 'W.sync(F) is cross-cutting: it affects every GraphQL field it wraps (12). Paths through it are not traced.',
    })
  })

  it('says a symbol runs inside the cross-cutting symbol the search stopped at', () => {
    const answer = { ...at('READY'), symbol: 'p.H#h()', crossCutting: wrapperCut('p.W#sync(F)') }
    expect(flowState(answer, 'p.H#h()')).toEqual({
      kind: 'cross-cutting',
      text: 'H.h() runs inside W.sync(F), which affects every GraphQL field it wraps (12). The search stopped there, so those entry points are counted, not traced.',
    })
    // With paths too, it is a note beside them
    const withPaths = {
      ...pathsAnswer('p.H#h()', [['A', 'p.H#h()']]),
      crossCutting: wrapperCut('p.W#sync(F)'),
    }
    expect(flowState(withPaths, 'p.H#h()').kind).toBe('paths')
    expect(flowNotes(withPaths)).toEqual([
      'H.h() runs inside W.sync(F), which affects every GraphQL field it wraps (12). The search stopped there, so those entry points are counted, not traced.',
    ])
    // The graph draws the wrapper above it, with its count
    const graph = buildGraph({
      focus: 'p.H#h()',
      answers: [{ kind: 'entryPaths', symbol: 'p.H#h()', answer: withPaths }],
    })
    expect(edgeOf(graph, 'p.W#sync(F)', 'p.H#h()').kind).toBe('wraps')
    expect(nodeOf(graph, 'p.W#sync(F)').crossCutting).toEqual({
      wraps: 12,
      kind: 'GRAPHQL_WRAPPER',
      note: 'Twelve fields.',
    })
    expect(nodeOf(graph, 'p.H#h()').crossCutting).toBeUndefined()
  })

  it('counts the paths', () => {
    expect(flowState(pathsAnswer('T', [['A', 'T']]), 'T')).toEqual({ kind: 'paths', count: 1 })
  })
})

describe('flowNotes', () => {
  it('says when the search was cut and when only main entry points are recorded', () => {
    const answer = pathsAnswer('T', [['A', 'T']], {
      truncated: true,
      entryPointKinds: ['MAIN'],
      coverageNotes: ['GraphQL is missing.'],
    })
    expect(flowNotes(answer)).toEqual([TRUNCATED_NOTE, MAIN_ONLY_NOTE, 'GraphQL is missing.'])
    expect(flowNotes(pathsAnswer('T', [['A', 'T']]))).toEqual([])
  })

  it('says nothing about an index that is not ready', () => {
    expect(
      flowNotes({ ...pathsAnswer('T', []), index: { commit: 'c', state: 'INDEXING' } }),
    ).toEqual([])
  })
})

describe('Explain: one story', () => {
  it('folds runs of more than two unchanged calls', () => {
    const changed = (s: string) => s === 'C'
    expect(foldRuns(['E', 'u1', 'u2', 'u3', 'C', 'u4', 'T'], changed)).toEqual([
      { symbol: 'E' },
      { run: ['u1', 'u2', 'u3'] },
      { symbol: 'C' },
      { symbol: 'u4' },
      { symbol: 'T' },
    ])
  })

  it('builds a story graph of one path with a folded run', () => {
    const graph = buildGraph({
      focus: 'T',
      answers: [
        {
          kind: 'entryPaths',
          symbol: 'T',
          answer: pathsAnswer('T', [['E', 'u1', 'u2', 'u3', 'T']]),
        },
      ],
    })
    const story = storyGraph(graph, graph.paths[0].id)!
    expect(story.nodes.map((n) => n.label)).toEqual(['GRAPHQL_QUERY E', '3 calls', 'T'])
    expect(story.edges.map((e) => [e.source, e.target])).toEqual([
      ['E', 'run:u1'],
      ['run:u1', 'T'],
    ])
  })
})

describe('Record this path', () => {
  const graph = buildGraph({ focus: 'T', answers })
  const path = graph.paths[0]

  it('prefills the module from the path', () => {
    expect(moduleOf('polymon/src/main/java/X.java')).toBe('polymon')
    expect(moduleOf('README.md')).toBe('')
  })

  it('builds the NewFlow, one step per symbol', () => {
    const flow = toNewFlow(
      path,
      { title: ' How? ', module: 'mod', notes: ['entry', '', ' end '] },
      'f'.repeat(40),
      (s) => (s === 'T' ? { path: 'mod/src/T.java', lines: { start: 3, end: 9 } } : undefined),
    )
    expect(flow).toEqual({
      module: 'mod',
      title: 'How?',
      commit: 'f'.repeat(40),
      steps: [
        { symbol: 'A', path: 'mod/src/A.java', line: 10, note: 'entry', computed: true },
        { symbol: 'M', path: 'mod/src/M.java', line: 10, note: '', computed: true },
        { symbol: 'T', path: 'mod/src/T.java', line: 3, note: 'end', computed: true },
      ],
    })
  })

  it('checks the form before sending', () => {
    expect(formErrors(path, { title: '', module: '', notes: ['x'.repeat(201)] })).toEqual([
      'The question needs a title.',
      'Choose a module.',
      "Step 1's note is over 200 characters.",
    ])
    expect(formErrors(path, { title: 'ok', module: 'm', notes: [] })).toEqual([])
  })
})
