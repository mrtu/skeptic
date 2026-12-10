import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  CODE_MOCK_SHA,
  CODE_MOCK_UNINDEXED_SHA,
  DAO_PATH,
  RESOLVER_PATH,
  SERVICE_PATH,
  codeHandlers,
  codeMockFile,
} from '../../../mocks/code'
import { metaHandlers } from '../../../mocks/meta'
import { treeHandlers } from '../../../mocks/tree'
import { renderWithQueries } from '../../diff/testing'
import { QueryClientProvider, type QueryClient } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import type { ReactElement } from 'react'
import { Trail } from '../trail'
import type { CodeEditorProps } from './CodeEditor'
import { CodeScreen } from './CodeScreen'

const editor = vi.hoisted(() => ({ props: undefined as CodeEditorProps | undefined }))

// Monaco cannot load in happy-dom: the editor is a stand-in that records what the screen gives it
vi.mock('./CodeEditor', () => ({
  default: (props: CodeEditorProps) => {
    editor.props = props
    return <div data-testid="editor" data-path={props.path} data-line={props.line} />
  },
}))
vi.mock('./CompareEditor', () => ({
  default: ({ base }: { base: string }) => <div data-testid="compare" data-base={base} />,
}))

const server = setupServer(...codeHandlers, ...treeHandlers, ...metaHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  editor.props = undefined
})
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

const BASE = 'ba5e000000000000000000000000000000000001'

const renderWithQueriesOn = (client: QueryClient, ui: ReactElement) =>
  render(<QueryClientProvider client={client}>{ui}</QueryClientProvider>)

function renderScreen(props: Partial<Parameters<typeof CodeScreen>[0]> = {}) {
  const store = new Trail()
  const onNavigate = vi.fn()
  const view = renderWithQueries(
    <CodeScreen
      sha={CODE_MOCK_SHA}
      path={RESOLVER_PATH}
      line={14}
      onNavigate={onNavigate}
      store={store}
      {...props}
    />,
  )
  return { ...view, store, onNavigate }
}

const panel = () => screen.getByRole('complementary', { name: 'Symbol' })
const position = (path: string, line: number, name: string) => ({
  sha: CODE_MOCK_SHA,
  path,
  line,
  column: codeMockFile(path)[line - 1].indexOf(name) + 2,
})

describe('CodeScreen', () => {
  it('opens the file at its line and puts it on the trail', async () => {
    const { store } = renderScreen()
    const shown = await screen.findByTestId('editor')
    expect(shown.dataset.path).toBe(RESOLVER_PATH)
    expect(editor.props?.content).toBe(codeMockFile(RESOLVER_PATH).join('\n') + '\n')
    expect(editor.props?.line).toBe(14)
    expect(store.getSnapshot().entries).toEqual([
      { sha: CODE_MOCK_SHA, path: RESOLVER_PATH, line: 14 },
    ])
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(RESOLVER_PATH)
    // No base, no comparison on offer
    expect(editor.props?.onCompareWithBase).toBeUndefined()
    expect(screen.queryByRole('button', { name: /Compare with base/ })).toBeNull()
  })

  it('records a jump on the trail and tells the route', async () => {
    const { store, onNavigate } = renderScreen()
    await screen.findByTestId('editor')
    const target = { sha: CODE_MOCK_SHA, path: SERVICE_PATH, line: 15, column: 21 }
    act(() => editor.props!.onNavigate(target))
    expect(onNavigate).toHaveBeenCalledWith(target)
    expect(store.getSnapshot().entries.map((e) => e.path)).toEqual([RESOLVER_PATH, SERVICE_PATH])
  })

  it('asks the editor to reveal again on a jump to the place it already shows (UI4-3)', async () => {
    const { store, onNavigate } = renderScreen()
    await screen.findByTestId('editor')
    const before = editor.props?.reveal
    // F12 on a call of the method the URL points at: the same place
    act(() => editor.props!.onNavigate({ sha: CODE_MOCK_SHA, path: RESOLVER_PATH, line: 14 }))
    expect(onNavigate).toHaveBeenCalledTimes(1)
    expect(editor.props?.reveal).not.toBe(before)
    expect(store.getSnapshot().entries).toHaveLength(1)
    const after = editor.props?.reveal
    fireEvent.click(
      within(screen.getByRole('navigation', { name: 'Trail' })).getByRole('button', {
        name: /ExperimentResolver.java:14/,
      }),
    )
    expect(editor.props?.reveal).not.toBe(after)
  })

  it('goes back and forward on the trail without new entries', async () => {
    const { store, onNavigate } = renderScreen()
    await screen.findByTestId('editor')
    act(() => editor.props!.onNavigate({ sha: CODE_MOCK_SHA, path: SERVICE_PATH, line: 15 }))
    onNavigate.mockClear()

    const trail = screen.getByRole('navigation', { name: 'Trail' })
    fireEvent.click(within(trail).getByRole('button', { name: 'Back' }))
    expect(onNavigate).toHaveBeenCalledWith(
      { sha: CODE_MOCK_SHA, path: RESOLVER_PATH, line: 14 },
      { replace: true },
    )
    expect(store.getSnapshot().index).toBe(0)

    // The editor's own shortcuts move on the same trail
    act(() => editor.props!.onForward!())
    expect(onNavigate).toHaveBeenLastCalledWith(
      { sha: CODE_MOCK_SHA, path: SERVICE_PATH, line: 15 },
      { replace: true },
    )
    act(() => editor.props!.onBack!())
    expect(store.getSnapshot().index).toBe(0)
    expect(store.getSnapshot().entries).toHaveLength(2)
  })

  it('shows the symbol and the section a context menu action asks for', async () => {
    renderScreen()
    await screen.findByTestId('editor')
    act(() => editor.props!.onAction!('callers', position(RESOLVER_PATH, 14, 'findById')))
    await within(panel()).findByText('ExperimentService.findById(long, long)')
    const callers = within(panel())
      .getByText('Callers', { selector: 'summary' })
      .closest('details')!
    expect(callers.hasAttribute('open')).toBe(true)
    await waitFor(() => expect(callers.querySelectorAll('.code-site')).toHaveLength(2))
  })

  it('follows the cursor after it rests', async () => {
    renderScreen()
    await screen.findByTestId('editor')
    act(() => editor.props!.onCursor!(position(DAO_PATH, 5, 'load')))
    act(() => editor.props!.onCursor!(position(RESOLVER_PATH, 14, 'findById')))
    // Only the last position counts
    await within(panel()).findByText('ExperimentService.findById(long, long)')
    expect(within(panel()).queryByText('ExperimentDao.load(long, long)')).toBeNull()
  })

  it('opens with the symbol at the line and column it was sent to', async () => {
    renderScreen({
      path: SERVICE_PATH,
      line: 15,
      column: position(SERVICE_PATH, 15, 'findById').column,
    })
    await within(panel()).findByText('ExperimentService.findById(long, long)')
  })

  it('says when the commit is not indexed', async () => {
    renderScreen({ sha: CODE_MOCK_UNINDEXED_SHA })
    await screen.findByTestId('editor')
    expect(screen.getByRole('status').textContent).toMatch(
      /Commit c0de000000 is not indexed, so code navigation has nothing to show here/,
    )
  })

  /** The file as the app sends it (UI4-1): `index` with the state, `indexed` deprecated. */
  const fileAnswer = (sha: unknown, index: Record<string, unknown>) =>
    HttpResponse.json({
      commit: sha,
      path: RESOLVER_PATH,
      binary: false,
      content: codeMockFile(RESOLVER_PATH).join('\n'),
      index: { commit: sha, ...index },
      indexed: index.state === 'READY',
    })
  const appFile = (index: Record<string, unknown>) =>
    http.get('/api/code/:sha/file', ({ params }) => fileAnswer(params.sha, index))
  const READY = { state: 'READY', files: 5, resolutionRate: 1, skippedUnits: 0 }

  it("says what the file's index state is, from the app's own field", async () => {
    server.use(appFile({ state: 'INDEXING' }))
    const first = renderScreen()
    await screen.findByTestId('editor')
    expect(screen.getByRole('status').textContent).toMatch(/is being indexed/)
    first.unmount()

    server.use(appFile({ state: 'FAILED' }))
    const second = renderScreen()
    await screen.findByTestId('editor')
    expect(screen.getByRole('status').textContent).toMatch(/^Indexing commit c0de000000 failed/)
    second.unmount()

    server.use(appFile({ state: 'READY', files: 5, resolutionRate: 1, skippedUnits: 3 }))
    renderScreen()
    await screen.findByTestId('editor')
    expect(screen.getByRole('status').textContent).toMatch(
      /3 source files at commit c0de000000 could not be indexed, so lists may be incomplete/,
    )
  })

  it('shows nothing about a ready index that skipped nothing', async () => {
    server.use(appFile({ state: 'READY', files: 5, resolutionRate: 1, skippedUnits: 0 }))
    renderScreen()
    await screen.findByTestId('editor')
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('asks for the index state again rather than keeping the first answer', async () => {
    server.use(appFile({ state: 'NOT_INDEXED' }))
    const { client, unmount } = renderScreen()
    await screen.findByTestId('editor')
    expect(screen.getByRole('status').textContent).toMatch(/is not indexed/)
    unmount()

    // The index ran meanwhile: opening the file again says so
    server.use(appFile({ state: 'READY', files: 5, resolutionRate: 1, skippedUnits: 0 }))
    renderWithQueriesOn(
      client,
      <CodeScreen
        sha={CODE_MOCK_SHA}
        path={RESOLVER_PATH}
        onNavigate={vi.fn()}
        store={new Trail()}
      />,
    )
    await screen.findByTestId('editor')
    await waitFor(() => expect(screen.queryByRole('status')).toBeNull())
  })

  it('follows a commit that is being indexed until it is ready', async () => {
    let calls = 0
    server.use(
      http.get('/api/code/:sha/file', ({ params }) => {
        calls++
        return HttpResponse.json({
          commit: params.sha,
          path: RESOLVER_PATH,
          binary: false,
          content: 'class A {}',
          index:
            calls < 2
              ? { commit: params.sha, state: 'INDEXING' }
              : {
                  commit: params.sha,
                  state: 'READY',
                  files: 5,
                  resolutionRate: 1,
                  skippedUnits: 0,
                },
          indexed: calls >= 2,
        })
      }),
    )
    renderScreen({ indexPollMs: 20 })
    await screen.findByTestId('editor')
    await waitFor(() => expect(screen.queryByRole('status')).toBeNull())
    const settled = calls
    await new Promise((resolve) => setTimeout(resolve, 100))
    // Ready: no more polling
    expect(calls).toBe(settled)
  })

  /** The app's answer when every read connection to the index stays busy (FIX-20). */
  const busy = () =>
    HttpResponse.json(
      { status: 503, code: 'INDEX_BUSY', detail: 'busy' },
      { status: 503, headers: { 'Retry-After': '1' } },
    )

  it('keeps the file on screen when asking again fails, and says so over it (NX-1)', async () => {
    let answer: 'file' | 'busy' | 'refused' = 'file'
    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        answer === 'busy'
          ? busy()
          : answer === 'refused'
            ? HttpResponse.json({ status: 400 }, { status: 400 })
            : fileAnswer(params.sha, READY),
      ),
    )
    const { client } = renderScreen()
    await screen.findByTestId('editor')
    // A window focus asks again, and the index's readers are all busy
    answer = 'busy'
    await act(() => client.refetchQueries({ queryKey: ['code', 'file'] }))
    expect(screen.getByTestId('editor')).toBeTruthy()
    const notice = await screen.findByText(/^The index is busy/)
    expect(screen.queryByText('Could not load the file')).toBeNull()
    // Try again asks once more
    answer = 'file'
    fireEvent.click(
      within(notice.closest('.code-busy') as HTMLElement).getByRole('button', {
        name: 'Try again',
      }),
    )
    await waitFor(() => expect(screen.queryByText(/^The index is busy/)).toBeNull())
    expect(screen.getByTestId('editor')).toBeTruthy()

    // Any other failure keeps the file too, with what went wrong over it
    answer = 'refused'
    await act(() => client.refetchQueries({ queryKey: ['code', 'file'] }))
    expect(await screen.findByText(/^Could not check the file again/)).toBeTruthy()
    expect(screen.getByTestId('editor')).toBeTruthy()
  })

  it('says a busy first answer is busy, with Try again, not a broken file', async () => {
    let free = false
    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        free ? fileAnswer(params.sha, READY) : busy(),
      ),
    )
    renderScreen()
    expect(await screen.findByText(/^The index is busy/)).toBeTruthy()
    free = true
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findByTestId('editor')).toBeTruthy()
  })

  it('shows a file whose index state is absent (FIX-22)', async () => {
    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        HttpResponse.json({
          commit: params.sha,
          path: RESOLVER_PATH,
          binary: false,
          content: 'class A {}',
        }),
      ),
    )
    renderScreen()
    expect(await screen.findByTestId('editor')).toBeTruthy()
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('says the index state is unknown while the index is busy, and asks again (FIX-22)', async () => {
    let calls = 0
    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        fileAnswer(params.sha, ++calls < 3 ? { state: 'UNKNOWN' } : READY),
      ),
    )
    renderScreen({ indexPollMs: 20 })
    await screen.findByTestId('editor')
    expect(screen.getByRole('status').textContent).toMatch(
      /^The index was too busy to say whether commit c0de000000 is indexed/,
    )
    await waitFor(() => expect(screen.queryByRole('status')).toBeNull())
    expect(calls).toBeGreaterThanOrEqual(3)
    // Known now: no more asking
    const settled = calls
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(calls).toBe(settled)
  })

  it("asks the panel's questions again once the commit's index state changes (N21-2)", async () => {
    let indexed = false
    let file = 0
    server.use(
      http.get('/api/code/:sha/file', ({ params }) => {
        file++
        return fileAnswer(params.sha, indexed ? READY : { state: 'INDEXING' })
      }),
      http.get('/api/code/:sha/definition', ({ params }) =>
        indexed
          ? undefined
          : HttpResponse.json({ index: { commit: params.sha, state: 'INDEXING' } }),
      ),
    )
    const at = position(SERVICE_PATH, 15, 'findById')
    renderScreen({ path: SERVICE_PATH, line: at.line, column: at.column, indexPollMs: 20 })
    await waitFor(() => expect(within(panel()).getByText(/is being indexed/)).toBeTruthy())
    // The index finishes: the notice over the editor clears, and the panel no longer says "being indexed"
    indexed = true
    await waitFor(() => expect(file).toBeGreaterThan(1))
    expect(await within(panel()).findByText('ExperimentService.findById(long, long)')).toBeTruthy()
    expect(within(panel()).queryByText(/is being indexed/)).toBeNull()
  })

  it('offers Index again when the index of the commit failed, and follows it (NX-3)', async () => {
    let state = 'FAILED'
    const sent: unknown[] = []
    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        fileAnswer(params.sha, state === 'READY' ? READY : { state }),
      ),
      http.post('/api/session', () => HttpResponse.json({ token: 'tok' })),
      http.post('/api/jobs', async ({ request }) => {
        sent.push(await request.json())
        state = 'INDEXING'
        return HttpResponse.json(
          {
            id: '01JDIDX0000000000000000009',
            type: 'INDEX',
            head: CODE_MOCK_SHA,
            status: 'QUEUED',
            attempt: 1,
            createdAt: '2026-12-10T09:00:00Z',
          },
          { status: 202 },
        )
      }),
    )
    server.use(
      http.get('/api/jobs/:id', ({ params }) =>
        HttpResponse.json({
          id: params.id,
          type: 'INDEX',
          status: state === 'READY' ? 'SUCCEEDED' : 'RUNNING',
          attempt: 1,
          createdAt: '2026-12-10T09:00:00Z',
          stages: [],
        }),
      ),
    )
    renderScreen({ indexPollMs: 20 })
    await screen.findByTestId('editor')
    expect(screen.getAllByRole('status')[0].textContent).toMatch(
      /^Indexing commit c0de000000 failed/,
    )
    fireEvent.click(screen.getByRole('button', { name: 'Index again' }))
    expect(await screen.findByText(/Indexing queued/)).toBeTruthy()
    expect(sent).toEqual([{ type: 'INDEX', head: CODE_MOCK_SHA, params: { reindex: true } }])
    expect(await screen.findByText(/is being indexed/)).toBeTruthy()
    state = 'READY'
    await waitFor(() => expect(screen.queryByText(/is being indexed/)).toBeNull())
  })

  it('stops asking for the file once the job "Index again" queued ends, failed again or not (F23-2)', async () => {
    let files = 0
    let jobStatus = 'RUNNING'
    server.use(
      // The index fails again for the same cause: the file stays FAILED throughout
      http.get('/api/code/:sha/file', ({ params }) => {
        files++
        return fileAnswer(params.sha, { state: 'FAILED' })
      }),
      http.post('/api/session', () => HttpResponse.json({ token: 'tok' })),
      http.post('/api/jobs', () =>
        HttpResponse.json(
          {
            id: '01JDIDX0000000000000000010',
            type: 'INDEX',
            head: CODE_MOCK_SHA,
            status: 'QUEUED',
            attempt: 1,
            createdAt: '2026-12-10T09:00:00Z',
          },
          { status: 202 },
        ),
      ),
      http.get('/api/jobs/:id', ({ params }) =>
        HttpResponse.json({
          id: params.id,
          type: 'INDEX',
          status: jobStatus,
          attempt: 1,
          createdAt: '2026-12-10T09:00:00Z',
          stages: [],
        }),
      ),
    )
    renderScreen({ indexPollMs: 20 })
    await screen.findByTestId('editor')
    fireEvent.click(screen.getByRole('button', { name: 'Index again' }))
    await screen.findByText(/Indexing queued/)
    // While the job runs, the file is followed
    const before = files
    await waitFor(() => expect(files).toBeGreaterThan(before + 1))
    jobStatus = 'FAILED'
    // One last read once it ended, then none
    await new Promise((resolve) => setTimeout(resolve, 150))
    const settled = files
    await new Promise((resolve) => setTimeout(resolve, 200))
    expect(files).toBe(settled)
  })

  it('offers no Index again for a commit that is not failed', async () => {
    renderScreen({ sha: CODE_MOCK_UNINDEXED_SHA })
    await screen.findByTestId('editor')
    expect(screen.queryByRole('button', { name: 'Index again' })).toBeNull()
  })

  it('says when the file is not available, binary or too large, with no editor', async () => {
    const first = renderScreen({ path: 'no/such/File.java' })
    expect(await screen.findByText(/This file is not available/)).toBeTruthy()
    first.unmount()

    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        HttpResponse.json({ commit: params.sha, path: 'a.png', binary: true }),
      ),
    )
    const second = renderScreen({ path: 'a.png' })
    expect(await screen.findByText('This is a binary file, so it is not shown.')).toBeTruthy()
    second.unmount()

    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        HttpResponse.json({ commit: params.sha, path: 'big.java', binary: false, tooLarge: true }),
      ),
    )
    renderScreen({ path: 'big.java' })
    expect(await screen.findByText('This file is over 4 MiB, so it is not shown.')).toBeTruthy()
    expect(screen.queryByTestId('editor')).toBeNull()
  })

  it('says when the path is refused', async () => {
    server.use(http.get('/api/code/:sha/file', () => new HttpResponse(null, { status: 400 })))
    renderScreen({ path: 'a.java' })
    expect(await screen.findByText('This path is not a file in the repository.')).toBeTruthy()
  })

  it('compares with the base when one is given', async () => {
    renderScreen({ base: BASE })
    await screen.findByTestId('editor')
    expect(editor.props?.onCompareWithBase).toBeDefined()
    act(() => editor.props!.onCompareWithBase!())
    expect((await screen.findByTestId('compare')).dataset.base).toBe(BASE)
    fireEvent.click(screen.getByRole('button', { name: 'Back to the file' }))
    expect(await screen.findByTestId('editor')).toBeTruthy()
  })
})
