import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  CODE_MOCK_FULL_SHA,
  CODE_MOCK_SHA,
  CODE_MOCK_UNINDEXED_SHA,
  DAO_PATH,
  EMPTY_REASONS,
  RESOLVER_PATH,
  SERVICE_PATH,
  SYMBOLS,
  TEST_PATH,
  codeHandlers,
  codeMockFile,
} from '../../mocks/code'
import { CodeError } from './api'
import { CODE_SCHEME, codeUriParts } from './location'
import {
  bindModel,
  bindingOf,
  createCallHierarchyProvider,
  createDefinitionProvider,
  createHoverProvider,
  explainDefinition,
  BUSY_TEXT,
  NO_SYMBOL_TEXT,
  hoverContents,
  symbolRange,
  type ProviderDeps,
} from './providers'

const server = setupServer(...codeHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

/** Stands in for Monaco's Uri: the parts the providers read, and a string form. */
class FakeUri {
  readonly scheme: string
  readonly authority: string
  readonly path: string
  constructor(scheme: string, authority: string, path: string) {
    this.scheme = scheme
    this.authority = authority
    this.path = path
  }
  toString() {
    return `${this.scheme}://${this.authority}${this.path}`
  }
}

const codeUri = (sha: string, path: string) => {
  const parts = codeUriParts(sha, path)
  return new FakeUri(parts.scheme, parts.authority, parts.path)
}

let loaded: string[]
let loads: boolean
const deps: ProviderDeps<FakeUri> = {
  toUri: codeUri,
  ensureModel: async (sha, path) => {
    loaded.push(`${sha}:${path}`)
    return loads
  },
}

beforeEach(() => {
  loaded = []
  loads = true
})

/** A model of a file at a commit, and the 1-based position of the `nth` `name` on a line. */
function at(path: string, line: number, name: string, sha = CODE_MOCK_SHA, nth = 0) {
  let index = -1
  for (let i = 0; i <= nth; i++) index = codeMockFile(path)[line - 1].indexOf(name, index + 1)
  if (index < 0) throw new Error(`${name} not on ${path}:${line}`)
  return { model: { uri: codeUri(sha, path) }, position: { lineNumber: line, column: index + 2 } }
}

describe('model bindings', () => {
  it('reads the commit and path from a code URI', () => {
    expect(bindingOf({ uri: codeUri(CODE_MOCK_SHA, SERVICE_PATH) })).toEqual({
      sha: CODE_MOCK_SHA,
      path: SERVICE_PATH,
    })
  })

  it('ignores other URIs and code URIs that are not a full commit or leave the repository', () => {
    expect(bindingOf({ uri: new FakeUri('inmemory', 'model', '/1') })).toBeUndefined()
    expect(bindingOf({ uri: new FakeUri(CODE_SCHEME, 'c0de', `/${SERVICE_PATH}`) })).toBeUndefined()
    expect(bindingOf({ uri: new FakeUri(CODE_SCHEME, CODE_MOCK_SHA, '/a/../b') })).toBeUndefined()
  })

  it('binds any model to a file at a commit until unbound', () => {
    const uri = new FakeUri('inmemory', 'model', '/7')
    const unbind = bindModel(uri, { sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    expect(bindingOf({ uri })).toEqual({ sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    unbind()
    expect(bindingOf({ uri })).toBeUndefined()
  })

  it('an old unbind does not drop a newer binding of the same model', () => {
    const uri = new FakeUri('inmemory', 'model', '/8')
    const first = bindModel(uri, { sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    const second = bindModel(uri, { sha: CODE_MOCK_SHA, path: DAO_PATH })
    first()
    expect(bindingOf({ uri })?.path).toBe(DAO_PATH)
    second()
  })
})

describe('definition provider', () => {
  const provider = createDefinitionProvider(deps)

  it('goes to a declaration in another file, loading that file first', async () => {
    const { model, position } = at(SERVICE_PATH, 16, 'load')
    const locations = await provider.provideDefinition(model, position)
    expect(locations).toHaveLength(1)
    expect(String(locations[0].uri)).toBe(String(codeUri(CODE_MOCK_SHA, DAO_PATH)))
    const column = codeMockFile(DAO_PATH)[4].indexOf('load') + 1
    expect(locations[0].range).toEqual({
      startLineNumber: 5,
      startColumn: column,
      endLineNumber: 5,
      endColumn: column + 4,
    })
    expect(loaded).toEqual([`${CODE_MOCK_SHA}:${DAO_PATH}`])
  })

  it("sends the caret's own column: just after a name is on that name, as the app answers it (FIX-22, N20-4)", async () => {
    const { model } = at(SERVICE_PATH, 16, 'load')
    // Where a double-click leaves the caret: the column after the last letter of `load`
    const after = codeMockFile(SERVICE_PATH)[15].indexOf('load') + 1 + 'load'.length
    const sent: string[] = []
    server.events.on('request:start', ({ request }) => {
      if (request.url.includes('/definition'))
        sent.push(new URL(request.url).searchParams.get('col')!)
    })
    const locations = await provider.provideDefinition(model, { lineNumber: 16, column: after })
    server.events.removeAllListeners('request:start')
    expect(sent.at(-1)).toBe(String(after))
    expect(String(locations[0].uri)).toBe(String(codeUri(CODE_MOCK_SHA, DAO_PATH)))
  })

  it('keeps the model itself for a declaration in the same file', async () => {
    const { model, position } = at(SERVICE_PATH, 15, 'findById')
    const [location] = await provider.provideDefinition(model, position)
    expect(location.uri).toBe(model.uri)
    expect(location.range.startLineNumber).toBe(15)
    expect(loaded).toEqual([])
  })

  it('works on a bound model, such as a side of the diff editor', async () => {
    const uri = new FakeUri('inmemory', 'model', '/42')
    const unbind = bindModel(uri, { sha: CODE_MOCK_SHA, path: RESOLVER_PATH })
    const column = codeMockFile(RESOLVER_PATH)[13].indexOf('findById') + 1
    const [location] = await provider.provideDefinition(
      { uri },
      { lineNumber: 14, column: column + 2 },
    )
    unbind()
    expect(String(location.uri)).toBe(String(codeUri(CODE_MOCK_SHA, SERVICE_PATH)))
    expect(location.range.startLineNumber).toBe(15)
  })

  it('answers nothing for a model that is not code at a commit, without asking the app', async () => {
    let asked = false
    server.use(
      http.get('/api/code/:sha/definition', () => {
        asked = true
        return HttpResponse.json({})
      }),
    )
    const locations = await provider.provideDefinition(
      { uri: new FakeUri('inmemory', 'model', '/1') },
      { lineNumber: 1, column: 1 },
    )
    expect(locations).toEqual([])
    expect(asked).toBe(false)
  })

  it('answers nothing where there is no symbol, when not indexed, or when the app fails', async () => {
    const blank = at(SERVICE_PATH, 3, 'Loads')
    expect(await provider.provideDefinition(blank.model, blank.position)).toEqual([])
    const unindexed = at(SERVICE_PATH, 16, 'load', CODE_MOCK_UNINDEXED_SHA)
    expect(await provider.provideDefinition(unindexed.model, unindexed.position)).toEqual([])
    server.use(http.get('/api/code/:sha/definition', () => new HttpResponse(null, { status: 500 })))
    const failing = at(SERVICE_PATH, 16, 'load')
    expect(await provider.provideDefinition(failing.model, failing.position)).toEqual([])
  })

  it('leaves out a declaration whose file could not be loaded', async () => {
    loads = false
    const { model, position } = at(SERVICE_PATH, 16, 'load')
    expect(await provider.provideDefinition(model, position)).toEqual([])
  })

  it('sends the 1-based line and column', async () => {
    let query: URLSearchParams | undefined
    server.use(
      http.get('/api/code/:sha/definition', ({ request }) => {
        query = new URL(request.url).searchParams
        return HttpResponse.json({ index: { commit: CODE_MOCK_SHA, state: 'READY' } })
      }),
    )
    await provider.provideDefinition(
      { uri: codeUri(CODE_MOCK_SHA, SERVICE_PATH) },
      { lineNumber: 12, column: 7 },
    )
    expect(query?.get('path')).toBe(SERVICE_PATH)
    expect(query?.get('line')).toBe('12')
    expect(query?.get('col')).toBe('7')
  })
})

describe('hover provider', () => {
  const provider = createHoverProvider()

  it('shows the signature as code and the Javadoc as escaped text', async () => {
    const { model, position } = at(RESOLVER_PATH, 14, 'findById')
    const hover = await provider.provideHover(model, position)
    const values = hover!.contents.map((c) => c.value)
    expect(values[0]).toBe('```java\npublic Experiment findById(long orgId, long id)\n```')
    // The Javadoc's HTML is escaped, character by character, so Markdown shows it as written
    expect(values[1]).toContain('\\<img src\\=x onerror\\=\\"window\\.\\_\\_codeXss\\=true\\"\\>')
    expect(values[1]).not.toMatch(/(^|[^\\])<img/)
    expect(values.at(-1)).toBe(`${SERVICE_PATH.replace(/[./]/g, (c) => `\\${c}`)}\\:15`)
    for (const content of hover!.contents) {
      expect(content.isTrusted).toBe(false)
      expect(content.supportHtml).toBe(false)
    }
  })

  it('escapes a Markdown link in the Javadoc, so it is not a link', async () => {
    const { model, position } = at(SERVICE_PATH, 24, 'purgeArchived')
    const hover = await provider.provideHover(model, position)
    expect(hover!.contents[1].value).toContain('\\[click\\]\\(javascript\\:window')
  })

  it('names the entry point a symbol is', async () => {
    const { model, position } = at(RESOLVER_PATH, 13, 'experiment', CODE_MOCK_FULL_SHA)
    const hover = await provider.provideHover(model, position)
    expect(hover!.contents.map((c) => c.value)).toContain('Entry point\\: GraphQL query experiment')
    // An index that records main methods only names no GraphQL entry point
    const mainOnly = at(RESOLVER_PATH, 13, 'experiment')
    const plain = await provider.provideHover(mainOnly.model, mainOnly.position)
    expect(plain!.contents.map((c) => c.value).join('\n')).not.toContain('Entry point')
  })

  it('says plainly when the commit is not indexed', async () => {
    const { model, position } = at(SERVICE_PATH, 16, 'load', CODE_MOCK_UNINDEXED_SHA)
    const hover = await provider.provideHover(model, position)
    expect(hover!.contents).toHaveLength(1)
    expect(hover!.contents[0].value).toContain('is not indexed')
  })

  it('adds the partial-index note to a hover on a partly resolved commit', async () => {
    server.use(
      http.get('/api/code/:sha/hover', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY', resolutionRate: 0.74 },
          hover: {
            symbol: {
              id: SYMBOLS.save,
              kind: 'METHOD',
              name: 'save',
              signature: 'void save()',
              path: SERVICE_PATH,
              lines: { start: 19, end: 21 },
            },
            signature: 'void save()',
          },
        }),
      ),
    )
    const hover = await provider.provideHover(
      { uri: codeUri(CODE_MOCK_SHA, SERVICE_PATH) },
      { lineNumber: 19, column: 16 },
    )
    expect(hover!.contents.at(-1)!.value).toContain('Partial index\\: 74\\.0\\%')
  })

  it('has no hover where there is no symbol', async () => {
    const { model, position } = at(SERVICE_PATH, 3, 'Loads')
    expect(await provider.provideHover(model, position)).toBeUndefined()
  })

  it('keeps a hostile signature inside its code block', async () => {
    server.use(
      http.get('/api/code/:sha/hover', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY' },
          hover: {
            symbol: {
              id: 'x.Y#z()',
              kind: 'METHOD',
              name: 'z',
              signature: '```\n<img src=x>',
              path: SERVICE_PATH,
              lines: { start: 1, end: 1 },
            },
            signature: 'void z() ```\n<img src=x onerror=alert(1)>',
          },
        }),
      ),
    )
    const hover = await provider.provideHover(
      { uri: codeUri(CODE_MOCK_SHA, SERVICE_PATH) },
      { lineNumber: 1, column: 1 },
    )
    expect(hover!.contents[0].value).toBe(
      '````java\nvoid z() ```\n<img src=x onerror=alert(1)>\n````',
    )
  })
})

/** The app's answer when every read connection to the index stays busy (FIX-20). */
const busy = () =>
  HttpResponse.json(
    { title: 'Service Unavailable', status: 503, code: 'INDEX_BUSY', detail: 'busy' },
    { status: 503, headers: { 'Retry-After': '1' } },
  )

describe('explainDefinition', () => {
  const position = (path: string, line: number, name: string, sha = CODE_MOCK_SHA) => ({
    sha,
    path,
    line,
    column: codeMockFile(path)[line - 1].indexOf(name) + 2,
  })

  it('finds the symbol at a name', async () => {
    const answer = await explainDefinition(position(SERVICE_PATH, 16, 'load'))
    expect(answer).toMatchObject({ symbol: { id: SYMBOLS.daoLoad } })
  })

  it('says why there is no definition instead of answering nothing', async () => {
    expect(
      await explainDefinition(position(SERVICE_PATH, 16, 'load', CODE_MOCK_UNINDEXED_SHA)),
    ).toEqual({
      message: expect.stringMatching(/^Commit c0de000000 is not indexed, so code navigation/),
    })
    // Inside a body but on no name: a keyword
    expect(await explainDefinition(position(SERVICE_PATH, 16, 'return'))).toEqual({
      message: NO_SYMBOL_TEXT,
    })
    server.use(http.get('/api/code/:sha/definition', busy))
    expect(await explainDefinition(position(SERVICE_PATH, 16, 'load'))).toEqual({
      message: BUSY_TEXT,
    })
    server.use(http.get('/api/code/:sha/definition', () => new HttpResponse(null, { status: 500 })))
    expect(await explainDefinition(position(SERVICE_PATH, 16, 'load'))).toEqual({
      message: 'Could not look up the definition: the request failed.',
    })
  })

  it('hands a slow answer to the jump it starts, counting from the answer (F23-3)', async () => {
    let clock = 1_000_000
    const now = vi.spyOn(Date, 'now').mockImplementation(() => clock)
    let asks = 0
    server.use(
      // Counted, then answered by the code mocks
      http.get('/api/code/:sha/definition', () => {
        asks++
        // The answer takes 2.2 s, more than the hand-off
        clock += 2_200
        return undefined
      }),
    )
    try {
      const { model, position: caret } = at(SERVICE_PATH, 16, 'load')
      const answer = await explainDefinition(position(SERVICE_PATH, 16, 'load'))
      expect(answer).toMatchObject({ symbol: { id: SYMBOLS.daoLoad } })
      const explained = asks
      // Monaco's jump follows at once: it takes the answer, it does not ask again
      clock += 50
      const locations = await createDefinitionProvider(deps).provideDefinition(model, caret)
      expect(locations).toHaveLength(1)
      expect(asks).toBe(explained)
    } finally {
      now.mockRestore()
    }
  })
})

describe('the busy index', () => {
  it('is a code error the panel and the widgets can tell apart', async () => {
    server.use(http.get('/api/code/:sha/callers', busy))
    const error = await createCallHierarchyProvider()
      .incomingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.findById })
      .catch((e: unknown) => e)
    expect(error).toBeInstanceOf(CodeError)
    expect((error as CodeError).busy).toBe(true)
    server.use(http.get('/api/code/:sha/callers', () => new HttpResponse(null, { status: 503 })))
    const other = await createCallHierarchyProvider()
      .incomingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.findById })
      .catch((e: unknown) => e)
    expect((other as CodeError).busy).toBe(false)
  })

  it('shows in the hover as busy, never as nothing', async () => {
    server.use(http.get('/api/code/:sha/hover', busy))
    const hover = await createHoverProvider().provideHover(
      { uri: codeUri(CODE_MOCK_SHA, SERVICE_PATH) },
      { lineNumber: 16, column: codeMockFile(SERVICE_PATH)[15].indexOf('load') + 2 },
    )
    expect(hover?.contents.map((c) => c.value).join('\n')).toContain('The index is busy')
    expect(hover?.contents.every((c) => !c.isTrusted && !c.supportHtml)).toBe(true)
  })
})

describe('symbol ranges and hover contents', () => {
  const symbol = {
    id: SYMBOLS.save,
    kind: 'METHOD' as const,
    name: 'save',
    signature: 'void save()',
    path: SERVICE_PATH,
    lines: { start: 19, end: 21 },
  }
  const ready = { commit: CODE_MOCK_SHA, state: 'READY' as const }

  it('falls back to the first line of the declaration without a name position', () => {
    expect(symbolRange(symbol)).toEqual({
      startLineNumber: 19,
      startColumn: 1,
      endLineNumber: 19,
      endColumn: 1,
    })
  })

  it('never returns an empty name range', () => {
    expect(symbolRange({ ...symbol, namePosition: { line: 4, column: 9, endColumn: 9 } })).toEqual({
      startLineNumber: 4,
      startColumn: 9,
      endLineNumber: 4,
      endColumn: 10,
    })
  })

  it("takes the symbol's Javadoc when the hover has none, and skips a blank one", () => {
    const withSymbolDoc = hoverContents({
      index: ready,
      hover: { symbol: { ...symbol, javadoc: 'Saves it.' }, signature: 'void save()' },
    })!
    expect(withSymbolDoc.map((c) => c.value)).toContain('Saves it\\.')
    const blank = hoverContents({
      index: ready,
      hover: { symbol, signature: 'void save()', javadoc: '  \n ' },
    })!
    expect(blank).toHaveLength(2)
    expect(hoverContents({ index: ready })).toBeUndefined()
  })
})

describe('call hierarchy provider', () => {
  const provider = createCallHierarchyProvider()

  it('prepares the symbol at a position', async () => {
    const { model, position } = at(RESOLVER_PATH, 14, 'findById')
    expect(await provider.prepare(model, position)).toEqual({
      sha: CODE_MOCK_SHA,
      symbol: SYMBOLS.findById,
      path: SERVICE_PATH,
      line: 15,
    })
    const blank = at(SERVICE_PATH, 3, 'Loads')
    expect(await provider.prepare(blank.model, blank.position)).toBeUndefined()
  })

  it('groups incoming calls by caller, with their entry points', async () => {
    const result = await provider.incomingCalls({
      sha: CODE_MOCK_FULL_SHA,
      symbol: SYMBOLS.findById,
    })
    expect(result.index.state).toBe('READY')
    expect(result.truncated).toBe(false)
    expect(result.calls.map((c) => [c.item.symbol, c.item.path, c.item.line])).toEqual([
      [SYMBOLS.resolverQuery, RESOLVER_PATH, 14],
      [SYMBOLS.testCase, TEST_PATH, 8],
    ])
    expect(result.calls[0].sites[0].callerEntryPoint?.kind).toBe('GRAPHQL_QUERY')
    expect(result.emptyReasons).toBeUndefined()
  })

  it('asks for direct callers only, one level at a time', async () => {
    let depth: string | null = null
    server.use(
      http.get('/api/code/:sha/callers', ({ request }) => {
        depth = new URL(request.url).searchParams.get('depth')
        return HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY' },
          symbol: SYMBOLS.findById,
          sites: [],
          truncated: false,
        })
      }),
    )
    await provider.incomingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.findById })
    expect(depth).toBe('1')
  })

  it('keeps the "via" mark of a dispatch call', async () => {
    const result = await provider.incomingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.jdbiLoad })
    expect(result.calls).toHaveLength(1)
    expect(result.calls[0].sites[0]).toMatchObject({
      caller: SYMBOLS.findById,
      confidence: 'DISPATCH',
      via: SYMBOLS.daoLoad,
    })
  })

  it('passes on the empty reasons, the declared flag and truncation', async () => {
    const none = await provider.incomingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.purgeArchived })
    expect(none.calls).toEqual([])
    expect(none.emptyReasons).toEqual(EMPTY_REASONS)
    expect(none.declared).toBe(true)
    const cut = await provider.incomingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.daoSave })
    expect(cut.truncated).toBe(true)
  })

  it('lists outgoing calls', async () => {
    const result = await provider.outgoingCalls({ sha: CODE_MOCK_SHA, symbol: SYMBOLS.findById })
    expect(result.calls.map((c) => [c.item.symbol, c.item.path, c.item.line])).toEqual([
      [SYMBOLS.daoLoad, SERVICE_PATH, 16],
    ])
  })

  it('reports the index state of an unindexed commit, with no calls', async () => {
    const result = await provider.incomingCalls({
      sha: CODE_MOCK_UNINDEXED_SHA,
      symbol: SYMBOLS.findById,
    })
    expect(result.index.state).toBe('NOT_INDEXED')
    expect(result.calls).toEqual([])
  })

  it('fails with the status for a symbol the index does not know', async () => {
    const failure = provider.incomingCalls({ sha: CODE_MOCK_SHA, symbol: 'no.Such#thing()' })
    await expect(failure).rejects.toBeInstanceOf(CodeError)
    await expect(failure).rejects.toMatchObject({ status: 404 })
  })
})
