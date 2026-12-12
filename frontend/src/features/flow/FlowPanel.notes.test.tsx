// The Flow view's annotations (REF-5): graph and stage notes as labels on nodes and calls, other kinds as chips, every
// note's text as text, a selected node or call listing its notes, and "Add a note" on either
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import ELK from 'elkjs/lib/elk.bundled.js'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import {
  annotationHandlers,
  annotationPage,
  FLOW_NOTE_TEXTS,
  HOSTILE_ANNOTATION_MARK,
  resetUserNotes,
} from '../../mocks/annotations'
import { FLOW, FLOW_MOCK_BASE, FLOW_MOCK_HEAD, FLOW_MOCK_PR, flowHandlers } from '../../mocks/flow'
import { metaHandlers } from '../../mocks/meta'
import { sessionHandlers } from '../../mocks/session'
import { TooltipProvider } from '../../ui'
import { FlowPanel, type FlowPanelProps } from './FlowPanel'

/** Every note body the app sent, as sent: recorded before the mock answers it. */
const posted: unknown[] = []
const recordNotes = http.post('/api/prs/:n/graph-notes', async ({ request }) => {
  posted.push(await request.clone().json())
  return undefined
})
// The Flow PR's page as the mock builds it, with no ETag: happy-dom keeps a response cache of its own that a page
// served again would come from, never showing a note just added (a browser's is bypassed with `cache: 'no-store'`)
const freshPage = http.get('/api/prs/:n/annotations', ({ params, request }) =>
  Number(params.n) === FLOW_MOCK_PR
    ? HttpResponse.json(annotationPage(FLOW_MOCK_PR, new URL(request.url)), {
        headers: { 'Cache-Control': 'no-store' },
      })
    : undefined,
)
const server = setupServer(
  recordNotes,
  freshPage,
  ...flowHandlers,
  ...annotationHandlers,
  ...metaHandlers,
  ...sessionHandlers,
)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => {
  server.resetHandlers()
  resetUserNotes()
  posted.length = 0
  forgetSessionToken()
})
afterAll(() => server.close())

class StillResizeObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
}
vi.stubGlobal('ResizeObserver', StillResizeObserver)

const elk = new ELK()

function renderPanel(props: Partial<FlowPanelProps> = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <TooltipProvider>
        <FlowPanel
          sha={FLOW_MOCK_HEAD}
          symbol={FLOW.save}
          base={FLOW_MOCK_BASE}
          pr={FLOW_MOCK_PR}
          elk={elk}
          {...props}
        />
      </TooltipProvider>
    </QueryClientProvider>,
  )
}

const nodeEl = (container: HTMLElement, id: string) =>
  container.querySelector<HTMLElement>(`.flow-node[data-symbol="${CSS.escape(id)}"]`)

async function findNode(container: HTMLElement, id: string) {
  await waitFor(() => expect(nodeEl(container, id)).not.toBeNull(), { timeout: 5000 })
  return nodeEl(container, id)!
}

// The edges' own note labels need React Flow's measured handles, which happy-dom has not: e2e/graph-notes.spec.ts
// checks them in a browser
describe('FlowPanel notes', () => {
  it("labels a method's node with its note and stage note, and its chips by kind", async () => {
    const { container } = renderPanel()
    const save = await findNode(container, FLOW.save)
    await waitFor(() => expect(within(save).getByText(FLOW_NOTE_TEXTS.method)).toBeTruthy())
    const labels = within(save).getByRole('list', { name: /Notes on/ })
    expect(
      within(labels)
        .getAllByRole('listitem')
        .map((li) => li.dataset.kind),
    ).toEqual(['graph-note', 'stage-note'])
    // Two label rows: the node is drawn taller, as the layout measured it
    expect(save.className).toContain('flow-node-rows-2')
    // The agent's notes carry the Skeptic mark
    expect(within(labels).getAllByRole('img', { name: /Written by the agent/ })).toHaveLength(2)
    // The impacted point is a chip, not a label
    expect(within(save).getByRole('img', { name: '1 impacted point' })).toBeTruthy()
  })

  it("marks the user's own note with the person, never as the agent's", async () => {
    const { container } = renderPanel()
    const guard = await findNode(container, FLOW.guard)
    await waitFor(() => expect(within(guard).getByText(FLOW_NOTE_TEXTS.user)).toBeTruthy())
    const row = within(guard).getByText(FLOW_NOTE_TEXTS.user).closest('li')!
    expect(within(row).getByRole('img', { name: /you/i })).toBeTruthy()
    expect(within(row).queryByRole('img', { name: /agent/ })).toBeNull()
    expect(within(guard).getByRole('img', { name: '1 overlay flag' })).toBeTruthy()
  })

  it("lists a selected method's calls that carry notes, and selects one with its call site", async () => {
    const { container } = renderPanel()
    const save = await findNode(container, FLOW.save)
    await waitFor(() => expect(within(save).getByText(FLOW_NOTE_TEXTS.method)).toBeTruthy())
    act(() => fireEvent.click(save.querySelector('.flow-node-main')!))
    const node = await screen.findByLabelText('Selected symbol')
    const calls = within(node).getByRole('list', { name: 'Calls with notes' })
    expect(
      within(calls)
        .getAllByRole('button')
        .map((b) => b.textContent),
    ).toEqual([
      'ExperimentService.save(Experiment, OrgId) → OrgGuard.require(OrgId, Experiment)1',
      'ExperimentService.save(Experiment, OrgId) → ExperimentDao.save(Experiment)2',
    ])
    act(() => fireEvent.click(within(calls).getAllByRole('button')[0]!))
    const details = await screen.findByLabelText('Selected call')
    expect(screen.queryByLabelText('Selected symbol')).toBeNull()
    expect(
      within(details).getByText(
        'ExperimentService.save(Experiment, OrgId) → OrgGuard.require(OrgId, Experiment)',
      ),
    ).toBeTruthy()
    expect(
      within(details).getByRole('link', { name: /Call site: ExperimentService.java:43/ }),
    ).toBeTruthy()
    const rows = within(details).getByRole('list', { name: /Notes on the call/ })
    expect(within(rows).getByText(FLOW_NOTE_TEXTS.guardCall)).toBeTruthy()
    expect(
      within(details).getByRole('button', {
        name: 'Add a note on ExperimentService.save(Experiment, OrgId) → OrgGuard.require(OrgId, Experiment)',
      }),
    ).toBeTruthy()
    // A node chosen again leaves the call
    act(() => fireEvent.click(nodeEl(container, FLOW.save)!.querySelector('.flow-node-main')!))
    expect(await screen.findByLabelText('Selected symbol')).toBeTruthy()
    expect(screen.queryByLabelText('Selected call')).toBeNull()
  })

  it('lists a hostile note on a call as text', async () => {
    const { container } = renderPanel()
    const guard = await findNode(container, FLOW.guard)
    // The guard's own callees are drawn once expanded: its note on the call to the violation with them
    fireEvent.click(within(guard).getByRole('button', { name: /Show callees of OrgGuard.require/ }))
    await findNode(container, FLOW.violation)
    act(() => fireEvent.click(nodeEl(container, FLOW.guard)!.querySelector('.flow-node-main')!))
    const node = await screen.findByLabelText('Selected symbol')
    const calls = await within(node).findByRole('list', { name: 'Calls with notes' })
    act(() => fireEvent.click(within(calls).getByRole('button')))
    const details = await screen.findByLabelText('Selected call')
    expect(details.textContent).toContain('<img src=x onerror=')
    expect(container.querySelector('img')).toBeNull()
    expect(
      (window as unknown as Record<string, unknown>)[HOSTILE_ANNOTATION_MARK.split('.')[1]],
    ).toBe(undefined)
  })
  it('lists notes on symbols the graph does not draw, never dropping them', async () => {
    const { container } = renderPanel()
    await findNode(container, FLOW.save)
    const list = await screen.findByRole('list', { name: 'Notes on code not drawn here' })
    expect(within(list).getByText(FLOW_NOTE_TEXTS.elsewhere)).toBeTruthy()
  })

  it('adds a note on a method from the Flow view, sent as the app takes it, and draws it', async () => {
    const { container } = renderPanel()
    const copier = await findNode(container, FLOW.copier)
    act(() => fireEvent.click(copier.querySelector('.flow-node-main')!))
    const details = await screen.findByLabelText('Selected symbol')
    fireEvent.click(within(details).getByRole('button', { name: /^Add a note on / }))
    const form = await screen.findByRole('form', {
      name: /Add a note on ExperimentCopier.copy/,
    })
    fireEvent.change(within(form).getByRole('combobox', { name: 'Kind of note' }), {
      target: { value: 'GUARD' },
    })
    fireEvent.change(within(form).getByRole('textbox', { name: 'Note' }), {
      target: { value: '  Only for org admins  ' },
    })
    fireEvent.click(within(form).getByRole('button', { name: 'Save note' }))
    await waitFor(() => expect(posted).toHaveLength(1))
    expect(posted[0]).toEqual({
      commit: FLOW_MOCK_HEAD,
      side: 'HEAD',
      target: { symbol: FLOW.copier },
      note: 'GUARD',
      text: 'Only for org admins',
    })
    expect(await screen.findByText('Note saved')).toBeTruthy()
    // The page is read again and laid out anew: the new note is on the node, with the person
    await waitFor(
      () => {
        const label = within(nodeEl(container, FLOW.copier)!).getByText('Only for org admins')
        expect(
          within(label.closest('li')!).getByRole('img', { name: 'Written by you' }),
        ).toBeTruthy()
      },
      { timeout: 4000 },
    )
  })

  it("says the app's reasons when it refuses a note, as text", async () => {
    server.use(
      http.post('/api/prs/:n/graph-notes', async ({ request }) => {
        posted.push(await request.clone().json())
        return HttpResponse.json(
          { status: 400, errors: ['The index has no call between <b>these</b> methods'] },
          { status: 400 },
        )
      }),
    )
    const { container } = renderPanel()
    const save = await findNode(container, FLOW.save)
    await waitFor(() => expect(within(save).getByText(FLOW_NOTE_TEXTS.method)).toBeTruthy())
    act(() => fireEvent.click(save.querySelector('.flow-node-main')!))
    const node = await screen.findByLabelText('Selected symbol')
    const calls = within(node).getByRole('list', { name: 'Calls with notes' })
    act(() => fireEvent.click(within(calls).getAllByRole('button')[0]!))
    const details = await screen.findByLabelText('Selected call')
    fireEvent.click(within(details).getByRole('button', { name: /^Add a note on / }))
    const form = await screen.findByRole('form', { name: /Add a note on/ })
    fireEvent.change(within(form).getByRole('textbox', { name: 'Note' }), {
      target: { value: 'x' },
    })
    fireEvent.click(within(form).getByRole('button', { name: 'Save note' }))
    // happy-dom's fetch can reach a handler that answers twice for one request: the body is what counts here
    await waitFor(() => expect(posted.length).toBeGreaterThan(0))
    // A call's note names both ends and the line of the call
    expect(posted[0]).toMatchObject({ target: { caller: FLOW.save, callee: FLOW.guard, line: 43 } })
    const alert = await within(form).findByRole('alert')
    expect(alert.textContent).toContain('<b>these</b>')
    expect(alert.querySelector('b')).toBeNull()
  })

  it('draws no notes without a PR, and asks for none', async () => {
    const asked: string[] = []
    server.events.on('request:start', ({ request }) => {
      if (request.url.includes('/annotations')) asked.push(request.url)
    })
    const { container } = renderPanel({ pr: undefined })
    const save = await findNode(container, FLOW.save)
    expect(save.querySelector('.flow-node-marks')).toBeNull()
    expect(asked).toEqual([])
  })
})
