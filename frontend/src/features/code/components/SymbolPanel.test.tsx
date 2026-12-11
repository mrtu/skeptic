import { QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import {
  COVERAGE_NOTES,
  CODE_MOCK_FULL_SHA,
  CODE_MOCK_SHA,
  CODE_MOCK_UNINDEXED_SHA,
  DAO_PATH,
  EMPTY_REASONS,
  JDBI_PATH,
  RESOLVER_PATH,
  SERVICE_PATH,
  SYMBOLS,
  TEST_PATH,
  codeHandlers,
  codeMockFile,
} from '../../../mocks/code'
import { renderWithQueries } from '../../diff/testing'
import type { CodePosition } from '../types'
import { CodeRefResolverContext } from '../../refs'
import type { TrailEntry } from '../trail'
import { useTrailResolver } from '../useTrailResolver'
import { SymbolPanel, type PanelFocus } from './SymbolPanel'
import type { ReactNode } from 'react'

/** The code screen's resolver: every reference goes through the trail to `go` (REF-2). */
function OnTrail({ go, children }: { go: (entry: TrailEntry) => void; children: ReactNode }) {
  return (
    <CodeRefResolverContext.Provider value={useTrailResolver(go)}>
      {children}
    </CodeRefResolverContext.Provider>
  )
}

const server = setupServer(...codeHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

function at(path: string, line: number, name: string, sha = CODE_MOCK_SHA): CodePosition {
  const index = codeMockFile(path)[line - 1].indexOf(name)
  if (index < 0) throw new Error(`${name} not on ${path}:${line}`)
  return { sha, path, line, column: index + 2 }
}

function renderPanel(target: CodePosition | undefined, focus?: PanelFocus) {
  const onNavigate = vi.fn()
  const view = renderWithQueries(
    <OnTrail go={onNavigate}>
      <SymbolPanel target={target} focus={focus} />
    </OnTrail>,
  )
  return { ...view, onNavigate }
}

const section = (name: string) =>
  screen.getByText(name, { selector: 'summary' }).closest('details') as HTMLElement

describe('SymbolPanel', () => {
  it('asks for a click when it has no position', () => {
    renderPanel(undefined)
    expect(screen.getByText('Click a name in the code to see its symbol here.')).toBeTruthy()
  })

  it('shows the signature, and hostile Javadoc as text', async () => {
    const { container } = renderPanel(at(SERVICE_PATH, 15, 'findById'))
    expect(await screen.findByText('ExperimentService.findById(long, long)')).toBeTruthy()
    expect(container.querySelector('.code-signature')?.textContent).toBe(
      'public Experiment findById(long orgId, long id)',
    )
    const javadoc = container.querySelector('.code-javadoc')!
    expect(javadoc.textContent).toContain('<img src=x onerror="window.__codeXss=true">')
    expect(javadoc.textContent).toContain('<b>Never</b>')
    expect(container.querySelector('img')).toBeNull()
    expect(container.querySelector('b')).toBeNull()
  })

  it('names a constructor by its type, as the index writes its id (#Type(...))', async () => {
    expect(SYMBOLS.serviceCtor).toBe(
      'io.netspring.polymon.experiments.ExperimentService#ExperimentService(io.netspring.polymon.experiments.ExperimentDao)',
    )
    renderPanel(at(SERVICE_PATH, 7, 'ExperimentService'))
    expect(
      await screen.findByText('ExperimentService.ExperimentService(ExperimentDao)'),
    ).toBeTruthy()
  })

  it('lists callers with their entry points, and tests apart, at a commit that records every kind', async () => {
    renderPanel(at(SERVICE_PATH, 15, 'findById', CODE_MOCK_FULL_SHA))
    const callers = await waitFor(() => {
      const list = section('Callers').querySelectorAll('.code-site')
      expect(list).toHaveLength(2)
      return section('Callers')
    })
    expect(within(callers).getByText('ExperimentResolver.experiment(long, long)')).toBeTruthy()
    expect(within(callers).getByText('GraphQL query experiment')).toBeTruthy()
    expect(within(callers).getByText('ExperimentServiceTest.findsById()')).toBeTruthy()
    const tests = section('Tests')
    await waitFor(() =>
      expect(within(tests).getByText('Test ExperimentServiceTest#findsById')).toBeTruthy(),
    )
    // The GraphQL path is an entry point, not a test
    expect(within(tests).queryByText('GraphQL query experiment')).toBeNull()
  })

  it('navigates to a call site when a caller is clicked', async () => {
    const { onNavigate } = renderPanel(at(SERVICE_PATH, 15, 'findById'))
    const caller = await screen.findByText('ExperimentResolver.experiment(long, long)')
    const link = caller.closest('a')!
    // A code reference with its place in the link, opened through the trail (REF-2)
    expect(link.getAttribute('href')).toBe(`/code/${CODE_MOCK_SHA}/${RESOLVER_PATH}#L14`)
    fireEvent.click(caller)
    await waitFor(() =>
      expect(onNavigate).toHaveBeenCalledWith({
        sha: CODE_MOCK_SHA,
        path: RESOLVER_PATH,
        line: 14,
        label: 'ExperimentResolver.experiment(long, long)',
      }),
    )
  })

  it('opens a call site in the code screen in a new tab on ⌘-click, not through the trail', async () => {
    const open = vi.spyOn(window, 'open').mockImplementation(() => null)
    const { onNavigate } = renderPanel(at(SERVICE_PATH, 15, 'findById'))
    const caller = await screen.findByText('ExperimentResolver.experiment(long, long)')
    fireEvent.click(caller, { metaKey: true })
    await waitFor(() =>
      expect(open).toHaveBeenCalledWith(
        `/code/${CODE_MOCK_SHA}/${RESOLVER_PATH}#L14`,
        '_blank',
        'noopener,noreferrer',
      ),
    )
    expect(onNavigate).not.toHaveBeenCalled()
    open.mockRestore()
  })

  it('shows overlay notes as text, a note about another symbol as a reference to it', async () => {
    server.use(
      http.get('/api/code/:sha/definition', ({ params }) =>
        HttpResponse.json({
          index: { commit: params.sha as string, state: 'READY' },
          symbol: {
            id: SYMBOLS.findById,
            kind: 'METHOD',
            name: 'findById',
            signature: 'Experiment findById(long, long)',
            path: SERVICE_PATH,
            lines: { start: 62, end: 64 },
            overlay: [
              { module: 'polymon', kind: 'invariant', text: 'Scoped <b>by</b> org', stale: false },
              {
                module: 'polymon',
                kind: 'context',
                text: 'Joined by name',
                stale: true,
                byName: true,
                symbol: 'io.x.Other#findById(long)',
              },
            ],
          },
        }),
      ),
      http.get('/api/code/:sha/symbol', ({ params }) =>
        HttpResponse.json({ index: { commit: params.sha as string, state: 'READY' } }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    const notes = await screen.findByRole('list', { name: 'Overlay notes' })
    expect(within(notes).getByText('Scoped <b>by</b> org')).toBeTruthy()
    expect(notes.querySelector('b')).toBeNull()
    // Outside a workspace a symbol is looked up at once: one the index lacks is text with the reason
    expect(
      await within(notes).findByLabelText(
        'Overlay note on: Other.findById(long), The index has no declaration of this symbol',
      ),
    ).toBeTruthy()
    expect(within(notes).queryByRole('link')).toBeNull()
  })

  it('marks a dispatch caller with "via" and lists overrides', async () => {
    renderPanel(at(JDBI_PATH, 5, 'load'))
    const callers = await waitFor(() => {
      expect(section('Callers').querySelector('.code-site')).not.toBeNull()
      return section('Callers')
    })
    const row = callers.querySelector(`[data-symbol="${SYMBOLS.findById}"]`)!
    expect(row.classList).toContain('code-confidence-dispatch')
    expect(within(row as HTMLElement).getByText('via ExperimentDao.load(long, long)')).toBeTruthy()
    const overrides = section('Overrides')
    await waitFor(() =>
      expect(within(overrides).getByText('ExperimentDao.load(long, long)')).toBeTruthy(),
    )
  })

  it('marks a name-only caller', async () => {
    renderPanel(at(SERVICE_PATH, 19, 'save'))
    const row = await waitFor(() => {
      const found = section('Callers').querySelector(`[data-symbol="${SYMBOLS.resolverMutation}"]`)
      expect(found).not.toBeNull()
      return found as HTMLElement
    })
    expect(row.classList).toContain('code-confidence-name')
    expect(within(row).getByText('name match')).toBeTruthy()
  })

  it('says "no callers found" with the reasons, never dead code', async () => {
    renderPanel(at(SERVICE_PATH, 24, 'purgeArchived'))
    const callers = await waitFor(() => {
      expect(within(section('Callers')).getByText('No callers found.')).toBeTruthy()
      return section('Callers')
    })
    const reasons = within(callers).getByRole('list', { name: 'Possible reasons' })
    expect(
      within(reasons)
        .getAllByRole('listitem')
        .map((li) => li.textContent),
    ).toEqual(EMPTY_REASONS)
  })

  it('falls back to its own reasons when the app sent none', async () => {
    server.use(
      http.get('/api/code/:sha/callers', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY' },
          symbol: SYMBOLS.purgeArchived,
          sites: [],
          truncated: false,
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 24, 'purgeArchived'))
    await waitFor(() =>
      expect(within(section('Callers')).getByText(/Not proof of dead code/)).toBeTruthy(),
    )
  })

  it('says when the list was cut, by its size or its time (FIX-22: searches end after 20 s)', async () => {
    renderPanel(at(DAO_PATH, 7, 'save'))
    await waitFor(() =>
      expect(
        within(section('Callers')).getByText(
          'More callers may exist than are listed: the search stopped at its size or time limit.',
        ),
      ).toBeTruthy(),
    )
  })

  it('says every cut list may be cut by time too, not by a limit only', async () => {
    const cut = ({ request }: { request: Request }) => {
      const symbol = new URL(request.url).searchParams.get('symbol')
      const view = new URL(request.url).pathname.split('/').at(-1)
      const index = { commit: CODE_MOCK_SHA, state: 'READY', skippedUnits: 0 }
      if (view === 'overrides')
        return HttpResponse.json({ index, symbol, overrides: [], truncated: true })
      if (view === 'entry-paths')
        return HttpResponse.json({ index, symbol, paths: [], truncated: true })
      return HttpResponse.json({ index, symbol, sites: [], truncated: true, declared: true })
    }
    server.use(
      http.get('/api/code/:sha/overrides', cut),
      http.get('/api/code/:sha/entry-paths', cut),
      http.get('/api/code/:sha/callers', cut),
      http.get('/api/code/:sha/references', ({ request }) => {
        const index = { commit: CODE_MOCK_SHA, state: 'READY', skippedUnits: 0 }
        void request
        return HttpResponse.json({
          index,
          symbol: SYMBOLS.findById,
          references: [],
          truncated: true,
        })
      }),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'), { section: 'references', nonce: 1 })
    await screen.findByText('ExperimentService.findById(long, long)', { selector: 'h2' })
    fireEvent.click(screen.getByText('Entry points', { selector: 'summary' }))
    fireEvent.click(screen.getByText('Call hierarchy', { selector: 'summary' }))
    await waitFor(() => {
      for (const name of [
        'Callers',
        'Overrides',
        'Tests',
        'Entry points',
        'Call hierarchy',
        'References',
      ]) {
        expect(within(section(name)).getByText(/time limit/)).toBeTruthy()
      }
    })
  })

  it('offers to ask again when a call hierarchy level is busy', async () => {
    let free = false
    server.use(
      http.get('/api/code/:sha/callers', () =>
        free
          ? undefined
          : HttpResponse.json(
              { status: 503, code: 'INDEX_BUSY', detail: 'busy' },
              { status: 503, headers: { 'Retry-After': '1' } },
            ),
      ),
    )
    renderPanel(at(DAO_PATH, 5, 'load'), { section: 'hierarchy', nonce: 1 })
    const hierarchy = await waitFor(() => {
      expect(within(section('Call hierarchy')).getByText(/^The index is busy/)).toBeTruthy()
      return section('Call hierarchy')
    })
    free = true
    fireEvent.click(within(hierarchy).getByRole('button', { name: 'Try again' }))
    await waitFor(() =>
      expect(within(hierarchy).getByText('ExperimentService.findById(long, long)')).toBeTruthy(),
    )
  })

  it('says when the index has no declaration, and when a symbol is cross-cutting', async () => {
    server.use(
      http.get('/api/code/:sha/callers', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY' },
          symbol: SYMBOLS.findById,
          sites: [
            {
              caller: SYMBOLS.resolverQuery,
              callee: SYMBOLS.findById,
              path: RESOLVER_PATH,
              line: 14,
              kind: 'CALL',
              confidence: 'RESOLVED',
              depth: 1,
            },
          ],
          truncated: false,
          declared: false,
          crossCutting: { wraps: 42, kind: 'GraphQL wrapper' },
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    await waitFor(() =>
      expect(
        within(section('Callers')).getByText(/has no declaration of this symbol/),
      ).toBeTruthy(),
    )
    expect(
      within(section('Callers')).getByText(/wraps 42 entry points \(GraphQL wrapper\)/),
    ).toBeTruthy()
  })

  it('says plainly when the commit is not indexed, with no lists', async () => {
    renderPanel(at(SERVICE_PATH, 16, 'load', CODE_MOCK_UNINDEXED_SHA))
    expect(await screen.findByText(/is not indexed, so code navigation has nothing/)).toBeTruthy()
    expect(screen.queryByText('Callers')).toBeNull()
  })

  it('says not indexed in a list whose own answer is not ready, not "no callers"', async () => {
    server.use(
      http.get('/api/code/:sha/callers', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'INDEXING' },
          symbol: SYMBOLS.findById,
          sites: [],
          truncated: false,
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    await waitFor(() =>
      expect(within(section('Callers')).getByText(/is being indexed/)).toBeTruthy(),
    )
    expect(within(section('Callers')).queryByText('No callers found.')).toBeNull()
  })

  it('shows a partial index on the symbol', async () => {
    server.use(
      http.get('/api/code/:sha/definition', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY', resolutionRate: 0.8 },
          symbol: {
            id: SYMBOLS.purgeArchived,
            kind: 'METHOD',
            name: 'purgeArchived',
            signature: 'public void purgeArchived()',
            path: SERVICE_PATH,
            lines: { start: 24, end: 25 },
          },
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 24, 'purgeArchived'))
    expect(
      (await screen.findAllByText(/Partial index: 80.0% of call sites resolved/)).length,
    ).toBeGreaterThan(0)
  })

  it('says there is no indexed symbol at a blank spot', async () => {
    renderPanel(at(SERVICE_PATH, 3, 'Loads'))
    expect(await screen.findByText(/No indexed symbol here/)).toBeTruthy()
  })

  it('says the index does not know a symbol on a 404', async () => {
    server.use(http.get('/api/code/:sha/callers', () => new HttpResponse(null, { status: 404 })))
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    await waitFor(() =>
      expect(
        within(section('Callers')).getByText(
          'The index does not know this symbol at this commit, so it has no callers.',
        ),
      ).toBeTruthy(),
    )
  })

  it('opens the focused section, and loads it only then', async () => {
    let asked = 0
    server.use(
      http.get('/api/code/:sha/references', () => {
        asked++
        return undefined
      }),
    )
    const target = at(SERVICE_PATH, 15, 'findById')
    const view = renderPanel(target)
    await screen.findByText('ExperimentService.findById(long, long)')
    expect(section('References').hasAttribute('open')).toBe(false)
    expect(asked).toBe(0)
    view.rerender(
      <QueryClientProvider client={view.client}>
        <OnTrail go={view.onNavigate}>
          <SymbolPanel target={target} focus={{ section: 'references', nonce: 1 }} />
        </OnTrail>
      </QueryClientProvider>,
    )
    await waitFor(() => expect(section('References').hasAttribute('open')).toBe(true))
    await waitFor(() => expect(within(section('References')).getAllByRole('link').length).toBe(2))
    expect(asked).toBeGreaterThan(0)
    expect(
      within(section('References')).getByText('ExperimentServiceTest.findsById()'),
    ).toBeTruthy()
  })

  it('lists tests found by their annotation where the index records main methods only, each note once (N21-3)', async () => {
    renderPanel(at(SERVICE_PATH, 15, 'findById'), { section: 'entryPaths', nonce: 1 })
    const callers = await waitFor(() => {
      expect(section('Callers').querySelectorAll('.code-site')).toHaveLength(2)
      return section('Callers')
    })
    // The resolver is no entry point to an index that records main methods only
    expect(within(callers).queryByText('GraphQL query experiment')).toBeNull()
    const tests = section('Tests')
    await waitFor(() =>
      expect(within(tests).getByText('Test ExperimentServiceTest#findsById')).toBeTruthy(),
    )
    expect(
      within(tests).getByText(/^Tests here are methods with a JUnit test annotation/),
    ).toBeTruthy()
    const paths = section('Entry points')
    expect(
      within(paths).getByText('No entry point reaches this symbol through the call graph.'),
    ).toBeTruthy()
    for (const note of COVERAGE_NOTES) expect(within(paths).getAllByText(note)).toHaveLength(1)
  })

  it('traces entry points with their steps', async () => {
    renderPanel(at(DAO_PATH, 5, 'load', CODE_MOCK_FULL_SHA), { section: 'entryPaths', nonce: 1 })
    const paths = await waitFor(() => {
      expect(within(section('Entry points')).getByText('GraphQL query experiment')).toBeTruthy()
      return section('Entry points')
    })
    const steps = within(paths)
      .getAllByRole('listitem')
      .filter((li) => li.closest('ol'))
    expect(steps.map((li) => li.getAttribute('data-symbol'))).toEqual([
      SYMBOLS.resolverQuery,
      SYMBOLS.findById,
    ])
  })

  /** The app's answer when every read connection to the index stays busy (FIX-20). */
  const busy = () =>
    HttpResponse.json(
      { status: 503, code: 'INDEX_BUSY', detail: 'busy' },
      { status: 503, headers: { 'Retry-After': '1' } },
    )

  it('says the index is busy, never nothing, and asks again on request', async () => {
    let free = false
    server.use(http.get('/api/code/:sha/definition', () => (free ? undefined : busy())))
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    // At once, not after retries with their back-off: the app already waited for a connection
    expect(await screen.findByText(/^The index is busy/, undefined, { timeout: 500 })).toBeTruthy()
    expect(screen.queryByText(/No indexed symbol here/)).toBeNull()
    free = true
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findByText('ExperimentService.findById(long, long)')).toBeTruthy()
  })

  it('keeps a loaded symbol and its lists when asking again is busy, with the notice over them (F23-4)', async () => {
    let free = true
    server.use(
      http.get('/api/code/:sha/definition', () => (free ? undefined : busy())),
      http.get('/api/code/:sha/callers', () => (free ? undefined : busy())),
    )
    const { client } = renderPanel(at(SERVICE_PATH, 15, 'findById'))
    expect(await screen.findByText('ExperimentService.findById(long, long)')).toBeTruthy()
    await waitFor(() =>
      expect(within(section('Callers')).queryByText(/Loading callers/)).toBeNull(),
    )
    const sites = () => section('Callers').querySelectorAll('.code-site-link').length
    const callersBefore = sites()
    expect(callersBefore).toBeGreaterThan(0)
    // A window focus asks again, and the index is busy
    free = false
    await client.refetchQueries()
    await waitFor(() => expect(screen.getAllByText(/^The index is busy/).length).toBeGreaterThan(1))
    expect(screen.getByText('ExperimentService.findById(long, long)')).toBeTruthy()
    expect(sites()).toBe(callersBefore)
    expect(within(section('Callers')).getByText(/^The index is busy/)).toBeTruthy()
  })

  it('says a section is busy rather than empty', async () => {
    server.use(http.get('/api/code/:sha/callers', busy))
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    await waitFor(() =>
      expect(within(section('Callers')).getByText(/^The index is busy/)).toBeTruthy(),
    )
    expect(within(section('Callers')).queryByText('No callers found.')).toBeNull()
  })

  it('says there is no symbol when the references name none', async () => {
    server.use(
      http.get('/api/code/:sha/references', () =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY', skippedUnits: 0 },
          references: [],
          truncated: false,
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'), { section: 'references', nonce: 1 })
    await waitFor(() =>
      expect(within(section('References')).getByText(/^No indexed symbol here/)).toBeTruthy(),
    )
    expect(within(section('References')).queryByText(/No references found/)).toBeNull()
  })

  it('flags lists that may be incomplete when the index skipped files', async () => {
    server.use(
      http.get('/api/code/:sha/definition', () =>
        HttpResponse.json({
          index: {
            commit: CODE_MOCK_SHA,
            state: 'READY',
            files: 5,
            resolutionRate: 1,
            unresolvedTypes: {},
            skippedUnits: 2,
          },
          symbol: {
            id: SYMBOLS.findById,
            kind: 'METHOD',
            name: 'findById',
            signature: 'public Experiment findById(long orgId, long id)',
            path: SERVICE_PATH,
            lines: { start: 15, end: 17 },
          },
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'))
    expect(
      await screen.findByText(
        /2 source files at commit c0de000000 could not be indexed, so lists may be incomplete/,
      ),
    ).toBeTruthy()
  })

  it('shows the entry point kinds, where tests came from and what the search leaves out', async () => {
    const notes = [
      'Entry points: the index at this commit records only main methods, so GraphQL resolvers are not entry points yet.',
      'Tests: methods annotated @Test count as test entry points.',
    ]
    server.use(
      http.get('/api/code/:sha/entry-paths', ({ request }) =>
        HttpResponse.json({
          index: { commit: CODE_MOCK_SHA, state: 'READY', skippedUnits: 0 },
          symbol: new URL(request.url).searchParams.get('symbol'),
          paths: [],
          truncated: false,
          // As the app sends them since FIX-23: the coverage notes once, not repeated in the reasons
          emptyReasons: EMPTY_REASONS,
          entryPointKinds: ['MAIN'],
          testsFrom: 'TEST_ANNOTATIONS',
          coverageNotes: notes,
        }),
      ),
    )
    renderPanel(at(SERVICE_PATH, 15, 'findById'), { section: 'entryPaths', nonce: 1 })
    const paths = await waitFor(() => {
      expect(within(section('Entry points')).getByText(notes[0])).toBeTruthy()
      return section('Entry points')
    })
    expect(within(paths).getByText('Entry point kinds the index recorded: Main')).toBeTruthy()
    // Each note once
    for (const note of notes) expect(within(paths).getAllByText(note)).toHaveLength(1)
    expect(within(paths).getByText(EMPTY_REASONS[0])).toBeTruthy()
    const tests = section('Tests')
    expect(within(tests).getByText(notes[1])).toBeTruthy()
    expect(
      within(tests).getByText(
        'Tests here are methods with a JUnit test annotation: the index records no test entry points at this commit.',
      ),
    ).toBeTruthy()
  })

  it('shows the call hierarchy one level at a time', async () => {
    const { onNavigate } = renderPanel(at(DAO_PATH, 5, 'load'), { section: 'hierarchy', nonce: 1 })
    const hierarchy = await waitFor(() => {
      expect(
        within(section('Call hierarchy')).getByText('ExperimentService.findById(long, long)'),
      ).toBeTruthy()
      return section('Call hierarchy')
    })
    fireEvent.click(
      within(hierarchy).getByRole('button', {
        name: 'Expand ExperimentService.findById(long, long)',
      }),
    )
    await waitFor(() =>
      expect(within(hierarchy).getByText('ExperimentServiceTest.findsById()')).toBeTruthy(),
    )
    fireEvent.click(within(hierarchy).getByText('ExperimentServiceTest.findsById()'))
    await waitFor(() =>
      expect(onNavigate).toHaveBeenCalledWith(
        expect.objectContaining({ path: TEST_PATH, line: 8 }),
      ),
    )
    fireEvent.click(within(hierarchy).getByRole('button', { name: 'Callees' }))
    await waitFor(() => expect(within(hierarchy).getByText('No callees found.')).toBeTruthy())
  })
})
