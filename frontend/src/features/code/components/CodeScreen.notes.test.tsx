// The code screen with a PR (REF-5): the PR's annotations on the file as zones and gutter marks, an unchanged file's
// too, nothing at a commit that is not the PR's, and "Add a note" from the context menu and on each call
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { forgetSessionToken } from '../../../api/client'
import type { components } from '../../../api/schema'
import { codeRef, resetUserNotes, userNotesMetaHandler } from '../../../mocks/annotations'
import {
  CODE_MOCK_SHA,
  CODE_MOCK_UNINDEXED_SHA,
  codeHandlers,
  codeMockFile,
  RESOLVER_PATH,
  SERVICE_PATH,
  SYMBOLS,
} from '../../../mocks/code'
import { metaHandlers } from '../../../mocks/meta'
import { sessionHandlers } from '../../../mocks/session'
import { treeHandlers } from '../../../mocks/tree'
import { TooltipProvider } from '../../../ui'
import { renderWithQueries } from '../../diff/testing'
import { Trail } from '../trail'
import type { CodeEditorProps } from './CodeEditor'
import { CodeScreen } from './CodeScreen'

type Page = components['schemas']['AnnotationPage']
type Annotation = components['schemas']['Annotation']

const editor = vi.hoisted(() => ({ props: undefined as CodeEditorProps | undefined }))
vi.mock('./CodeEditor', () => ({
  default: (props: CodeEditorProps) => {
    editor.props = props
    return <div data-testid="editor" data-path={props.path} />
  },
}))

const PR = 7
const BASE = 'ba5e000000000000000000000000000000000077'

function graphNote(
  id: string,
  path: string,
  line: number,
  symbol: string,
  title: string,
): Annotation {
  const ref = codeRef(CODE_MOCK_SHA, 'HEAD', { symbol })
  const at = codeRef(CODE_MOCK_SHA, 'HEAD', { symbol, path, lines: [line - 2, line] })
  return {
    id: `graph-note:${id}`,
    kind: 'graph-note',
    source: 'AGENT',
    targets: [{ ref, role: 'PRIMARY', resolved: { state: 'CURRENT', at, inDiff: false } }],
    title,
    status: { state: 'current', tone: 'accent' },
    data: { kind: 'graph-note', note: 'CONDITION' },
    provenance: { commit: CODE_MOCK_SHA, at: '2026-12-11T09:00:00Z' },
    owner: { kind: 'graph-note', id },
  }
}

/** The PR's page: a note on the resolver (an unchanged file of no diff here) and on the service's findById. */
const ITEMS = [
  graphNote('r', RESOLVER_PATH, 14, `${SYMBOLS.service}Resolver#x()`, 'When the org is missing'),
  graphNote('s', SERVICE_PATH, 12, SYMBOLS.findById, 'Only for a known org'),
]
const asked: string[] = []
const pageHandler = http.get('/api/prs/:n/annotations', ({ request, params }) => {
  const url = new URL(request.url)
  asked.push(`${params.n}${url.search}`)
  const paths = url.searchParams.getAll('paths').flatMap((p) => p.split(','))
  const page: Page = {
    pr: Number(params.n),
    head: CODE_MOCK_SHA,
    mergeBase: BASE,
    items: ITEMS.filter((a) =>
      a.targets.some((t) => paths.includes((t.resolved.at ?? t.ref).path ?? '')),
    ),
    sources: [{ source: 'graph-notes', kinds: ['graph-note'], state: 'OK' }],
    cut: {},
  }
  return HttpResponse.json(page, { headers: { 'Cache-Control': 'no-cache' } })
})
const posted: unknown[] = []
const noteHandler = http.post('/api/prs/:n/graph-notes', async ({ request }) => {
  posted.push(await request.clone().json())
  return HttpResponse.json(
    { ...ITEMS[1], id: 'graph-note:user-1', source: 'USER' },
    { status: 201 },
  )
})

// A note's link looks its symbol's declaration up at once outside a workspace: the index has none here
const symbolHandler = http.get('/api/code/:sha/symbol', () =>
  HttpResponse.json({ index: { commit: CODE_MOCK_SHA, state: 'READY' } }),
)

const server = setupServer(
  userNotesMetaHandler,
  pageHandler,
  noteHandler,
  symbolHandler,
  ...codeHandlers,
  ...treeHandlers,
  ...metaHandlers,
  ...sessionHandlers,
)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  editor.props = undefined
  asked.length = 0
  posted.length = 0
})
afterEach(() => {
  server.resetHandlers()
  resetUserNotes()
  forgetSessionToken()
  window.history.replaceState(null, '', '/')
})
afterAll(() => server.close())

function renderScreen(props: Partial<Parameters<typeof CodeScreen>[0]> = {}) {
  return renderWithQueries(
    <TooltipProvider>
      <CodeScreen
        sha={CODE_MOCK_SHA}
        path={RESOLVER_PATH}
        line={14}
        onNavigate={vi.fn()}
        store={new Trail()}
        {...props}
      />
    </TooltipProvider>,
  )
}

const panel = () => screen.getByRole('complementary', { name: 'Symbol' })
const position = (path: string, line: number, name: string) => ({
  sha: CODE_MOCK_SHA,
  path,
  line,
  column: codeMockFile(path)[line - 1].indexOf(name) + 2,
})

describe('CodeScreen with a PR', () => {
  it("gives the editor the PR's zones and marks on this file, asked for by its one path", async () => {
    renderScreen({ pr: PR })
    await waitFor(() => expect(editor.props?.zones?.length).toBe(1))
    expect(editor.props!.zones![0]!.line).toBe(14)
    expect(editor.props!.zones![0]!.items.map((i) => i.annotation.id)).toEqual(['graph-note:r'])
    expect(editor.props!.marks!.map((m) => m.line)).toEqual([14])
    expect([...new Set(asked)]).toEqual([`${PR}?paths=${encodeURIComponent(RESOLVER_PATH)}`])
    expect(screen.getByLabelText('Annotations on this file').textContent).toContain(
      '1 annotation from PR #7 on this file',
    )
  })

  it("reads the PR from the page's ?pr= when the route gives none", async () => {
    window.history.replaceState(null, '', `/code/${CODE_MOCK_SHA}/${RESOLVER_PATH}?pr=${PR}`)
    renderScreen()
    await waitFor(() => expect(editor.props?.zones?.length).toBe(1))
  })

  it('asks for no annotations without a PR, and draws none', async () => {
    renderScreen()
    await screen.findByTestId('editor')
    expect(editor.props!.zones).toEqual([])
    expect(asked).toEqual([])
    expect(screen.queryByLabelText('Annotations on this file')).toBeNull()
  })

  it("says where the PR's annotations are at a commit that is not the PR's", async () => {
    const other = CODE_MOCK_UNINDEXED_SHA
    renderScreen({ pr: PR, sha: other })
    const status = await screen.findByText(/annotations are placed at its head/)
    expect(within(status).getByRole('link').getAttribute('href')).toBe(
      `/code/${CODE_MOCK_SHA}/${RESOLVER_PATH}?pr=${PR}`,
    )
    expect(editor.props?.zones ?? []).toEqual([])
  })

  it('says plainly when the annotations could not be loaded', async () => {
    server.use(http.get('/api/prs/:n/annotations', () => new HttpResponse(null, { status: 500 })))
    renderScreen({ pr: PR })
    expect(await screen.findByText(/could not be loaded, so none are shown/)).toBeTruthy()
  })

  it("opens the panel's Notes with the form from the context menu's Add a note, and sends it", async () => {
    renderScreen({ pr: PR, path: SERVICE_PATH, line: 15 })
    await screen.findByTestId('editor')
    act(() => editor.props!.onAction!('note', position(SERVICE_PATH, 15, 'findById')))
    const notes = await within(panel()).findByText('Notes', { selector: 'summary' })
    const section = notes.closest('details')!
    expect(section.hasAttribute('open')).toBe(true)
    // The method's own note, as a row with the agent's mark
    const rows = await within(section).findByRole('list', { name: 'Notes on the method' })
    expect(within(rows).getByText('Only for a known org')).toBeTruthy()
    const form = await within(section).findByRole('form', {
      name: 'Add a note on ExperimentService.findById(long, long)',
    })
    fireEvent.change(within(form).getByRole('textbox', { name: 'Note' }), {
      target: { value: 'Throws for an unknown id' },
    })
    fireEvent.click(within(form).getByRole('button', { name: 'Save note' }))
    await waitFor(() => expect(posted.length).toBeGreaterThan(0))
    expect(posted[0]).toEqual({
      commit: CODE_MOCK_SHA,
      side: 'HEAD',
      target: { symbol: SYMBOLS.findById },
      note: 'CONDITION',
      text: 'Throws for an unknown id',
    })
  })

  it('offers Add a note on each direct call in Callers, naming the call and its line', async () => {
    renderScreen({ pr: PR })
    await screen.findByTestId('editor')
    act(() => editor.props!.onAction!('callers', position(RESOLVER_PATH, 14, 'findById')))
    const callers = (await within(panel()).findByText('Callers', { selector: 'summary' })).closest(
      'details',
    )!
    await waitFor(() => expect(callers.querySelectorAll('.code-site')).toHaveLength(2))
    const add = within(callers).getAllByRole('button', { name: /^Add a note on .* → / })
    expect(add.length).toBeGreaterThan(0)
    fireEvent.click(add[0]!)
    const form = await within(callers).findByRole('form')
    expect(within(form).getByText('On the call')).toBeTruthy()
    expect(within(form).getByText(/^line \d+$/)).toBeTruthy()
  })

  it('offers no Add a note while the user-graph-notes flag is off, and still shows the notes', async () => {
    // The app's own meta: the flag is not on, since the app does not serve the endpoint yet
    server.use(...metaHandlers)
    renderScreen({ pr: PR, path: SERVICE_PATH, line: 15 })
    await waitFor(() => expect(editor.props?.marks?.length).toBe(1))
    expect(editor.props!.offerNote).toBe(false)
    act(() => editor.props!.onAction!('callers', position(SERVICE_PATH, 15, 'findById')))
    const callers = (await within(panel()).findByText('Callers', { selector: 'summary' })).closest(
      'details',
    )!
    await waitFor(() => expect(callers.querySelectorAll('.code-site').length).toBeGreaterThan(0))
    const notes = (await within(panel()).findByText('Notes', { selector: 'summary' })).closest(
      'details',
    )!
    expect(await within(notes).findByText('Only for a known org')).toBeTruthy()
    expect(within(panel()).queryByRole('button', { name: /Add a note/ })).toBeNull()
    expect(within(panel()).queryByRole('form')).toBeNull()
  })

  it('offers Add a note in the editor menu with the flag on and a PR', async () => {
    renderScreen({ pr: PR })
    await waitFor(() => expect(editor.props?.offerNote).toBe(true))
  })

  it('offers no notes outside a PR', async () => {
    renderScreen()
    await screen.findByTestId('editor')
    act(() => editor.props!.onAction!('callers', position(RESOLVER_PATH, 14, 'findById')))
    const callers = (await within(panel()).findByText('Callers', { selector: 'summary' })).closest(
      'details',
    )!
    await waitFor(() => expect(callers.querySelectorAll('.code-site')).toHaveLength(2))
    expect(within(callers).queryByRole('button', { name: /Add a note/ })).toBeNull()
    expect(within(panel()).queryByText('Notes', { selector: 'summary' })).toBeNull()
  })
})
