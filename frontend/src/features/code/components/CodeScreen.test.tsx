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
import { renderWithQueries } from '../../diff/testing'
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

const server = setupServer(...codeHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  editor.props = undefined
})
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

const BASE = 'ba5e000000000000000000000000000000000001'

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
    expect(screen.getByText(/is not indexed: the file shows/)).toBeTruthy()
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
