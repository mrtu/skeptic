import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import ELK from 'elkjs/lib/elk.bundled.js'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { createRef } from 'react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import {
  FLOW,
  FLOW_EXISTING_TITLE,
  FLOW_FAILED,
  FLOW_INDEXING,
  FLOW_MAIN_ONLY,
  FLOW_MOCK_BASE,
  FLOW_MOCK_HEAD,
  FLOW_MOCK_PR,
  FLOW_NOT_INDEXED,
  FLOW_PATHS,
  HOSTILE_FLOW_MARK,
  flowHandlers,
  proposedFlows,
} from '../../mocks/flow'
import { annotationHandlers } from '../../mocks/annotations'
import { MOCK_META, metaHandlers } from '../../mocks/meta'
import { sessionHandlers } from '../../mocks/session'
import { TooltipProvider } from '../../ui'
import type { FlowHandle } from './FlowCanvas'
import { FlowPanel, type FlowPanelProps } from './FlowPanel'

const server = setupServer(
  ...flowHandlers,
  ...annotationHandlers,
  ...metaHandlers,
  ...sessionHandlers,
)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => {
  server.resetHandlers()
  proposedFlows.length = 0
})
afterAll(() => server.close())

// React Flow measures nodes with a ResizeObserver, which happy-dom does not drive
class StillResizeObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
}
vi.stubGlobal('ResizeObserver', StillResizeObserver)

const elk = new ELK()

function renderPanel(props: Partial<FlowPanelProps> = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const ref = createRef<FlowHandle>()
  const view = render(
    <QueryClientProvider client={client}>
      <TooltipProvider>
        <FlowPanel sha={FLOW_MOCK_HEAD} symbol={FLOW.save} elk={elk} ref={ref} {...props} />
      </TooltipProvider>
    </QueryClientProvider>,
  )
  return { ...view, ref }
}

const nodeEl = (container: HTMLElement, id: string) =>
  container.querySelector<HTMLElement>(`.flow-node[data-symbol="${CSS.escape(id)}"]`)

async function findNode(container: HTMLElement, id: string) {
  await waitFor(() => expect(nodeEl(container, id)).not.toBeNull(), { timeout: 5000 })
  return nodeEl(container, id)!
}

describe('FlowPanel', () => {
  it('draws the entry points that reach the symbol, every name as text', async () => {
    const { container } = renderPanel()
    const entry = await findNode(container, FLOW.saveMutation)
    // Named by its display name, the kind above it
    expect(within(entry).getByText('saveExperiment')).toBeTruthy()
    expect(within(entry).getByText('GraphQL mutation')).toBeTruthy()
    expect(await findNode(container, FLOW.importAll)).toBeTruthy()
    expect(await findNode(container, FLOW.cleanup)).toBeTruthy()
    // The hostile display name is a text node: no element, nothing run
    const seeder = await findNode(container, FLOW.seeder)
    expect(seeder.textContent).toContain('<img src=x onerror=')
    expect(container.querySelector('img')).toBeNull()
    expect((window as unknown as Record<string, unknown>)[HOSTILE_FLOW_MARK.split('.')[1]]).toBe(
      undefined,
    )
    // The callees load with the paths
    expect(await findNode(container, FLOW.guard)).toBeTruthy()
    expect(container.querySelectorAll('.flow-path')).toHaveLength(6)
  })

  it("shows the selected node's place as a code reference (REF-2)", async () => {
    const { container } = renderPanel({
      locations: {
        [FLOW.guard]: { path: 'polymon/x/OrgGuard.java', lines: { start: 20, end: 34 } },
      },
    })
    const guard = await findNode(container, FLOW.guard)
    act(() => fireEvent.click(guard.querySelector('.flow-node-main')!))
    const details = await screen.findByLabelText('Selected symbol')
    const link = within(details).getByRole('link', { name: 'Declaration: OrgGuard.java:20-34' })
    // Outside a workspace it opens the code screen at the place
    expect(link.getAttribute('href')).toBe(`/code/${FLOW_MOCK_HEAD}/polymon/x/OrgGuard.java#L20`)
  })

  it('shows the wrapper as a cross-cutting node with its count, with no callers to expand', async () => {
    const { container } = renderPanel()
    const wrapper = await findNode(container, FLOW.sync)
    await waitFor(() => expect(within(wrapper).getByText('wraps 571')).toBeTruthy())
    expect(within(wrapper).queryByRole('button', { name: /Show callers/ })).toBeNull()
  })

  it('marks what the graph diff changed and puts findings on their nodes', async () => {
    const { container } = renderPanel({ base: FLOW_MOCK_BASE, pr: FLOW_MOCK_PR })
    await waitFor(async () =>
      expect((await findNode(container, FLOW.save)).className).toContain('flow-change-modified'),
    )
    // The removed call's target is drawn for its red edge
    expect(await findNode(container, FLOW.audit)).toBeTruthy()
    await waitFor(() =>
      expect(
        within(nodeEl(container, FLOW.save)!).getByLabelText(/^1 blocker: 18400-B1 Tenant leak/),
      ).toBeTruthy(),
    )
    expect(
      within(nodeEl(container, FLOW.importer)!).getByLabelText(/^1 warning: 18400-W1/),
    ).toBeTruthy()
    expect(screen.getByText(/Not on any node: 18400-S1 Name the retry limit/)).toBeTruthy()
  })

  it('expands a node on demand, adding what it calls', async () => {
    const { container } = renderPanel()
    const guard = await findNode(container, FLOW.guard)
    fireEvent.click(within(guard).getByRole('button', { name: /Show callees of OrgGuard.require/ }))
    expect(await findNode(container, FLOW.orgEquals)).toBeTruthy()
    expect(await findNode(container, FLOW.violation)).toBeTruthy()
    // Asked once: the button goes
    await waitFor(() =>
      expect(
        within(nodeEl(container, FLOW.guard)!).queryByRole('button', { name: /Show callees/ }),
      ).toBeNull(),
    )
  })

  it('traces a selected node to its entry points', async () => {
    const onSelect = vi.fn()
    const { container } = renderPanel({ onSelect })
    const guard = await findNode(container, FLOW.guard)
    fireEvent.click(within(guard).getByRole('button', { pressed: false }))
    // The guard calls nothing drawn yet, so its file is not known
    expect(onSelect).toHaveBeenCalledWith(FLOW.guard, undefined)
    fireEvent.click(await screen.findByRole('button', { name: 'Trace to entry points' }))
    await waitFor(() => expect(container.querySelectorAll('.flow-path')).toHaveLength(12))
  })

  it('follows a controlled selection and reveals a node on request', async () => {
    const onSelect = vi.fn()
    const { container, ref, rerender } = renderPanel({ selectedSymbolId: FLOW.copier, onSelect })
    await waitFor(async () =>
      expect((await findNode(container, FLOW.copier)).className).toContain('flow-node-selected'),
    )
    // A click reports the choice, and the host decides: the selection stays until the prop changes
    fireEvent.click(
      within(nodeEl(container, FLOW.archiver)!).getByRole('button', { pressed: false }),
    )
    expect(onSelect).toHaveBeenCalledWith(FLOW.archiver, { path: FLOW_PATHS.archiver, line: 33 })
    expect(nodeEl(container, FLOW.copier)!.className).toContain('flow-node-selected')
    expect(nodeEl(container, FLOW.archiver)!.className).not.toContain('flow-node-selected')
    rerender(
      <QueryClientProvider client={new QueryClient()}>
        <TooltipProvider>
          <FlowPanel sha={FLOW_MOCK_HEAD} symbol={FLOW.save} elk={elk} ref={ref} />
        </TooltipProvider>
      </QueryClientProvider>,
    )
    await findNode(container, FLOW.archiver)
    let shown = false
    act(() => {
      shown = ref.current!.reveal(FLOW.archiver)
    })
    expect(shown).toBe(true)
    await waitFor(() =>
      expect(nodeEl(container, FLOW.archiver)!.closest('.flow-revealed')).not.toBeNull(),
    )
    expect(ref.current!.reveal('not.Drawn#x()')).toBe(false)
  })

  it('records a path as a flow proposal', async () => {
    const { container } = renderPanel()
    await findNode(container, FLOW.saveMutation)
    const row = container.querySelector<HTMLElement>(
      `.flow-path[data-path="${CSS.escape(`${FLOW.saveMutation} > ${FLOW.save}`)}"]`,
    )!
    fireEvent.click(within(row).getByRole('button', { name: 'Record this path' }))
    const dialog = await screen.findByRole('dialog', { name: 'Record this path' })
    expect(within(dialog).getByLabelText('Module')).toHaveValue('polymon')
    fireEvent.change(within(dialog).getByLabelText('Question'), {
      target: { value: 'How does the GraphQL save reach the service?' },
    })
    fireEvent.change(within(dialog).getByLabelText(/1\. GraphQL mutation saveExperiment/), {
      target: { value: 'The resolver, wrapped in sync' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Record as a flow proposal' }))
    expect(
      await within(dialog).findByText(/Recorded as proposal flow-1 for module polymon/),
    ).toBeTruthy()
    expect(proposedFlows).toEqual([
      {
        module: 'polymon',
        title: 'How does the GraphQL save reach the service?',
        commit: FLOW_MOCK_HEAD,
        steps: [
          {
            symbol: FLOW.saveMutation,
            path: FLOW_PATHS.fetchers,
            line: 48,
            note: 'The resolver, wrapped in sync',
            computed: true,
          },
          { symbol: FLOW.save, path: FLOW_PATHS.service, line: 43, note: '', computed: true },
        ],
      },
    ])
  })

  it("shows the server's refusal as text", async () => {
    const { container } = renderPanel()
    await findNode(container, FLOW.saveMutation)
    fireEvent.click(screen.getAllByRole('button', { name: 'Record this path' })[0])
    const dialog = await screen.findByRole('dialog', { name: 'Record this path' })
    // Checked before sending
    fireEvent.click(within(dialog).getByRole('button', { name: 'Record as a flow proposal' }))
    expect(await within(dialog).findByText('The question needs a title.')).toBeTruthy()
    fireEvent.change(within(dialog).getByLabelText('Question'), {
      target: { value: FLOW_EXISTING_TITLE },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Record as a flow proposal' }))
    const alert = await within(dialog).findByRole('alert')
    expect(alert.textContent).toContain('already exists in module polymon')
    expect(proposedFlows).toEqual([])
  })

  it('shows a hostile refusal as text', async () => {
    server.use(
      http.post('/api/overlay/flow', () =>
        HttpResponse.json(
          { status: 400, errors: ['<img src=x onerror="window.__flowXss=true">'] },
          { status: 400 },
        ),
      ),
    )
    const { container } = renderPanel()
    await findNode(container, FLOW.saveMutation)
    fireEvent.click(screen.getAllByRole('button', { name: 'Record this path' })[0])
    const dialog = await screen.findByRole('dialog', { name: 'Record this path' })
    fireEvent.change(within(dialog).getByLabelText('Question'), { target: { value: 'Q' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Record as a flow proposal' }))
    const alert = await within(dialog).findByRole('alert')
    expect(alert.textContent).toContain('<img src=x')
    expect(dialog.querySelector('img')).toBeNull()
  })
})

describe('FlowPanel states', () => {
  it.each([
    [FLOW_NOT_INDEXED, 'is not indexed, so there is no call graph to draw'],
    [FLOW_INDEXING, 'is being indexed. The flow appears when it finishes'],
    [FLOW_FAILED, 'failed, so there is no call graph to draw'],
  ])('says why there is no graph at %s', async (sha, text) => {
    const { container } = renderPanel({ sha })
    expect(await screen.findByText(new RegExp(text))).toBeTruthy()
    expect(container.querySelector('.flow-canvas')).toBeNull()
  })

  it('says only main entry points are recorded', async () => {
    const { container } = renderPanel({ sha: FLOW_MAIN_ONLY })
    expect(
      await screen.findByText(/Only main entry points are recorded at this commit/),
    ).toBeTruthy()
    expect(await findNode(container, FLOW.seeder)).toBeTruthy()
  })

  it('gives the reasons when no entry point reaches the symbol, and still draws it', async () => {
    const { container } = renderPanel({ symbol: FLOW.purge })
    expect(await screen.findByText(/No entry point reaches this symbol/)).toBeTruthy()
    expect(screen.getByText(/Spring or framework wiring/)).toBeTruthy()
    expect(await findNode(container, FLOW.purge)).toBeTruthy()
  })

  it('says a cross-cutting symbol is not traced', async () => {
    renderPanel({ symbol: FLOW.sync })
    expect(
      await screen.findByText(
        'CommonFetchers.sync(Function) is cross-cutting: it affects every GraphQL field it wraps (571). Paths through it are not traced.',
      ),
    ).toBeTruthy()
  })

  it('draws the wrapper above code it alone calls, with its count', async () => {
    const { container } = renderPanel({ symbol: FLOW.scope })
    expect(
      await screen.findByText(
        /^CommonFetchers.scopeToOrg\(DataFetchingEnvironment\) runs inside CommonFetchers.sync\(Function\), which affects every GraphQL field it wraps \(571\)/,
      ),
    ).toBeTruthy()
    const wrapper = await findNode(container, FLOW.sync)
    expect(within(wrapper).getByText('wraps 571')).toBeTruthy()
  })

  it('says when the index does not know the symbol', async () => {
    renderPanel({ symbol: 'io.x.Nowhere#gone()' })
    expect(
      await screen.findByText('The index does not know Nowhere.gone() at this commit.'),
    ).toBeTruthy()
  })

  it('says when the flag is off', async () => {
    server.use(
      http.get('/api/meta', () =>
        HttpResponse.json({ ...MOCK_META, features: { 'example-feature': true } }),
      ),
    )
    renderPanel()
    expect(await screen.findByText('The Flow view is off')).toBeTruthy()
  })
})
